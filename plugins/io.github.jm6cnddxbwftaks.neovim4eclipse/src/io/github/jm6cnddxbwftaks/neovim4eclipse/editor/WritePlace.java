// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;

/**
 * Where on disk Eclipse writes a file that a command names: at the path as named, unless the file is
 * behind one of Eclipse's own links.
 *
 * <p><b>Eclipse's own links</b> ("linked resources": <i>New › File › Advanced › Link to file in the
 * file system</i>). The {@code .project} file says that {@code out.txt} of the project is
 * {@code /home/you/notes/x.txt}; Eclipse shows {@code out.txt} in the project and reads and writes
 * {@code x.txt}. A whole folder can be linked the same way. Unlike a symbolic link, nothing of this is
 * on the disk: {@code /ws/proj/out.txt} does not exist there.
 *
 * <p><b>Why it matters.</b> {@link Files#exists} of the named path, and Neovim's own E13 check, find no
 * file, while Eclipse overwrites {@code x.txt}. So whether a file is there is asked at the place
 * Eclipse writes ({@link #exists}), never at the name. A cloned repository brings its {@code .project}
 * along, links included, so the user may not know that {@code out.txt} is one.
 *
 * <p><b>The rules</b>, the same as for symbolic links ({@link DanglingLinks}):
 * <ul>
 *   <li>A file that exists there is overwritten only with {@code !} (E13).</li>
 *   <li>One that does not exist there, and is a link itself, is created only with {@code !}, and the
 *       refusal names the place ({@link #refusal}).</li>
 *   <li>A new file in a linked <i>folder</i> needs no {@code !}, as one in a folder that is a symbolic
 *       link.</li>
 *   <li>A file named by its real place ({@code :w /home/you/notes/x.txt}) is no link: the user named
 *       the place that is written.</li>
 * </ul>
 *
 * @param workspaceFile the workspace file, or {@code null} for a file outside the workspace
 * @param named         the path as named
 * @param onDisk        the path Eclipse writes: {@code named}, or the link's target. It may be a
 *                      symbolic link itself. Of a file whose target is not on this computer's disk
 *                      (a link to a server) it is {@code named}
 * @param linkedFile    whether the file itself is one of Eclipse's links, to another place than {@code named}
 */
record WritePlace(IFile workspaceFile, Path named, Path onDisk, boolean linkedFile) {

    private static final Logger LOG = Logger.getLogger(WritePlace.class.getName());

    /** Where a write to {@code named} goes. Example: {@code /ws/proj/out.txt} above gives {@code x.txt}'s path. */
    static WritePlace of(Path named) {
        return of(NewFiles.workspaceFileAt(named), named);
    }

    /** {@link #of(Path)} for a caller that has looked up the workspace file already ({@code null}: none). */
    static WritePlace of(IFile workspaceFile, Path named) {
        Path target = linkTargetOf(workspaceFile);
        // The same place under two spellings (a link in the path, Windows' case) is no other place.
        return target == null || FilePaths.same(target, named) ? new WritePlace(workspaceFile, named, named, false)
                : new WritePlace(workspaceFile, named, target, workspaceFile.isLinked());
    }

    /**
     * The place of an editor's workspace file. The editor shows it by its name in the project, so a
     * linked file counts as a link here although {@code location} is its target already.
     */
    static WritePlace ofEditorOn(IFile workspaceFile, Path location) {
        return new WritePlace(workspaceFile, location, location, workspaceFile.isLinked());
    }

    /** Where {@code file} is by an Eclipse link, its own or that of a folder above it; else {@code null}. */
    private static Path linkTargetOf(IFile file) {
        if (file == null || !file.isLinked(IResource.CHECK_ANCESTORS)) {
            return null;
        }
        IPath location = file.getLocation();
        return location == null ? null : location.toPath();
    }

    /** Whether the write goes to another place than the one named. */
    boolean isElsewhere() {
        return !onDisk.equals(named) || isOffThisDisk();
    }

    /**
     * Whether the file is behind an Eclipse link that leads to no place on this computer's disk: to a
     * server, or by a path variable this Eclipse does not have ({@code TEAM_NOTES/x.txt},
     * <i>Preferences › Linked Resources</i>), as a shared {@code .project} may.
     */
    boolean isOffThisDisk() {
        return workspaceFile != null && workspaceFile.isLinked(IResource.CHECK_ANCESTORS)
                && workspaceFile.getLocation() == null;
    }

    /**
     * Whether that link leads nowhere, for a path variable that is not defined. Eclipse writes such a
     * file without an error, and the text is gone.
     */
    boolean leadsNowhere() {
        return isOffThisDisk() && (workspaceFile.getLocationURI() == null || !workspaceFile.getLocationURI().isAbsolute());
    }

    /** The place for a message: a path, or for a link off this disk what the link says. */
    String shownPlace() {
        return isOffThisDisk() ? String.valueOf(workspaceFile.getRawLocationURI())
                : FilePaths.resolved(created()).toString();
    }

    /**
     * Whether there is a file now where the write goes, asked of the disk. Of a link to a server there
     * is nothing on this disk to ask, and Eclipse counts every link as an existing file: it needs
     * {@code !}, whether its target is there or not.
     */
    boolean exists() {
        return Files.exists(onDisk) || workspaceFile != null && workspaceFile.isLinked() && isOffThisDisk();
    }

