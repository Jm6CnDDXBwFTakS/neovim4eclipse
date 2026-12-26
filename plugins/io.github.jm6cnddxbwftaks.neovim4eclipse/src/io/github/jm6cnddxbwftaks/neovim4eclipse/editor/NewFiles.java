// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.content.IContentDescription;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.content.IContentTypeManager;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorDescriptor;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.editors.text.IEncodingSupport;
import org.eclipse.ui.editors.text.IStorageDocumentProvider;
import org.eclipse.ui.ide.FileStoreEditorInput;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentWrite;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WrittenMessage;

/**
 * Files that do not exist yet, as Vim has them: {@code :e new.txt} opens an empty editor, and the
 * first {@code :w} creates the file. Design and experiments: {@code docs/design/NEW_FILE.md}.
 *
 * <p>Three things in Eclipse need working around:
 * <ul>
 *   <li><b>How to open it.</b> A text editor refuses to show a workspace file that does not exist:
 *       for a file editor input ({@code IFileEditorInput}) {@code TextFileDocumentProvider.getStatus}
 *       reports "File ... does not exist." on purpose ("we don't open an empty document for a
 *       non-existent IFile"), and the editor shows that message as a read-only page in front of its
 *       text, so nothing can be typed. Every new file is therefore opened by its location
 *       ({@link FileStoreEditorInput}), as files outside the workspace always were ({@link #open}).
 *       Such an editor writes to disk, not through the workspace, so two things the workspace would
 *       do are done here for a file inside a project: it takes the encoding the file will have
 *       there (the project's or folder's, set when it opens), and after the creating write the
 *       workspace is refreshed, so the file appears in the project at once. That write then
 *       switches the editor to the workspace file ({@link #becomeWorkspaceFileEditor}), so later
 *       saves and project features go through the workspace as for any project file.</li>
 *   <li><b>Which editor.</b> Eclipse's default lookup for a file that does not exist picks the
 *       system's external editor (Notepad or similar). The editor is chosen by the file's name
 *       instead, falling back to the Text Editor ({@link #editorIdFor}).</li>
 *   <li><b>Saving.</b> Eclipse treats a missing file like a deleted one, so its own save opens Save
 *       As. Saving through the document provider, as {@code AbstractTextEditor.performSave} does
 *       without that step, creates the file instead ({@link #save}). {@code Ctrl+S} keeps Eclipse's
 *       Save As.</li>
 * </ul>
 * Nothing is kept about which editors are new: an editor whose file does not exist is saved this
 * way, so {@code :w} also recreates a file deleted while its editor was open, as in Vim.
 *
 * <p>UI thread only.
 */
final class NewFiles {

    private static final Logger LOG = Logger.getLogger(NewFiles.class.getName());

    /** The Text Editor's ID, as in Open With › Text Editor. */
    static final String TEXT_EDITOR = "org.eclipse.ui.DefaultTextEditor";

    /** Vim's refusal of a write without {@code !} over a file that is not the buffer's own. */
    static final String FILE_EXISTS = "E13: File exists (add ! to override)";

    /** Vim's E212, with a hint at Neovim's {@code ++p} (which Vim does not have). */
    static final String NO_FOLDER = "E212: Can't open file for writing: no such file or directory (:w ++p creates it)";

    /**
     * An editor's file that does not exist on disk.
     *
     * @param place         its workspace file, the path as the user named it, and where Eclipse writes it
     * @param onDisk        the file a write creates: where Eclipse writes, or for a dangling symbolic
     *                      link there its missing target ({@link DanglingLinks#finalTarget}). Example:
     *                      {@code /ws/proj/notes.local} linked to {@code /tmp/gone.txt} has
     *                      {@code /tmp/gone.txt}, whose folder must exist and where the empty file of
     *                      an unchanged {@code :w!} is made (a new file cannot be made at the link
     *                      itself: its name is taken)
     */
    record Missing(WritePlace place, Path onDisk) {

        /** The missing file at {@code place}, which a write creates through it if it is a dangling link. */
        static Missing at(WritePlace place) {
            return new Missing(place, place.created());
        }

        /** The workspace file, or {@code null} for a file outside the workspace. */
        IFile workspaceFile() {
            return place.workspaceFile();
        }

        /** The path as the user named it. */
        Path path() {
            return place.named();
        }

        /**
         * Whether the file is itself a link to a missing one, symbolic or Eclipse's own, so that the
         * write goes to another folder than its workspace file's. Not a new file in a linked folder:
         * the workspace folder is that place.
         */
        boolean throughALink() {
            return place.linkedFile() || !onDisk.equals(place.onDisk());
        }
    }

