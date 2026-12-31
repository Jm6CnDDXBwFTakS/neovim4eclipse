// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IReusableEditor;
import org.eclipse.ui.ide.FileStoreEditorInput;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentWrite;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TextEncoding;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TextLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WrittenMessage;

/**
 * Writes that Neovim asks for to a file other than the editor's own. {@code :w other.txt} is a copy, as in Vim: the document's text goes to {@code other.txt},
 * and the editor stays on its own file with its unsaved changes, so {@code :w} afterwards still
 * saves the editor. {@code :5,10w part.txt} writes those lines only ({@link #lines}), and
 * {@code :w >> log.txt} adds lines to the end of a file ({@link #append}); a link to a
 * file that does not exist, symbolic or Eclipse's own, is written through only with {@code !}
 * ({@link WritePlace}). {@code :saveas new.txt}
 * is Eclipse's Save As without its dialog: the editor moves to the new file ({@link #saveAs}). Neovim decides which
 * writes these are (the write hooks in {@code core/LuaScripts.DOCUMENT_BUFFER_MODULE}) and has
 * already refused an existing file without {@code !} (E13), except one behind a link of Eclipse's own,
 * which only Eclipse sees and refuses here ({@link WritePlace}). The one choice made here: a copy of an
 * untitled editor is a save as ({@link #copyOrSaveAs}), as Vim names a buffer without a file after
 * the file it writes; Neovim learns it from the answer.
 *
 * <p>How a copy is written, and why:
 * <ul>
 *   <li><b>In the editor's encoding</b>, as Vim writes a copy with the buffer's
 *       {@code 'fileencoding'}. A file Eclipse would read back as another text (the project's
 *       default differs, or its type's: {@code .properties} is ISO-8859-1) gets that encoding
 *       set on it ({@code IFile.setCharset}). Example: a copy of an ISO-8859-1 file into a UTF-8
 *       project is ISO-8859-1, and Eclipse knows it. A text that reads the same either way (plain
 *       ASCII) sets nothing, since the setting is a line in the project's {@code .settings}.</li>
 *   <li><b>Through the workspace</b> for a file inside an open project ({@code IFile.create} or
 *       {@code setContents}), so the Project Explorer shows it at once; directly to disk for any
 *       other file.</li>
 *   <li><b>Never over unsaved changes.</b> If an Eclipse editor has the target open with unsaved
 *       changes, the copy is refused, even with {@code !}: the editor would keep its text and show
 *       "File Changed" when next activated, and one of the two texts would be lost.
 *       An editor without unsaved changes reloads the new text, and its Neovim buffer follows.</li>
 *   <li><b>No save actions.</b> Eclipse's save actions (format on save, organize imports) belong to
 *       an editor's save; a copy is the text as it is, as in Vim.</li>
 *   <li>A character the editor's encoding cannot hold fails the write whole, with {@code !} too
 *       ({@link TextEncoding}): a {@code ?} in its place would lose it.</li>
 *   <li>With {@code ++ff=dos} the written lines end in {@code \r\n}, and the editor's text stays as it is.</li>
 *   <li>A missing folder fails with E212, unless {@code ++p} creates it, as for a new file
 *       ({@link NewFiles}). An append to a missing file needs {@code !}, as in Vim
 *       ({@code :w! >> log.txt}); without it, E212.</li>
 * </ul>
 *
 * <p>UI thread only.
 */
final class OtherFileWrites {

    private static final Logger LOG = Logger.getLogger(OtherFileWrites.class.getName());

    private OtherFileWrites() {
    }