    /**
     * The path of the file itself, once every link is followed that a write to a missing file goes
     * through: {@link #onDisk}, or for a dangling symbolic link there its target (a chain of them
     * followed, {@link DanglingLinks#finalTarget}). A new file's editor is opened on it.
     */
    Path created() {
        Path dangling = DanglingLinks.finalTarget(onDisk);
        return dangling != null ? dangling : onDisk;
    }

    /**
     * Where a write ends now, every link followed ({@link FilePaths#canonical}). A text, since it is kept
     * while the disk may change, and then compared ({@link #movedSince}).
     */
    String end() {
        return FilePaths.canonical(created().toString(), FilePaths.Platform.current());
    }

    /**
     * Why a write allowed at this place is refused after a wait, or {@code null}: the name leads to another
     * file now. While Eclipse waits for a build, a {@code git pull} can put a link there, on the disk or in
     * {@code .project}. A {@code !} does not help: the user gave it for the place there was. Example:
     * {@code :w new.txt} waits, and {@code new.txt} becomes a link to {@code /home/you/notes/x.txt}, which
     * would be overwritten.
     *
     * @param before {@link #end} when the write was allowed
     */
    String movedSince(String before, String shown) {
        WritePlace now = of(named);
        return now.onDisk.equals(onDisk) && now.isOffThisDisk() == isOffThisDisk() && now.end().equals(before) ? null
                : "E212: Can't open file for writing: \"" + shown + "\" leads to " + now.shownPlace()
                        + " now, which it did not when the write began";
    }

    /**
     * The workspace file whose folder the written file is in, or {@code null}: not that of a linked
     * file, which is in the folder its link names. Example: {@code out.txt} above is written in
     * {@code /home/you/notes}, not in the project. For {@link NewFiles#parentExists}.
     */
    IFile inFolder() {
        return linkedFile ? null : workspaceFile;
    }

    /**
     * Why {@code :e} and {@code :split} do not open {@code file} ({@link EditPath#whyNotOpened}: a folder,
     * a device, a pipe, whose read may never end), or {@code null}. Asked of the path as named first,
     * since a Windows device name must not reach the file lookups, then of the place an Eclipse link
     * leads to: a cloned project's {@code .project} can link {@code notes.txt} to {@code /dev/zero}.
     */
    static String whyNotOpened(Path file, String shown) {
        String refused = EditPath.whyNotOpened(file, shown);
        if (refused != null) {
            return refused;
        }
        WritePlace place = of(file);
        return place.isElsewhere() ? EditPath.whyNotOpened(place.onDisk(), shown) : null;
    }

    /**
     * Removes the empty folders that Neovim's {@code ++p} made in the project for {@code file}, a file in
     * a linked folder. Neovim makes the folders of the path as named before it asks Eclipse to write:
     * for {@code :w ++p ext/sub/a.txt}, with {@code ext} linked to {@code /home/you/notes}, that is a
     * real {@code /ws/proj/ext/sub}, which Eclipse hides behind the link and never writes to.
     *
     * <p>Nothing is lost: only folders under a linked folder's name go, and only empty ones
     * ({@link Files#delete} fails on any other). And only one that really is at that place in the project
     * ({@link Path#toRealPath}): where a symbolic link or a Windows junction is part of the way, the
     * folder behind it, or the link itself, would be deleted, perhaps outside the project.
     *
     * @param file the workspace file written, or {@code null} for one outside the workspace
     */
    static void removeHiddenFolders(IFile file) {
        IPath location = file == null ? null : file.getProject().getLocation();
        if (location == null) {
            return;
        }
        try {
            Path project = location.toPath().toRealPath();
            // The deepest folder first, up to the linked one.
            for (IContainer folder = file.getParent(); folder.isLinked(IResource.CHECK_ANCESTORS); folder = folder.getParent()) {
                Path hidden = project.resolve(folder.getProjectRelativePath().toOSString());
                if (Files.exists(hidden, LinkOption.NOFOLLOW_LINKS)) {
                    if (!hidden.toRealPath().equals(hidden)) {
                        return;
                    }
                    Files.delete(hidden);
                }
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "Folders left in the project, hidden by a linked folder above " + file, e); // not empty, say
        }
    }

    /**
     * Why a write without {@code !} is refused at a link whose target does not exist, symbolic or
     * Eclipse's own; {@code null} when it is no such link. Example: {@code "out.txt" is a link to
     * /home/you/notes/x.txt, which does not exist; add ! to write there}.
     *
     * @param shown the name as the user knows it ({@code out.txt})
     */
    String refusal(String shown) {
        if (DanglingLinks.isDangling(onDisk)) {
            return DanglingLinks.refusal(shown, onDisk);
        }
        return linkedFile && !exists() ? DanglingLinks.refusal(shown, onDisk.toString()) : null;
    }

    /** The note for the {@code [New]} message of a link whose target does not exist, or "". */
    String newFileNote() {
        if (DanglingLinks.isDangling(onDisk)) {
            return DanglingLinks.newFileNote(onDisk);
        }
        return linkedFile && !exists() ? DanglingLinks.newFileNote(onDisk.toString()) : "";
    }
}