    /**
     * The workspace file at {@code path} in an open project, existing or not, or {@code null} when
     * the path is outside every open project. Example: {@code /ws/proj/src/new.txt} gives
     * {@code /proj/src/new.txt} while project {@code proj} (at {@code /ws/proj}) is open.
     *
     * <p>Needed because a new file's editor is opened by location (see the class comment), so its
     * input does not adapt to {@code IFile}; this finds the project it belongs to anyway.
     *
     * <p><b>The one lookup of a path's workspace file</b>, for every caller ({@code :e}, a file
     * Neovim moved into, a new file's project): the path as given first, then with its links resolved
     * ({@link FilePaths#resolved}, {@link java.nio.file.Path#toRealPath}). Eclipse's own lookup
     * already canonicalizes the location ({@code File.getCanonicalPath}: symbolic links on Linux and
     * macOS, case and 8.3 short names on Windows; checked 2026-10-29, a link on Linux needs no retry),
     * but that leaves out Windows junctions, which {@code toRealPath} resolves. Example: with
     * {@code C:\work} a junction to {@code C:\ws}, {@code C:\work\proj\A.java} gives
     * {@code /proj/A.java}. Case needs nothing here: Eclipse's local file system ignores it on Windows
     * and macOS itself.
     *
     * <p><b>The other way round</b>: a project or linked folder whose location Eclipse recorded
     * through a junction, reached by the real path. Resolving the path cannot help (it is real
     * already); the recorded location is the one to resolve. So, last, each folder Neovim was told
     * about ({@link ProjectFolders#locations}) is compared by the one rule ({@link FilePaths#below}),
     * and a match is looked up again under the folder's recorded spelling ({@link #throughAFolder}).
     * Example: {@code mt/ext} linked to {@code C:\Users\me\home\src\outside}, with
     * {@code C:\Users\me\home\src} a junction to {@code C:\Users\me\src} (the user's
     * {@code ~/src} when {@code HOME} is {@code C:\Users\me\home}): {@code gf} onto
     * {@code C:\Users\me\src\outside\ext.txt} gives {@code /mt/ext/ext.txt}. Before (found
     * 2026-10-31, Windows, with a link made by {@code IFolder.createLink}), no workspace file was
     * found, no editor opened, and Neovim read the file itself, though it counted the folder as the
     * project's. The same link made with <i>New → Folder</i> was found by Eclipse's lookup anyway,
     * for a reason not known (same JDK, whose {@code getCanonicalPath} resolves the junction); this
     * step makes the answer not depend on how the link was made.
     */
    static IFile workspaceFileAt(Path path) {
        IFile file = inOpenProject(path);
        if (file == null) {
            Path real = FilePaths.resolved(path);
            if (!real.equals(path)) {
                file = inOpenProject(real);
            }
        }
        return file != null ? file : throughAFolder(path);
    }

    /**
     * The workspace file at {@code path} found under the recorded spelling of the project or linked
     * folder it is in by the one rule, or {@code null} (see {@link #workspaceFileAt}). Example:
     * folder {@code C:\work\ext} (a junction's path) and {@code path}
     * {@code C:\ws\ext\a.txt} (its target's): looked up as {@code C:\work\ext\a.txt}.
     */
    private static IFile throughAFolder(Path path) {
        FilePaths.Platform here = FilePaths.Platform.current();
        for (String folder : ProjectFolders.locations()) {
            String below = FilePaths.below(path.toString(), folder, here);
            if (below != null) {
                IFile file = inOpenProject(Path.of(folder).resolve(below));
                if (file != null) {
                    return file;
                }
            }
        }
        return null;
    }

    private static IFile inOpenProject(Path path) {
        for (IFile file : ResourcesPlugin.getWorkspace().getRoot().findFilesForLocationURI(path.toUri())) {
            if (file.getProject().isAccessible()) {
                return file;
            }
        }
        return null;
    }

    private NewFiles() {
    }