    /**
     * Writes {@code editor}'s whole text to {@code target}, as {@code :w target} does in Vim.
     *
     * @param target        the file, a full path ({@code /ws/proj/other.txt})
     * @param createFolders {@code ++p}: its missing folders may be created
     * @param throughLink   {@code !}: a symbolic link to a missing file may be written through
     *                      ({@link DanglingLinks})
     * @return Vim's written message ({@code "other.txt" [New] 3L, 12B written}), or why not
     */
    static DocumentWrite.Result copy(ITextEditor editor, Path target, boolean createFolders, boolean throughLink,
            Optional<LineEndings.Format> format) {
        IDocument document = documentOf(editor);
        if (document == null) {
            return DocumentWrite.Result.failed(editor.getTitle() + " has no text to copy");
        }
        return write(target, inFormat(document.get(), format), 1, EclipseFileCommands.charsetOf(editor), false, true, createFolders,
                throughLink);
    }

    /**
     * Writes lines {@code first} to {@code last} (1-based) of {@code editor}'s text to {@code target},
     * which they replace, as {@code :5,10w target} does in Vim. Example: {@code :2,3w part.txt} of
     * {@code "a\nb\nc\n"} makes {@code part.txt} {@code "b\nc\n"}.
     *
     * @param throughLink {@code !}: a symbolic link to a missing file may be written through
     */
    static DocumentWrite.Result lines(ITextEditor editor, Path target, int first, int last, boolean createFolders,
            boolean throughLink, Optional<LineEndings.Format> format) {
        IDocument document = documentOf(editor);
        if (document == null) {
            return DocumentWrite.Result.failed(editor.getTitle() + " has no text to write");
        }
        return write(target, inFormat(TextLines.of(document.get(), first, last), format), first,
                EclipseFileCommands.charsetOf(editor), false, true, createFolders, throughLink);
    }

    /**
     * Adds lines {@code first} to {@code last} (1-based) of {@code editor}'s text to the end of
     * {@code target}, as {@code :5,10w >> target} does in Vim; {@code :w >> target} sends all lines.
     *
     * @param force {@code !}: a missing file is created ({@code :w! >> log.txt}), also through a
     *              symbolic link to it; without it, E212
     */
    static DocumentWrite.Result append(ITextEditor editor, Path target, int first, int last, boolean force,
            boolean createFolders, Optional<LineEndings.Format> format) {
        IDocument document = documentOf(editor);
        if (document == null) {
            return DocumentWrite.Result.failed(editor.getTitle() + " has no text to write");
        }
        return write(target, inFormat(TextLines.of(document.get(), first, last), format), first,
                EclipseFileCommands.charsetOf(editor), true, force, createFolders, force);
    }

    /** {@code text} as it is written: with {@code ++ff}, its line ends in that format; the document keeps its own. */
    private static String inFormat(String text, Optional<LineEndings.Format> format) {
        return format.map(f -> f.convert(text)).orElse(text);
    }

    /**
     * {@code :w target} and {@code :wq target} for an editor: a {@link #copy}, except for an editor
     * without a file of its own (an untitled one, {@link EditorAttachManager#hasNoFile}), which is
     * saved as {@code target} and then shows it ({@link #saveAs}), as Vim names a buffer without a
     * file after the file it writes ({@code :help cpo-F}). Neovim learns which from the answer
     * ({@link DocumentWrite.Result#savedAs}) and renames its buffer. The one place this is decided,
     * for Neovim's {@code :w} and Eclipse's {@code :wq} alike.
     *
     * <p>An untitled document shown in two editors (Window › Editor › Clone) gets a copy, as before:
     * {@link #saveAs} can move only one editor, and the other would be left on a document that no
     * longer exists. Example: {@code :w notes.txt} in a cloned untitled editor writes
     * {@code notes.txt}, and both editors stay untitled.
     *
     * @param part        the workbench part showing {@code editor}; a page of a multi-page editor gets a copy
     * @param throughLink {@code !}: a symbolic link to a missing file may be written through
     */
    static DocumentWrite.Result copyOrSaveAs(ITextEditor editor, IEditorPart part, Path target, boolean createFolders,
            boolean throughLink, Optional<LineEndings.Format> format) {
        boolean saveAs = part == editor && EditorAttachManager.hasNoFile(editor.getEditorInput())
                && !EditorAttachManager.getInstance().isShownInAnotherEditor(editor);
        return saveAs ? saveAs(editor, target, createFolders, throughLink, format)
                : copy(editor, target, createFolders, throughLink, format);
    }

