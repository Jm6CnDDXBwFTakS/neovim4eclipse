// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.IWorkbenchWizard;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.editors.text.IEncodingSupport;
import org.eclipse.ui.ide.FileStoreEditorInput;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.IDocumentProviderExtension3;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.ui.wizards.IWizardDescriptor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EnewEditors;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WrittenMessage;

/**
 * Vim's file commands carried out by Eclipse: save, close, open and revert. Which command means
 * what is decided by {@link io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand}; the
 * dispatching is done by {@link HostCommands}.
 *
 * <p>Why Eclipse: Neovim's buffers are copies the plug-in keeps in step with Eclipse's documents;
 * the IDE owns the files. A Neovim {@code :w} would write the copy, behind Eclipse's back.
 *
 * <p>UI thread only.
 */
public final class EclipseFileCommands {

    private static final Logger LOG = Logger.getLogger(EclipseFileCommands.class.getName());

    private EclipseFileCommands() {
    }

    /**
     * Vim's message after a write of {@code editor}'s file, as Neovim would show it:
     * {@code "Clazz.java" 12L, 140B written}, the bytes counted in the file's encoding
     * ({@link WrittenMessage}). UI thread.
     */
    static String writtenMessage(ITextEditor editor) {
        IEditorInput input = editor.getEditorInput();
        IDocument document = editor.getDocumentProvider() == null ? null
                : editor.getDocumentProvider().getDocument(input);
        return WrittenMessage.of(input.getName(), false, document == null ? "" : document.get(), charsetOf(editor));
    }