    /**
     * The editor's file when it does not exist: a workspace file, or a local file opened from
     * outside the workspace. {@code null} when it exists, or when the editor has no file (an untitled
     * document, which keeps Eclipse's Save As). A file that exists where the editor's name leads now, but
     * is not the one the editor was opened on (its link was changed), counts as missing too: {@link #write}
     * decides about it.
     */
    static Missing missingFileOf(ITextEditor editor) {
        IEditorInput input = editor.getEditorInput();
        if (input == null) {
            return null;
        }
        if (input instanceof DanglingLinkInput linked) {
            // Missing while the link's target is; after the first write an ordinary file at that place
            // (inside the workspace, the editor has switched to the workspace file). Asked where Eclipse
            // writes: a real file can hide under the name of an Eclipse link.
            WritePlace place = WritePlace.of(linked.link());
            // A file there is the editor's own only while the link leads to the editor's target.
            return place.exists() && linked.isOn(place) ? null : Missing.at(place);
        }
        IFile file = input.getAdapter(IFile.class);
        if (file != null) {
            if (file.getLocation() == null) {
                return null;
            }
            // Asked of the disk, never of IFile.exists(): the workspace learns of a file moved or
            // deleted by another program (:!rm %) only at its next refresh, and until then Eclipse's
            // own save of an unchanged editor writes nothing. A dangling link is missing too
            // (Files.exists follows it): Windows lists one as an existing workspace file (see
            // DanglingLinkInput), and its save would write through the link without the ! the rule
            // asks for.
            Path path = Path.of(file.getLocation().toOSString());
            return Files.exists(path) ? null : Missing.at(WritePlace.ofEditorOn(file, path));
        }
        if (input instanceof FileStoreEditorInput store && store.getURI() != null
                && "file".equals(store.getURI().getScheme())) {
            Path path = Path.of(store.getURI());
            return Files.exists(path) ? null : Missing.at(WritePlace.of(path));
        }
        return null;
    }

    /**
     * Opens an empty editor on {@code path}, which does not exist, and shows {@code "name" [New]}.
     * Always by location, also inside a project: as a workspace file the editor would show "File
     * ... does not exist." instead of its text (see the class comment). Code that needs the project
     * finds it from the location ({@link #workspaceFileAt}).
     *
     * <p>A dangling symbolic link opens on its missing target, under the link's name
     * ({@link DanglingLinkInput}): decided from the file system ({@link DanglingLinks}), never from
     * the workspace, which on Windows lists such a link as an existing file. So does one of Eclipse's
     * own links to a missing file ({@link WritePlace}), which the workspace lists as existing on every
     * system, and a new file in a linked folder: under its name in the project it would be written
     * into a real folder made there, hidden behind the link.
     *
     * @param name the name for the message ({@link EditPath#shown})
     */
    static void open(IWorkbenchPage page, Path path, String name) {
        open(page, path, name, IWorkbenchPage.MATCH_INPUT);
    }

    /**
     * {@link #open(IWorkbenchPage, Path, String)} with Eclipse's rule for reusing an editor:
     * {@code MATCH_NONE} gives a new editor even when one has this new file open already, as a Vim
     * split of it ({@code :split new.txt}) needs.
     *
     * @return the editor, or {@code null} when it could not be opened (the reason shown)
     */
    static IEditorPart open(IWorkbenchPage page, Path path, String name, int matchFlags) {
        try {
            String editorId = editorIdFor(path.getFileName().toString());
            WritePlace place = WritePlace.of(path);
            Path target = place.created();
            boolean throughALink = !target.equals(path);
            // A link to a Windows device name: the save below would go to the device.
            String refused = throughALink ? EditPath.whyNotOpened(target, name) : null;
            if (refused != null) {
                HostCommands.showError(EditorAttachManager.textEditorOf(page.getActiveEditor()), refused);
                return null;
            }
            IEditorInput input = throughALink ? new DanglingLinkInput(path, target)
                    : new FileStoreEditorInput(EFS.getLocalFileSystem().getStore(path.toUri()));
            IEditorPart opened = page.openEditor(input, editorId, true, matchFlags);
            ITextEditor text = EditorAttachManager.textEditorOf(opened);
            if (text != null) {
                useWorkspaceEncoding(text, place.workspaceFile());
                // A link to a missing file opens as a new file, as in Vim, but says where :w! would write.
                String note = place.newFileNote();
                String message = "\"" + name + "\" [New]" + (note.isEmpty() ? "" : " " + note);
                // After the plug-in attaches, which the editor's activation has queued.
                Display.getCurrent().asyncExec(() -> HostCommands.showMessage(text, message, false));
            }
            return opened;
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not open a new editor on " + path, e);
            HostCommands.showError(EditorAttachManager.textEditorOf(page.getActiveEditor()),
                    "Could not open \"" + name + "\": " + e.getMessage());
            return null;
        }
    }