    /**
     * Saves {@code editor}'s document as {@code target} and moves the editor there, as
     * {@code :saveas target} does in Vim and File › Save As in Eclipse. Neovim has already renamed its
     * buffer to {@code target}; the editor
     * keeps that buffer, with its undo history and marks. The old file stays as it was on disk.
     *
     * <p>How: as Eclipse's own Save As ({@code AbstractDecoratedTextEditor.performSaveAs}) without the
     * dialog. The document provider saves the document to the new input, then the editor takes that
     * input ({@link EditorAttachManager#replaceInputKeepingBuffer}). Experiment X4 checked it for a
     * workspace file, a file outside the workspace and a Java file. Eclipse's save actions do not run
     * in such a save (format on save leaves the text as it was); a {@code :w} afterwards runs them.
     *
     * <p>Refused when another Eclipse editor has {@code target} open (Vim's E139 is for a file another
     * buffer has; Neovim gives it itself when that editor has a Neovim buffer), and for an editor
     * that cannot take another file (a part of a multi-page editor, say).
     *
     * @param createFolders {@code ++p}: missing folders may be created
     * @param throughLink   {@code :saveas!}: a symbolic link to a missing file may be written through
     * @param format        {@code ++ff=dos}: the document gets those line endings, right before it is saved, so a
     *                      refused command leaves the open text alone
     */
    static DocumentWrite.Result saveAs(ITextEditor editor, Path target, boolean createFolders, boolean throughLink,
            Optional<LineEndings.Format> format) {
        String name = target.getFileName() == null ? target.toString() : target.getFileName().toString();
        WritePlace place = WritePlace.of(target);
        String refusal = whyNotWritten(place, name, false, throughLink);
        if (refusal != null) {
            return DocumentWrite.Result.failed(refusal);
        }
        IDocumentProvider provider = editor.getDocumentProvider();
        IDocument document = documentOf(editor);
        if (provider == null || document == null || !(editor instanceof IReusableEditor)) {
            return DocumentWrite.Result.failed("Eclipse cannot save " + editor.getTitle() + " as another file here; use File > Save As");
        }
        IFile workspaceFile = place.workspaceFile();
        if (openBufferOf(place) != null) {
            return DocumentWrite.Result.failed(loadedElsewhere(name));
        }
        if (format.isPresent() && EditorAttachManager.getInstance().isShownInAnotherEditor(editor)) {
            // The editors stay on their own file (below), so its text keeps its line endings.
            DocumentWrite.Result written = copy(editor, target, createFolders, throughLink, format);
            return written.ok() ? DocumentWrite.Result.failed(savedButNotMoved(name, editor)) : written;
        }
        final boolean created;
        final IEditorInput input;
        try {
            if (!NewFiles.parentExists(place.onDisk(), place.inFolder())) {
                if (!createFolders) {
                    return DocumentWrite.Result.failed(NewFiles.NO_FOLDER);
                }
                NewFiles.createParent(place.onDisk(), place.inFolder());
            }
            created = !place.exists();
            input = workspaceFile != null ? new FileEditorInput(workspaceFile)
                    : new FileStoreEditorInput(EFS.getLocalFileSystem().getStore(target.toUri()));
            String end = place.end();
            // Held, so that what is decided here is still so when the file is written.
            String changed = WorkspaceRefresh.holdOnUi(workspaceFile, () -> {
                String since = whyNotAfterTheWait(place, end, name, created, throughLink);
                if (since != null) {
                    return since;
                }
                if (openBufferOf(place) != null) {
                    return loadedElsewhere(name); // opened while this waited
                }
                format.ifPresent(f -> EditorAttachManager.getInstance().convert(editor, f));
                provider.aboutToChange(input);
                try {
                    provider.saveDocument(new NullProgressMonitor(), input, document, true);
                } catch (Exception e) {
                    releaseBufferOfAFailedSave(target, workspaceFile);
                    throw e;
                } finally {
                    provider.changed(input);
                }
                if (workspaceFile != null) {
                    workspaceFile.refreshLocal(IResource.DEPTH_ZERO, null);
                }
                return null;
            });
            if (changed != null) {
                return DocumentWrite.Result.failed(changed);
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Saving " + editor.getTitle() + " as " + target + " failed", e);
            return DocumentWrite.Result.failed("E212: Can't open file for writing: " + e.getMessage());
        }
        // The file is written from here on. A failure to move the editor there is no E212, which
        // would say nothing was saved and invite a second :saveas over the file just written.
        try {
            if (!EditorAttachManager.getInstance().replaceInputKeepingBuffer(editor, input)) {
                // Another editor shows the same document: that one would be left on the old file.
                return DocumentWrite.Result.failed(savedButNotMoved(name, editor));
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Saved " + target + ", but could not move " + editor.getTitle() + " to it", e);
            if (input.equals(editor.getEditorInput())) {
                // The editor shows the new file; only Neovim's attach failed. A success for Neovim,
                // so its buffer keeps the new name too, and says what is missing.
                return DocumentWrite.Result.savedAs(WrittenMessage.of(name, created, document.get(),
                        EclipseFileCommands.charsetOf(editor)) + "; Neovim is not attached to it (see the Error Log)",
                        target.toString());
            }
            return DocumentWrite.Result.failed("Saved " + name + ", but Eclipse could not move this editor to it"
                    + " (see the Error Log); open " + name + " to edit it");
        }
        return DocumentWrite.Result.savedAs(WrittenMessage.of(name, created, document.get(),
                EclipseFileCommands.charsetOf(editor)), target.toString());
    }

    /** Another editor shows the same document, so {@code :saveas} left this one on its file. */
    private static String savedButNotMoved(String name, ITextEditor editor) {
        return "Saved " + name + ", but another editor shows this document, so this one stays on " + editor.getTitle();
    }

    /**
     * Writes {@code text} to {@code target} in {@code charset}, replacing the file or, with
     * {@code append}, after its text; see the class comment.
     *
     * @param mayCreate   whether a missing file may be made (an append needs {@code !} for it)
     * @param throughLink whether a symbolic link to a missing file may be written through, which
     *                    creates its target wherever it points ({@link DanglingLinks}): only with
     *                    {@code !}. Neovim's own E13 check before the write follows links, so it lets
     *                    such a link pass as a missing file. Also {@code !} for a file behind one of
     *                    Eclipse's own links ({@link WritePlace}).
     */
    private static DocumentWrite.Result write(Path target, String text, int firstLine, Charset charset, boolean append,
            boolean mayCreate, boolean createFolders, boolean throughLink) {
        String name = target.getFileName() == null ? target.toString() : target.getFileName().toString();
        WritePlace place = WritePlace.of(target);
        String refusal = whyNotWritten(place, name, append, throughLink);
        if (refusal != null) {
            return DocumentWrite.Result.failed(refusal);
        }
        // A device or a pipe named by its own path goes straight to disk, although a project links to it:
        // the workspace would first read the old text for its Local History, and that read may never end.
        IFile workspaceFile = EditPath.whyNotOpened(place.onDisk(), name) == null ? place.workspaceFile() : null;
        String inAnEditor = whyNotOverAnOpenFile(place, name);
        if (inAnEditor != null) {
            return DocumentWrite.Result.failed(inAnEditor);
        }
        // Before anything is created: a copy that would lose a character is not written at all, as
        // Eclipse's own save refuses it. After it, :wq! would close the editor that has the text.
        TextEncoding.Encoded encoded = TextEncoding.encode(text, charset, firstLine);
        if (!encoded.ok()) {
            return DocumentWrite.Result.failed(encoded.error());
        }
        try {
            boolean created = !place.exists();
            if (created && !mayCreate) {
                return DocumentWrite.Result.failed("E212: Can't open file for writing: no such file or directory");
            }
            if (!NewFiles.parentExists(place.onDisk(), place.inFolder())) {
                if (!createFolders) {
                    return DocumentWrite.Result.failed(NewFiles.NO_FOLDER);
                }
                NewFiles.createParent(place.onDisk(), place.inFolder());
            }
            byte[] bytes = encoded.bytes();
            String end = place.end();
            // Held, so that what is decided here is still so when the file is written.
            String changed = WorkspaceRefresh.holdOnUi(workspaceFile, () -> {
                String since = whyNotAfterTheWait(place, end, name, created, throughLink);
                if (since == null) {
                    since = whyNotOverAnOpenFile(place, name); // opened, or typed in, while this waited
                }
                if (since != null) {
                    return since;
                }
                if (workspaceFile != null) {
                    writeWorkspaceFile(workspaceFile, bytes, charset, append);
                    return null;
                }
                if (append) {
                    Files.write(target, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } else {
                    Files.write(target, bytes);
                }
                ITextFileBuffer open = openBufferOf(place);
                if (open != null) {
                    open.revert(null); // no workspace to tell the editor; it would ask "File Changed"
                }
                return null;
            });
            if (changed != null) {
                return DocumentWrite.Result.failed(changed);
            }
            return DocumentWrite.Result.saved(append ? WrittenMessage.appended(name, created, text, charset)
                    : WrittenMessage.of(name, created, text, charset));
        } catch (Exception e) {
            LOG.log(Level.FINE, "Writing " + target + " for Neovim failed", e);
            return DocumentWrite.Result.failed("E212: Can't open file for writing: " + e.getMessage());
        }
    }

    /**
     * Why a write that was allowed is refused now that the workspace is held, or {@code null}. The wait for it
     * may have been a build's or a {@code git pull}'s, which can make the file or put a link there.
     *
     * @param end     where the write was to end, before the wait ({@link WritePlace#end})
     * @param created whether there was no file yet
     */
    private static String whyNotAfterTheWait(WritePlace place, String end, String shown, boolean created, boolean bang) {
        String moved = place.movedSince(end, shown);
        return moved != null ? moved : created && !bang && place.exists() ? NewFiles.FILE_EXISTS : null;
    }

    /** Why a copy over a file that an Eclipse editor has open is refused, or {@code null}: its changes would be lost. */
    private static String whyNotOverAnOpenFile(WritePlace place, String shown) {
        ITextFileBuffer open = openBufferOf(place);
        if (open != null && place.isElsewhere()) {
            // Neovim gives this error itself, but for a file it knows by the name written: not for one
            // behind an Eclipse link, whose buffer has the file's real name.
            return loadedElsewhere(shown);
        }
        return open != null && open.isDirty()
                ? "\"" + shown + "\" has unsaved changes in an Eclipse editor; save or close it first" : null;
    }

    /**
     * Why a write to {@code place} is refused before anything is asked of the file, or {@code null}. With
     * {@code !} too, a name in a project that leads to a device or a pipe
     * ({@link EditPath#whyNotOpened}): Eclipse reads the old text before it writes, on the UI thread, and a
     * read of a pipe or of {@code /dev/zero} never ends. A cloned project can bring such a link along. A
     * place outside the projects is the user's own words: {@code :w! /dev/null} is written as in Vim.
     * Nor is a link that leads nowhere ({@link WritePlace#leadsNowhere}).
     */
    private static String whyNotWritten(WritePlace place, String shown, boolean append, boolean bang) {
        IFile file = place.workspaceFile();
        // Not elsewhere, yet behind an Eclipse link: named by its real place, so outside the project.
        boolean byANameInAProject = place.isElsewhere() || file != null && !file.isLinked(IResource.CHECK_ANCESTORS);
        if (place.leadsNowhere()) {
            return "E212: Can't open file for writing: \"" + shown + "\" is a link to " + place.shownPlace()
                    + ", which Eclipse cannot resolve";
        }
        String notAFile = byANameInAProject ? EditPath.whyNotOpened(place.onDisk(), shown) : null;
        return notAFile != null ? notAFile : bang ? null : refusal(place, shown, append);
    }

    /**
     * Why a write without {@code !} to {@code place} is refused, or {@code null}: it is a link to a
     * missing file, or the file is there and Neovim could not see it (E13), since Neovim looks at the
     * path as named. What Neovim could see it has decided itself, by {@code 'writeany'} too. An append
     * keeps the lines of an existing file, and needs no {@code !} for it, as in Vim.
     */
    private static String refusal(WritePlace place, String shown, boolean append) {
        String link = place.refusal(shown);
        if (link != null) {
            return link;
        }
        boolean seenByNeovim = !place.isElsewhere() && Files.exists(place.named());
        return !append && place.exists() && !seenByNeovim ? NewFiles.FILE_EXISTS : null;
    }

    private static void writeWorkspaceFile(IFile file, byte[] bytes, Charset charset, boolean append) throws Exception {
        file.refreshLocal(IResource.DEPTH_ZERO, null); // a file made outside Eclipse is overwritten, not created twice
        boolean existed = file.exists();
        if (existed && append) {
            // The lines before keep the file's encoding, so it is not changed for the added ones.
            file.appendContents(new ByteArrayInputStream(bytes), IResource.FORCE | IResource.KEEP_HISTORY, null);
            return;
        }
        if (existed) {
            file.setContents(new ByteArrayInputStream(bytes), IResource.FORCE | IResource.KEEP_HISTORY, null);
        } else {
            file.create(new ByteArrayInputStream(bytes), IResource.FORCE, null);
        }
        try {
            if (!readsAsWritten(file, bytes, charset)) {
                file.setCharset(charset.name(), null);
            }
        } catch (CoreException e) {
            // The text is written. E212 here ("can't open file") would say it is not. Example: the project's
            // .settings folder is read-only.
            LOG.log(Level.WARNING, "Eclipse could not be told that " + file.getFullPath() + " is in " + charset, e);
        }
    }

    /**
     * Whether Eclipse, which picks the encoding by the file's own setting, its type, its text, then its folder,
     * reads {@code bytes} as the text that was written in {@code charset}. Not if it would pick one that Java
     * does not have: an XML file's {@code encoding="nonsense"}.
     */
    private static boolean readsAsWritten(IFile file, byte[] bytes, Charset charset) throws CoreException {
        try {
            Charset read = Charset.forName(file.getCharset());
            return read.equals(charset) || new String(bytes, read).equals(new String(bytes, charset));
        } catch (IllegalArgumentException e) { // no such encoding, or no name of one
            return false;
        }
    }

    /**
     * The file buffer of an Eclipse editor open on the file at {@code place}, or {@code null}. Every open
     * buffer is asked for its real place, and compared by the one path rule, which follows symbolic links
     * ({@link FilePaths#same}). A lookup by name would miss names: the editor may have come by the real
     * path, by another Eclipse link to the file, or by a symbolic link to it or to a folder above it.
     */
    private static ITextFileBuffer openBufferOf(WritePlace place) {
        return openBuffersOf(place).findFirst().orElse(null);
    }

    /** All of them: two Eclipse links to one file, open in two editors, have a buffer each. */
    private static Stream<ITextFileBuffer> openBuffersOf(WritePlace place) {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        // The first are those of workspace files and paths, the second those of files outside the workspace.
        return Stream.of(manager.getFileBuffers(), manager.getFileStoreFileBuffers()).flatMap(Arrays::stream)
                .filter(ITextFileBuffer.class::isInstance).map(ITextFileBuffer.class::cast)
                .filter(buffer -> isAt(buffer, place));
    }

    /**
     * Whether {@code target} is {@code editor}'s own file under another name, which Neovim takes for
     * another file's. Neovim knows the buffer by one name, and an Eclipse link is not on the disk. Two
     * examples with {@code out.txt}, a link to {@code /home/you/notes/x.txt}: the buffer of an existing
     * file has the real name, so {@code :w out.txt} is such a write; that of a new one has the link's, so
     * {@code :w /home/you/notes/x.txt} is.
     *
     * <p>Two things must hold. The editor's document is the one Eclipse has open on the file at
     * {@code target} (another editor's document on the same file is not its own). And the editor's own
     * name still leads there: a save writes where that name leads, so after a link was changed
     * ({@link NewFiles#write}) it would write a file that {@code target} does not name.
     */
    static boolean isOwnByAnotherName(ITextEditor editor, Path target) {
        IDocument document = documentOf(editor);
        Path own = EditorAttachManager.fileOf(editor.getEditorInput());
        if (document == null || own == null) {
            return false;
        }
        WritePlace place = WritePlace.of(target);
        return openBuffersOf(place).anyMatch(buffer -> buffer.getDocument() == document)
                && FilePaths.same(WritePlace.of(own).created(), place.created());
    }

    private static boolean isAt(ITextFileBuffer buffer, WritePlace place) {
        IFile file = place.workspaceFile();
        if (file != null && file.getFullPath().equals(buffer.getLocation())) {
            return true; // also a file on a server, which has no place on the disk
        }
        try {
            IFileStore store = buffer.getFileStore();
            File local = store == null ? null : store.toLocalFile(EFS.NONE, null);
            return local != null && FilePaths.same(local.toPath(), place.onDisk());
        } catch (CoreException e) {
            LOG.log(Level.FINE, "No local file for the open " + buffer.getLocation(), e);
            return false;
        }
    }

    /** Vim's refusal of a write over a file another buffer has, with {@code !} too. */
    private static String loadedElsewhere(String name) {
        return "E139: File is loaded in another buffer (an Eclipse editor has \"" + name + "\" open)";
    }

    /**
     * Releases the file buffer Eclipse keeps connected for {@code target} when a save under a new name
     * fails: {@code TextFileDocumentProvider.createFileFromDocument} (and {@code createFileStoreFromDocument})
     * connects a buffer, writes it and disconnects it, but not when the write throws. Left connected,
     * {@link #openBufferOf} finds it at every later try, and {@code :w notes.txt} is refused with E139 until
     * Eclipse exits. Example: the text has an arrow, the project is ISO-8859-1; the write fails, the arrow
     * is removed, {@code :w notes.txt} again.
     *
     * <p>Safe because {@link #saveAs} saves only when no buffer is open on {@code target}, asked right before:
     * one that is there after the failure is the one the failed save connected, and nobody else's.
     */
    private static void releaseBufferOfAFailedSave(Path target, IFile workspaceFile) {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        try {
            // Both do nothing when there is no such buffer (the save failed before connecting one).
            if (workspaceFile != null) {
                manager.disconnect(workspaceFile.getFullPath(), LocationKind.IFILE, null);
            } else {
                manager.disconnectFileStore(EFS.getLocalFileSystem().getStore(target.toUri()), null);
            }
        } catch (CoreException e) {
            LOG.log(Level.FINE, "Could not release the file buffer of " + target, e);
        }
    }

    private static IDocument documentOf(ITextEditor editor) {
        IDocumentProvider provider = editor.getDocumentProvider();
        return provider == null ? null : provider.getDocument(editor.getEditorInput());
    }
}