    /** The encoding the editor saves in: the workspace file's, the editor's, or UTF-8. */
    static Charset charsetOf(ITextEditor editor) {
        try {
            IFile file = editor.getEditorInput().getAdapter(IFile.class);
            if (file != null && file.exists()) {
                return Charset.forName(file.getCharset());
            }
            IEncodingSupport encoding = editor.getAdapter(IEncodingSupport.class);
            if (encoding != null) {
                String name = encoding.getEncoding() != null ? encoding.getEncoding() : encoding.getDefaultEncoding();
                if (name != null) {
                    return Charset.forName(name);
                }
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Unknown encoding for " + editor.getTitle(), e);
        }
        return StandardCharsets.UTF_8;
    }

    /**
     * Whether {@code editor} shows a text that is no file and that Eclipse does not let anyone change: an old
     * revision from the history, the source of a class in a library. Not a class file in a project's own
     * folder, which counts as a file there, nor a file that is read-only on disk: Eclipse offers
     * to make that one writable at the first change. UI thread.
     */
    static boolean isShownOnly(ITextEditor editor) {
        IEditorInput input = editor.getEditorInput();
        return !(input instanceof IFileEditorInput) && !(input instanceof IURIEditorInput) && !editor.isEditable();
    }

    /**
     * Saves a workbench editor (a multi-page editor as a whole) if it is dirty. UI thread.
     *
     * @return {@code true} if the editor is clean afterward
     */
    static boolean savePart(IEditorPart part) {
        try {
            if (!part.isDirty()) {
                return true;
            }
            part.doSave(new NullProgressMonitor());
            return !part.isDirty();
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Eclipse save failed", e);
            return false;
        }
    }

    /**
     * Writes {@code editor}'s text to its file through its document provider, without a question,
     * also when the editor counts as unchanged: its file buffer is marked as changed first, or the
     * provider writes nothing. What {@code AbstractTextEditor.performSave} does with "overwrite",
     * after its checks. For a file that is missing ({@link NewFiles#write}) or that another program
     * changed ({@code :w!}). Example: {@code :!rm %}, {@code :w} writes the text again. UI thread.
     */
    static void writeText(ITextEditor editor) throws CoreException {
        IDocumentProvider provider = editor.getDocumentProvider();
        IEditorInput input = editor.getEditorInput();
        IDocument document = provider.getDocument(input);
        markChanged(document);
        provider.aboutToChange(input);
        try {
            provider.saveDocument(new NullProgressMonitor(), input, document, true);
        } finally {
            provider.changed(input);
        }
    }

    /** Marks {@code document}'s file buffer as changed, so that a save writes it; {@code null} has none. */
    static void markChanged(IDocument document) {
        ITextFileBuffer buffer = document == null ? null
                : FileBuffers.getTextFileBufferManager().getTextFileBuffer(document);
        if (buffer != null) {
            buffer.setDirty(true);
        }
    }

    /**
     * {@code :w} and {@code :w!} of an editor whose file exists: {@link #savePart}, except when
     * another program changed the file since Eclipse read it. Eclipse's save of an editor without
     * changes of its own then writes nothing and reports success, and {@code :w} said "written" of a
     * text that is not in the file. Now {@code :w!} writes the editor's text, and {@code :w} lets
     * Eclipse ask, as it asks for a changed editor and as Vim does ("The file has been changed since
     * reading it"). UI thread.
     *
     * @return {@code true} if the editor is clean afterward
     */
    static boolean saveOwn(IEditorPart part, ITextEditor editor, boolean force) {
        boolean asRead = !(editor.getDocumentProvider() instanceof IDocumentProviderExtension3 disk)
                || disk.isSynchronized(editor.getEditorInput());
        if (asRead || !force) {
            if (!asRead) {
                markChanged(documentOf(editor));
            }
            return savePart(part);
        }
        try {
            writeText(editor);
            return !part.isDirty();
        } catch (CoreException e) {
            LOG.log(Level.WARNING, "Could not write " + editor.getTitle(), e);
            return false;
        }
    }

    /**
     * {@code :wa}: saves every modified editor in every workbench window, without asking, as Vim
     * writes every changed buffer. This is Eclipse's own <em>File &gt; Save All</em>.
     *
     * <p>Editors whose file does not exist yet are written first, creating their files
     * ({@link NewFiles#save}): Eclipse's own save would open Save As for each. If one of them cannot
     * be written (its folder is missing), Eclipse's Save All would still offer Save As for it, so the
     * other editors are then saved one by one instead.
     *
     * @param throughLink {@code :wa!}: a new file that is a symbolic link to a missing file is
     *                    written through it, as {@code :w!} writes one ({@link DanglingLinks});
     *                    {@code :wa} leaves that editor unsaved and shows the refusal
     * <p>What counts as saved is read from the editors afterward, never taken from Eclipse's answer:
     * {@code saveAllEditors} answers no only when the user cancelled, and yes when an editor's save
     * failed and only the Error Log says so (the plug-in manifest editor). {@code :wqa} closes
     * everything without asking on a yes, so such an editor's changes were lost.
     *
     * @return {@code true} if nothing is left unsaved (an editor can refuse, e.g. on a write error)
     */
    static boolean saveAll(boolean throughLink) {
        try {
            IWorkbench workbench = PlatformUI.getWorkbench();
            List<IEditorPart> dirty = dirtyEditors(workbench);
            List<IEditorPart> failed = new ArrayList<>();
            for (IEditorPart part : dirty) {
                ITextEditor text = EditorAttachManager.textEditorOf(part);
                NewFiles.Missing missing = text == null ? null : NewFiles.missingFileOf(text);
                if (missing != null && !NewFiles.save(text, part, missing, false, false, throughLink)) {
                    failed.add(part);
                }
            }
            if (failed.isEmpty()) {
                boolean saved = workbench.saveAllEditors(false); // false: no "Save resources?" confirmation
                List<IEditorPart> left = dirtyEditors(workbench);
                if (saved && !left.isEmpty()) { // not saved and no word of it: said here, as Vim's E162
                    IWorkbenchWindow window = workbench.getActiveWorkbenchWindow();
                    IWorkbenchPage page = window == null ? null : window.getActivePage();
                    HostCommands.showError(page == null ? null : EditorAttachManager.textEditorOf(page.getActiveEditor()),
                            "E162: No write since last change for \"" + left.get(0).getTitle()
                                    + "\": Eclipse could not save it (see the Error Log)");
                }
                return saved && left.isEmpty();
            }
            for (IEditorPart part : dirty) {
                if (!failed.contains(part) && part.isDirty()) {
                    savePart(part);
                }
            }
            return false;
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Eclipse save all failed", e);
            return false;
        }
    }

    /** The modified editors of every workbench window; editors never shown are not modified. */
    private static List<IEditorPart> dirtyEditors(IWorkbench workbench) {
        List<IEditorPart> dirty = new ArrayList<>();
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (IEditorReference reference : page.getEditorReferences()) {
                    IEditorPart part = reference.getEditor(false);
                    if (part != null && part.isDirty()) {
                        dirty.add(part);
                    }
                }
            }
        }
        return dirty;
    }

    /**
     * {@code :q}.
     *
     * <p>When another editor shows the same document (a split, a clone, one of Eclipse's split
     * halves), Eclipse is not asked about saving: the changes stay in the other editor, as Vim's
     * {@code :q} in one of two windows on a buffer closes that window without a word. Eclipse would
     * ask, since each editor counts as a thing to save of its own. Not for a multi-page editor,
     * which may hold other documents too ({@link #isKeptByAnotherEditor}).
     *
     * <p>Closing one of Eclipse's split halves leaves the focus outside the editor that stays; it
     * goes back to the editor in front, so the next key reaches Neovim.
     *
     * @param force {@code true} closes without prompting to save (discarding changes);
     *              {@code false} lets Eclipse ask
     */
    static void close(ITextEditor editor, boolean force) {
        try {
            IWorkbenchPage page = editor.getEditorSite().getPage();
            if (page != null) {
                IEditorPart part = EditorAttachManager.getInstance().workbenchPartOf(editor);
                page.closeEditor(part, !force && !isKeptByAnotherEditor(page, part, List.of()));
                // Once Eclipse is done: joining its halves again happens after the close returns.
                Display display = Display.getCurrent();
                if (display != null) {
                    display.asyncExec(() -> focusActiveEditor(page));
                }
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Eclipse close failed", e);
        }
    }

    /**
     * Whether closing {@code closing} without Eclipse's question loses nothing: it is a plain text
     * editor (one document) and an editor that stays open shows that document too, so the changes
     * stay there. Editors in {@code closingToo} close as well and keep nothing: two clones closed
     * together by {@code :tabonly} are asked about. A multi-page editor (the plug-in manifest
     * editor, the POM editor) may hold more documents than its text page's, so Eclipse asks for it
     * as always. The one rule for {@code :q}, {@code :tabclose N} and {@code :tabonly}.
     *
     * <p>Two editors on one file share one document (the file buffer behind every text editor's
     * document provider), so the documents are compared as objects. An editor Eclipse has not made
     * yet (a tab never shown since the start) shows none.
     */
    static boolean isKeptByAnotherEditor(IWorkbenchPage page, IEditorPart closing, Collection<IEditorPart> closingToo) {
        ITextEditor text = EditorAttachManager.textEditorOf(closing);
        IDocument document = text == closing ? documentOf(text) : null;
        if (document == null) {
            return false;
        }
        for (IEditorReference reference : page.getEditorReferences()) {
            IEditorPart open = reference.getEditor(false);
            if (open != null && open != closing && !closingToo.contains(open)) {
                ITextEditor other = EditorAttachManager.textEditorOf(open);
                if (other != null && documentOf(other) == document) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The document a text editor shows, or {@code null}. */
    private static IDocument documentOf(ITextEditor text) {
        return text.getDocumentProvider() == null ? null : text.getDocumentProvider().getDocument(text.getEditorInput());
    }

    /**
     * Gives the keyboard focus to the editor in front, when no control has it or the editor is the
     * active part without its text having it. A view Eclipse made active instead keeps it. Called
     * after {@link #close} (a closed split half leaves the focus on nothing), after {@code :only},
     * and once one of Eclipse's split halves has opened ({@link EditorSplits#opened}: on macOS the
     * first half stays active and the new one only opens, which leaves the focus on nothing too).
     */
    static void focusActiveEditor(IWorkbenchPage page) {
        IEditorPart next = page.getActiveEditor();
        if (next == null) {
            return;
        }
        Control focus = Display.getCurrent().getFocusControl();
        boolean nowhere = focus == null;
        boolean notInItsText = page.getActivePart() == next && focus != next.getAdapter(Control.class);
        if (nowhere || notInItsText) {
            page.activate(next);
            next.setFocus();
        }
    }

    /**
     * {@code :qa}: closes every editor of the editor's window.
     *
     * @param force {@code true} closes without prompting (discarding changes); {@code false} lets
     *              Eclipse ask about each modified one, as Vim refuses to quit with changes
     */
    static void closeAll(ITextEditor editor, boolean force) {
        try {
            IWorkbenchPage page = editor.getEditorSite().getPage();
            if (page != null) {
                page.closeAllEditors(!force);
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Eclipse close all failed", e);
        }
    }

    /**
     * {@code :e[!] [file]}.
     * <ul>
     *   <li>With a file name: opens it. The name is the one Neovim's {@code :edit} would open,
     *       relative to the window's folder ({@link EditPath}, {@link #windowFolder}). A file that
     *       does not exist opens as a new, empty editor, created by the first {@code :w}
     *       ({@link NewFiles}).</li>
     *   <li>{@code :e!}: reverts the editor to the saved file, discarding changes.</li>
     *   <li>{@code :e}: reloads the saved file, refused (as in Vim, E37) while there are changes.</li>
     *   <li>The editor's own file by its name ({@code :e! %}, {@code :e notes.txt} in notes.txt) is
     *       the same as no name, as in Vim.</li>
     * </ul>
     * A revert reaches Neovim like any other change Eclipse makes (see
     * {@code BufferSynchronizer.pushLocalChanges}).
     */
    static void edit(ITextEditor editor, String argument, boolean force) {
        if (argument.isEmpty()) {
            reload(editor, force);
            return;
        }
        // Usually already a full path: Neovim expanded the name as its own :edit would (see EditPath).
        // Messages name it as Neovim would, relative to the window's folder ("new.txt" [New]).
        Path home = Path.of(System.getProperty("user.home"));
        Path folder = windowFolder(editor);
        Path file = EditPath.resolve(argument, home, folder);
        if (file == null) {
            HostCommands.showError(editor, "Can't find file \"" + argument + "\"");
            return;
        }
        Path own = EditorAttachManager.fileOf(editor.getEditorInput());
        if (own != null && FilePaths.same(own, file)) {
            reload(editor, force);
            return;
        }
        String shown = EditPath.shown(file, home, folder);
        // First: Java calls a Windows device missing, which would open it as a new file.
        String refused = WritePlace.whyNotOpened(file, shown);
        if (refused != null) {
            HostCommands.showError(editor, refused);
            return;
        }
        // A link to a missing file is missing too: it opens as a new file, as in Vim, and its write needs
        // ! (WritePlace, NewFiles.save). One of Eclipse's own links to an existing file is that file.
        if (!WritePlace.of(file).exists()) {
            NewFiles.open(editor.getEditorSite().getPage(), file, shown);
            return;
        }
        open(editor.getEditorSite().getPage(), file);
    }

    /** {@code :e} and {@code :e!} of the editor's own file: its saved text again, or E37 (see {@link #edit}). */
    private static void reload(ITextEditor editor, boolean force) {
        IEditorPart part = EditorAttachManager.getInstance().workbenchPartOf(editor);
        if (part.isDirty() && !force) {
            HostCommands.showError(editor, "E37: No write since last change (add ! to override)");
            return;
        }
        editor.doRevertToSaved();
    }

    /** The wizard behind <i>File &gt; New &gt; Untitled Text File</i> (org.eclipse.ui.editors). */
    static final String UNTITLED_TEXT_FILE_WIZARD = "org.eclipse.ui.editors.wizards.UntitledTextFileWizard";

    /**
     * The untitled editors {@code :enew} opened: their Neovim window keeps the folder of the window
     * it opens from ({@link NeovimEditorController}'s {@code windowFolder}). UI thread.
     */
    static final EnewEditors ENEW_EDITORS = new EnewEditors();

    /**
     * {@code :enew}: opens a new untitled editor, as <i>File &gt; New &gt; Untitled Text File</i>
     * does, which works in {@code editor}'s folder ({@link EnewEditors}). The wizard has no pages and
     * may finish at once, so it is finished without a dialog, as Eclipse's own shortcut to it does:
     * created from the workbench's wizard registry (public API), initialized, finished, disposed.
     * The new editor is then the active one, and Neovim attaches to it as to any editor; its
     * window's alternate file is {@code editor}'s file, so {@code Ctrl-^} goes back.
     */
    static void newUntitled(ITextEditor editor) {
        IWorkbenchWindow window = editor.getSite().getWorkbenchWindow();
        IWizardDescriptor descriptor = PlatformUI.getWorkbench().getNewWizardRegistry()
                .findWizard(UNTITLED_TEXT_FILE_WIZARD);
        if (descriptor == null) {
            HostCommands.showError(editor, "Cannot open an untitled editor: this Eclipse has no Untitled Text File wizard");
            return;
        }
        IWorkbenchWizard wizard = null;
        try {
            wizard = descriptor.createWizard();
            wizard.init(PlatformUI.getWorkbench(), StructuredSelection.EMPTY);
            ENEW_EDITORS.opening();
            boolean finished;
            try {
                finished = wizard.performFinish();
            } finally {
                ENEW_EDITORS.opened();
            }
            IEditorPart opened = window.getActivePage() == null ? null : window.getActivePage().getActiveEditor();
            if (finished && opened != null && opened != EditorAttachManager.getInstance().workbenchPartOf(editor)) {
                ENEW_EDITORS.add(opened.getEditorInput()); // in case Neovim attaches to it only now
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not open an untitled editor", e);
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            HostCommands.showError(editor, "Could not open an untitled editor: " + reason);
        } finally {
            if (wizard != null) {
                wizard.dispose();
            }
        }
    }

    /**
     * The folder Neovim's window works in for this editor ({@code :lcd}, set when its window opens): the
     * project's root, or the file's own folder for a file outside any project; {@code null} for a
     * document without a file outside any project. A relative {@code :e} or {@code :w} name is
     * relative to it, as in Neovim (see {@link EditPath}).
     */
    static Path windowFolder(ITextEditor editor) {
        Path root = projectRootOf(editor.getEditorInput());
        if (root != null) {
            return root;
        }
        Path current = EditorAttachManager.fileOf(editor.getEditorInput());
        return current == null ? null : current.getParent();
    }

    /**
     * Opens {@code file} in an editor inside Eclipse: through the workspace if it belongs to a
     * project (so that the editor knows its project, builders, markers), else as an outside file.
     *
     * <p><b>Never a program outside Eclipse.</b> Eclipse's default lookup picks the system's
     * program for a file type it has no editor for, and opening it runs that program on the file:
     * on Windows {@code :e build.bat} of a cloned repository's script would run it (0.2.1 security
     * review). So the editor is the file's own internal editor (its "Open With" choice, its content
     * type, its name), or the Text Editor when that is external or in-place, or not for text (an
     * {@code svg}'s Web Browser editor would run its script), as gf and quickfix jumps do
     * ({@code ProjectFileEditors}) and a new file does ({@link NewFiles#internalOr}).
     */
    private static void open(IWorkbenchPage page, Path file) {
        open(page, file, IWorkbenchPage.MATCH_INPUT);
    }

    /**
     * {@link #open(IWorkbenchPage, Path)} with Eclipse's rule for reusing an editor: with
     * {@code MATCH_INPUT} an editor that has the file open already comes to the front, as for
     * {@code :e}; with {@code MATCH_NONE} the file gets a new editor even then, as a Vim window of
     * its own does ({@code :split other.txt}; see {@link EditorSplits}).
     *
     * @return the editor that shows the file, or {@code null} if it could not be opened (logged)
     */
    static IEditorPart open(IWorkbenchPage page, Path file, int matchFlags) {
        try {
            IFile candidate = NewFiles.workspaceFileAt(file);
            // One made outside Eclipse (git pull, :!touch) is not in the workspace yet. Opened by its
            // location it would have no project, and once Eclipse has refreshed, a second editor on
            // the workspace file would have a text of its own.
            WorkspaceRefresh.onUi(candidate);
            if (candidate != null && candidate.isAccessible()) {
                // By the file's content type as its project has it, not by its name alone (NewFiles.internalOr).
                String editorId = NewFiles.internalOr(IDE.getEditorDescriptor(candidate, true, false), candidate);
                return page.openEditor(new FileEditorInput(candidate), editorId, true, matchFlags);
            }
            return page.openEditor(new FileStoreEditorInput(EFS.getLocalFileSystem().getStore(file.toUri())),
                    NewFiles.editorIdFor(file.getFileName().toString()), true, matchFlags);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not open " + file, e);
            HostCommands.showError(EditorAttachManager.textEditorOf(page.getActiveEditor()),
                    "Could not open \"" + file.getFileName() + "\": " + e.getMessage());
            return null;
        }
    }

    /**
     * The root folder of the workspace project the input's file is in, or {@code null}. A new
     * file's editor is opened by location (see {@link NewFiles}), so its project is found from the
     * location when the input is not a workspace file.
     */
    private static Path projectRootOf(IEditorInput input) {
        IFile file = input == null ? null : input.getAdapter(IFile.class);
        if (file == null) {
            Path location = EditorAttachManager.fileOf(input);
            file = location == null ? null : NewFiles.workspaceFileAt(location);
        }
        IPath location = file == null || file.getProject() == null ? null : file.getProject().getLocation();
        return location == null ? null : Path.of(location.toOSString());
    }
}