    /**
     * Gives a new file's editor the encoding the file will have in the workspace. Opened by
     * location, the editor would use the workspace default, so in a project set to ISO-8859-1 an
     * {@code é} would be written as two UTF-8 bytes. {@code IFile.getCharset()} answers for a file
     * that does not exist too: its folder's or project's encoding. The editor is still empty, so
     * nothing needs to be re-read (which {@code IEncodingSupport.setEncoding} would do).
     */
    private static void useWorkspaceEncoding(ITextEditor editor, IFile workspaceFile) {
        if (workspaceFile == null || !(editor.getDocumentProvider() instanceof IStorageDocumentProvider provider)) {
            return;
        }
        try {
            provider.setEncoding(editor.getEditorInput(), workspaceFile.getCharset());
        } catch (CoreException e) {
            LOG.log(Level.FINE, "No workspace encoding for " + workspaceFile, e);
        }
    }

    /**
     * Gives a new file's editor, right before its first write, the encoding Eclipse will read the
     * written file in. It may differ from the folder's, set when the editor opened empty
     * ({@link #useWorkspaceEncoding}): an XML file's own header names one, and a type of file can have
     * one ({@code .properties}: ISO-8859-1). {@code IFile.getCharsetFor} answers by Eclipse's own rule
     * for a file that does not exist yet: its type and text first, then the folder. Example: in an
     * ISO-8859-1 project a new.xml that says {@code encoding="UTF-8"} is written in UTF-8.
     *
     * <p>An encoding the user chose meanwhile (<i>Edit &gt; Set Encoding</i>) is kept: only the
     * folder's own is replaced (also one chosen that is the same, which nothing tells apart). Not for an
     * editor on the workspace file, which follows it already.
     *
     * @return gives the editor the folder's encoding back, for a write that made no file: the next one goes
     *         by the text again, which may name another encoding by then
     */
    private static Runnable useEncodingOfTheText(ITextEditor editor, IFile workspaceFile) {
        IEditorInput input = editor.getEditorInput();
        IDocument document = documentOfEditor(editor);
        if (workspaceFile == null || document == null || input.getAdapter(IFile.class) != null
                || !(editor.getDocumentProvider() instanceof IStorageDocumentProvider provider)) {
            return () -> { };
        }
        try {
            String folders = workspaceFile.getCharset();
            if (folders.equals(provider.getEncoding(input))) {
                provider.setEncoding(input, workspaceFile.getCharsetFor(new StringReader(document.get())));
                return () -> provider.setEncoding(input, folders);
            }
        } catch (CoreException e) {
            LOG.log(Level.FINE, "No encoding by the text for " + workspaceFile, e);
        }
        return () -> { };
    }

    /**
     * The editor for a new file, chosen by its name only: never the default lookup on the missing
     * file, which picks the system's external editor. An external or in-place (OLE) editor is
     * replaced by the Text Editor, so {@code :e notes.xyz} never launches another program.
     */
    static String editorIdFor(String fileName) {
        try {
            return internalOr(IDE.getEditorDescriptor(fileName, true, false), fileName);
        } catch (Exception e) {
            LOG.log(Level.FINE, "No editor descriptor for " + fileName, e);
        }
        return TEXT_EDITOR;
    }

    /**
     * The editor a file Neovim opens ({@code :e}, {@code gf}, a quickfix jump) gets:
     * {@code descriptor}'s, if it is an editor inside Eclipse for text, else the Text Editor, which
     * shows the file as Vim would. Not:
     * <ul>
     *   <li>an external editor (the system's program for the file) or an in-place one (an OLE
     *       document on Windows): they run something outside Eclipse on the file (0.2.1 security
     *       review: on Windows, {@code :e build.bat} ran the script);</li>
     *   <li>an editor inside Eclipse for a file whose content type is not text. Example: Eclipse's
     *       Web Browser editor is bound to the image content type, which includes {@code svg}, so
     *       {@code :e logo.svg} rendered a cloned repository's SVG and ran its script (file-by-file
     *       security review of 0.2.1). A file with no content type is text, as Eclipse's own
     *       default editor treats it.</li>
     * </ul>
     *
     * <p>This one is for a file outside the workspace (or one that does not exist yet), whose
     * content type only its name gives; a workspace file's goes by {@link #internalOr(IEditorDescriptor, IFile)}.
     *
     * @param fileName the file's name, for its content type ({@code logo.svg})
     */
    static String internalOr(IEditorDescriptor descriptor, String fileName) {
        return isInside(descriptor) && isText(fileName) ? descriptor.getId() : TEXT_EDITOR;
    }

    /**
     * {@link #internalOr(IEditorDescriptor, String)} for a workspace file: its content type as the
     * workspace has it, which is what chose {@code descriptor} ({@code IDE.getEditorDescriptor(IFile)}
     * goes by {@code IFile.getContentDescription}).
     *
     * <p>Why not by the name: a project can map file names to content types of its own
     * (<i>Project Properties › Resource › Content types</i>, stored in its
     * {@code .settings/org.eclipse.core.runtime.prefs}, which a cloned repository brings along).
     * Such a project could map {@code *.n4e} to the image content type, which the Web Browser editor
     * is bound to, and ship an SVG named {@code x.n4e}: by the name alone (the global content types)
     * {@code x.n4e} is text, the browser editor passed, and {@code :e x.n4e} ran the SVG's script.
     * So every content type the workspace could give the file must be text: the one from its
     * description (contents and the project's names), the project's for its name, and the global
     * one for its name. Example: in that project {@code x.n4e} opens in the Text Editor.
     */
    static String internalOr(IEditorDescriptor descriptor, IFile file) {
        return isInside(descriptor) && isText(file) ? descriptor.getId() : TEXT_EDITOR;
    }

    /** Whether {@code descriptor} is an editor inside Eclipse: not external, not in-place (OLE). */
    private static boolean isInside(IEditorDescriptor descriptor) {
        return descriptor != null && descriptor.isInternal() && !descriptor.isOpenExternal()
                && !descriptor.isOpenInPlace()
                // a file once opened with Open With > Neovim Page would show only its refusal
                && !NeovimPageEditor.ID.equals(descriptor.getId());
    }

    /** Whether {@code fileName}'s content type is text, or it has none (see {@link #internalOr}). */
    static boolean isText(String fileName) {
        return isTextKind(Platform.getContentTypeManager().findContentTypeFor(fileName));
    }

    /**
     * Whether every content type the workspace gives {@code file} is text, or it has none (see
     * {@link #internalOr(IEditorDescriptor, IFile)}). A content type that cannot be read (the file
     * is out of sync with the disk) is left out; the ones by name still count.
     */
    static boolean isText(IFile file) {
        List<IContentType> types = new ArrayList<>(3);
        try {
            IContentDescription description = file.getContentDescription();
            if (description != null) {
                types.add(description.getContentType());
            }
        } catch (CoreException e) {
            LOG.log(Level.FINE, "No content description for " + file.getFullPath(), e);
        }
        try {
            types.add(file.getProject().getContentTypeMatcher().findContentTypeFor(file.getName()));
        } catch (CoreException e) {
            LOG.log(Level.FINE, "No project content types for " + file.getFullPath(), e);
        }
        types.add(Platform.getContentTypeManager().findContentTypeFor(file.getName()));
        return types.stream().allMatch(NewFiles::isTextKind);
    }

    /** Whether {@code type} is text, or {@code null} (no content type: text, as Eclipse's default editor has it). */
    private static boolean isTextKind(IContentType type) {
        IContentType text = Platform.getContentTypeManager().getContentType(IContentTypeManager.CT_TEXT);
        return type == null || text == null || type.isKindOf(text);
    }

    /**
     * Writes a new file's editor, creating the file:
     * <ol>
     *   <li>A missing folder fails with E212, unless {@code createFolders} ({@code :w ++p}) creates
     *       it. Checked first, because the provider's save would create missing workspace folders on
     *       its own.</li>
     *   <li>The editor's text is saved through its document provider, which creates the file and
     *       leaves the editor clean, with no dialog. An unchanged editor is written too, for
     *       {@code :w} and {@code :wq} ({@code evenIfUnchanged}): it is marked as changed first,
     *       since the provider writes nothing otherwise. The text is always the editor's, never an
     *       empty file's: an unchanged editor may be a new one (empty) or one whose file was moved
     *       away ({@code :!mv % %.bak}), and only its text tells. {@code :x} and {@code ZZ} write
     *       only changes, as in Vim, so they create nothing.</li>
     * </ol>
     * Then Vim's message, such as {@code "new.txt" [New] 1L, 6B written}.
     *
     * <p>A "missing" file that is a link to a file that does not exist, a symbolic link or one of
     * Eclipse's own, is written only with {@code throughLink} ({@code :w!}): the write would create the
     * link's target, which may be anywhere ({@link DanglingLinks}, {@link WritePlace}).
     *
     * <p>The errors are shown by Neovim (ui2, through {@code nvim_echo}), for the callers that are Eclipse's own
     * commands ({@code :wa}, {@code :wq}). A {@code :w} that Neovim asked for uses {@link #write}
     * instead, which hands the error back for Neovim to report.
     *
     * @param part        the workbench editor ({@code editor} itself, or the multi-page editor around it)
     * @param throughLink {@code :w!}: a dangling link may be written through
     * @return {@code true} if the editor is clean afterward
     */
    static boolean save(ITextEditor editor, IEditorPart part, Missing missing, boolean createFolders,
            boolean evenIfUnchanged, boolean throughLink) {
        DocumentWrite.Result result = write(editor, part, missing, createFolders, evenIfUnchanged, throughLink);
        if (!result.ok()) {
            HostCommands.showError(editor, result.error());
        }
        return result.ok();
    }

    /**
     * {@link #save}, with the error returned instead of shown. Why: a {@code :w} that Neovim asked
     * Eclipse for (its {@code BufWriteCmd}, {@link DocumentWrite}) ends with Neovim reporting the
     * answer. An error shown here first would at once be replaced by Neovim's report of a vaguer
     * one ("Eclipse could not save"); returned, it is the one Neovim shows. Example: {@code :w} of a
     * new file that is a link to a missing file reports the refusal that says {@code :w!} would
     * write there. On success the result's message is empty: the {@code [New]} message is shown
     * here, after the editor's switch to the workspace file (which re-attaches).
     *
     * @return {@link DocumentWrite.Result#saved} if the editor is clean afterward (or nothing needed
     *         writing), otherwise {@link DocumentWrite.Result#failed} with Vim's error
     */
    static DocumentWrite.Result write(ITextEditor editor, IEditorPart part, Missing missing, boolean createFolders,
            boolean evenIfUnchanged, boolean throughLink) {
        boolean changed = part.isDirty();
        if (!changed && !evenIfUnchanged) {
            return DocumentWrite.Result.saved("");
        }
        IDocument text = documentOfEditor(editor);
        if (text != null && text.getLength() > 0) {
            // On no disk until this write succeeds. Marked now, for a write that is refused below (a
            // missing folder, E212): Eclipse closes an unchanged editor when it finds its file gone.
            EclipseFileCommands.markChanged(text);
        }
        if (leadsElsewhere(editor.getEditorInput(), missing.place())) {
            return writeWhereTheNameLeadsNow(editor, part, missing.place(), createFolders, throughLink);
        }
        String refusal = throughLink ? null : missing.place().refusal(editor.getEditorInput().getName());
        if (refusal != null) {
            return DocumentWrite.Result.failed(refusal);
        }
        try {
            // Through a link to a missing file the folder is the target's, on disk; else the file's own.
            IFile inFolder = missing.throughALink() ? null : missing.place().inFolder();
            if (!parentExists(missing.onDisk(), inFolder)) {
                if (!createFolders) {
                    return DocumentWrite.Result.failed(NO_FOLDER);
                }
                createParent(missing.onDisk(), inFolder);
            }
            WorkspaceRefresh.onUi(inFolder);
            if (!throughLink && missing.place().exists()) {
                return DocumentWrite.Result.failed(FILE_EXISTS); // made while this waited, by a build say
            }
            IDocumentProvider provider = editor.getDocumentProvider();
            IEditorInput input = editor.getEditorInput();
            IDocument document = provider.getDocument(input);
            Runnable encodingAsBefore = useEncodingOfTheText(editor, missing.workspaceFile());
            boolean made = false;
            try {
                EclipseFileCommands.writeText(editor);
                refreshWorkspaceFile(missing);
                made = missing.place().exists();
            } finally {
                // An unknown encoding, or a character it cannot hold, say. Not when the write broke off in a
                // file it had made (a full disk): Eclipse reads that one by its text, and :w writes it again.
                if (!made && !Files.exists(missing.onDisk())) {
                    encodingAsBefore.run();
                }
            }
            if (!made) {
                // Whatever the provider did: "written" is said only of a file that is there.
                return DocumentWrite.Result.failed("E212: Can't open file for writing: Eclipse did not create it");
            }
            String written = WrittenMessage.of(input.getName(), true, document.get(), charsetOf(editor, missing));
            boolean clean = !part.isDirty();
            // An editor on the workspace file already (its file was deleted meanwhile) stays as it is.
            if (clean && missing.workspaceFile() != null && part == editor && input.getAdapter(IFile.class) == null) {
                // The location the editor's file buffer was filed under: the target, for a link.
                becomeWorkspaceFileEditor(editor, missing.workspaceFile(), missing.onDisk());
            }
            if (!clean) {
                // The file is written, yet the workbench editor is still modified: a multi-page
                // editor with changes on another page. As before, the write counts as not done.
                return DocumentWrite.Result.failed(written + "; " + part.getTitle() + " still has unsaved changes");
            }
            HostCommands.showMessage(editor, written, false); // after the switch: it re-attaches
            return DocumentWrite.Result.saved("");
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not create " + missing.path(), e);
            return DocumentWrite.Result.failed("E212: Can't open file for writing: " + e.getMessage());
        }
    }

    /**
     * Whether a new file's name leads to another file than the one its editor would write: the link it was
     * opened on was deleted or changed since, or its name became one of Eclipse's links, as by a
     * {@code git pull} that changed {@code .project}.
     *
     * @param place where the name leads now
     */
    private static boolean leadsElsewhere(IEditorInput input, WritePlace place) {
        return input instanceof DanglingLinkInput linked ? !linked.isOn(place)
                : input instanceof FileStoreEditorInput && place.isElsewhere();
    }

    /**
     * The first write of such an editor ({@link #leadsElsewhere}). Vim knows a buffer by its name and
     * writes where the name leads at the time of the {@code :w}. The editor's own save would write the
     * place it was opened on, which the name no longer means, and then report on, or load, another file.
     *
     * <p>Two answers, told apart by one check, whether the name is a link now:
     * <ul>
     *   <li>No: it is a plain file's name, which the user typed and sees. The editor is saved as that
     *       file and moves there ({@link OtherFileWrites#saveAs}); a file that is there needs
     *       {@code !}. Example: {@code :e out.txt}, a link to {@code /home/you/notes/x.txt}; a pull
     *       takes the link away and brings a real {@code out.txt}. {@code :w} is refused (E13),
     *       {@code :w!} writes the project's {@code out.txt}, and {@code x.txt} is never made.</li>
     *   <li>Yes: refused, with {@code !} too. The user saw where the old link led (the {@code [New]}
     *       message) and gave the {@code !} for that place, not for the one a pull put there. The
     *       message names the new one.</li>
     * </ul>
     * Also refused is an editor that cannot move: a page of a multi-page editor, or one of two editors
     * on the document.
     */
    private static DocumentWrite.Result writeWhereTheNameLeadsNow(ITextEditor editor, IEditorPart part,
            WritePlace place, boolean createFolders, boolean throughLink) {
        String name = editor.getEditorInput().getName();
        boolean aLink = place.isElsewhere() || Files.isSymbolicLink(place.named());
        if (aLink || part != editor || EditorAttachManager.getInstance().isShownInAnotherEditor(editor)) {
            return DocumentWrite.Result.failed("E212: Can't open file for writing: \"" + name + "\" leads to "
                    + place.shownPlace() + " since it was opened; write it under another name (:w name)");
        }
        if (!throughLink && place.exists()) {
            return DocumentWrite.Result.failed(FILE_EXISTS);
        }
        DocumentWrite.Result result = OtherFileWrites.saveAs(editor, place.named(), createFolders, throughLink);
        if (!result.ok()) {
            return result;
        }
        HostCommands.showMessage(editor, result.message(), false);
        return DocumentWrite.Result.saved("");
    }

    /**
     * Switches a new file's editor, opened by location, to the workspace file now that it exists.
     *
     * <p>Why: an editor opened by location writes to disk without telling the workspace, so every
     * later save would leave the workspace out of date (a stale Project Explorer, no build), and
     * project features such as problem markers and a Java editor's code assist work only for
     * workspace files. Eclipse's own File › Open File makes the same switch for a file inside a
     * project ({@code IDE.openEditorOnFileStore}).
     *
     * <p>The Neovim buffer stays the same ({@link EditorAttachManager#replaceInputKeepingBuffer}),
     * so undo, marks and the buffer number survive, as they do in Vim after {@code :w}. Eclipse's
     * own undo history starts over, as for any new input. Not switched (only logged) when another
     * editor shows the same document or the editor cannot take a new input; that editor then
     * stays as it is, saving to disk.
     *
     * @param path the file's location, under which Eclipse kept the editor's old file buffer
     */
    private static void becomeWorkspaceFileEditor(ITextEditor editor, IFile workspaceFile, Path path) {
        try {
            if (EditorAttachManager.getInstance().replaceInputKeepingBuffer(editor, new FileEditorInput(workspaceFile))) {
                releaseLeftOverBuffer(path, documentOfEditor(editor));
            } else {
                LOG.fine("Kept the location input of " + workspaceFile + ": shared or not reusable");
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not switch the editor to the workspace file " + workspaceFile, e);
        }
    }

    /**
     * Releases the file buffer the editor had while it was opened by location, which Eclipse fails to
     * release itself. Without this, the next {@code :e} of the same name, after the file was deleted,
     * showed the old text in a clean editor.
     *
     * <p>Why Eclipse misses it: file buffers are kept under a key that
     * {@code FileBuffers.normalizeLocation} computes, both when they are connected and when they are
     * disconnected. For a location inside a project the key is the workspace path
     * ({@code /proj/new.txt}) only once the file exists, and the location itself
     * ({@code /ws/proj/new.txt}) before. The editor connected while the file did not exist, so its
     * buffer is kept under the location; when the switch disconnects it, the file exists, the key
     * comes out as the workspace path, nothing is found there, and the buffer stays connected, with
     * its text, until Eclipse exits. The next editor opened by location on that path, once the file
     * is gone again, connects to it and shows that text.
     *
     * <p>Releasing it here, by the location without normalizing ({@code LocationKind.LOCATION}),
     * ends that one connection. Only a buffer that is not the editor's current one is released, and
     * the switch is made only when no other editor shows the document, so no other user of the
     * buffer is cut off.
     */
    private static void releaseLeftOverBuffer(Path path, IDocument current) {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        IPath location = IPath.fromOSString(path.toString());
        ITextFileBuffer leftOver = manager.getTextFileBuffer(location, LocationKind.LOCATION);
        if (leftOver == null || leftOver.getDocument() == current) {
            return;
        }
        try {
            manager.disconnect(location, LocationKind.LOCATION, null);
        } catch (CoreException e) {
            LOG.log(Level.FINE, "Could not release the old file buffer of " + path, e);
        }
    }

    private static IDocument documentOfEditor(ITextEditor editor) {
        IDocumentProvider provider = editor.getDocumentProvider();
        return provider == null ? null : provider.getDocument(editor.getEditorInput());
    }

    /**
     * Whether the folder a write to {@code target} creates the file in exists. Asked of the disk,
     * never of the workspace, which has not seen a folder made by another program ({@code :!mkdir
     * docs}) and still lists one that is gone. For a dangling link's target too: Vim's {@code :w!}
     * through such a link fails with E212 when the target's folder is missing.
     *
     * @param workspaceFile {@code target}'s workspace file, or {@code null} outside the workspace
     */
    static boolean parentExists(Path target, IFile workspaceFile) {
        Path parent = parentOf(target, workspaceFile);
        return parent != null && Files.isDirectory(parent);
    }

    /**
     * Creates the folder of {@code target} and its missing parents on disk, for {@code ++p}. The
     * caller tells the workspace ({@link WorkspaceRefresh}).
     */
    static void createParent(Path target, IFile workspaceFile) throws Exception {
        Path parent = parentOf(target, workspaceFile);
        if (parent == null) {
            throw new CoreException(Status.error("no folder on disk for " + target)); // a virtual folder
        }
        Files.createDirectories(parent);
    }

    /**
     * The folder on disk Eclipse writes {@code target} in: the workspace folder's own location, which
     * for a linked folder is its target, not the path as written; {@code null} for a virtual folder.
     */
    private static Path parentOf(Path target, IFile workspaceFile) {
        if (workspaceFile == null) {
            return target.toAbsolutePath().getParent();
        }
        IPath location = workspaceFile.getParent().getLocation();
        return location == null ? null : location.toPath();
    }

    /**
     * Makes a file just written to disk inside a project known to the workspace: without it the
     * Project Explorer does not show it and reading it through the workspace fails ("Resource ...
     * does not exist") until a manual refresh (F5).
     */
    private static void refreshWorkspaceFile(Missing missing) throws CoreException {
        if (missing.workspaceFile() != null) {
            missing.workspaceFile().refreshLocal(IResource.DEPTH_ZERO, null);
        }
        // A link's target in a project of its own (or the same one) is a new workspace file too.
        IFile target = missing.throughALink() ? workspaceFileAt(missing.onDisk()) : null;
        if (target != null) {
            target.refreshLocal(IResource.DEPTH_ZERO, null);
        }
    }

    /** The encoding the file was written in, for the byte count. */
    private static Charset charsetOf(ITextEditor editor, Missing missing) {
        try {
            if (missing.workspaceFile() != null && missing.workspaceFile().exists()) {
                return Charset.forName(missing.workspaceFile().getCharset());
            }
            IEncodingSupport encoding = editor.getAdapter(IEncodingSupport.class);
            if (encoding != null) {
                String name = encoding.getEncoding() != null ? encoding.getEncoding() : encoding.getDefaultEncoding();
                if (name != null) {
                    return Charset.forName(name);
                }
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Unknown encoding for " + missing.path(), e);
        }
        return StandardCharsets.UTF_8;
    }
}
