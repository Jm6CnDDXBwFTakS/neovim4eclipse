// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.source.IAnnotationModel;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPropertyListener;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IPathEditorInput;
import org.eclipse.ui.IReusableEditor;
import org.eclipse.ui.IStorageEditorInput;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.part.MultiPageEditorPart;
import org.eclipse.ui.part.MultiPageEditorSite;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentWrite;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.EditorBuffers;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.EditorWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.BufferSynchronizer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DiagnosticsSync;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.UnattachedDocumentSync;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BufferRefs;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BusyStart;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InputRebind;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LocalFiles;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimHeldException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimNotFoundException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;

/**
 * Manages attach/detach of Neovim to text editors, including automatic attach
 * when a document is opened or activated.
 *
 * <p>Multi-page editors (m2e's POM editor, PDE's manifest/plugin.xml/feature editors) are not
 * {@link ITextEditor}s themselves; their source tab is a nested one. Neovim attaches while that tab
 * is selected and detaches when the user switches to a form page.
 *
 * <p>Each open document has its own Neovim buffer (named after the file), kept while any editor on
 * it is open, so undo history and marks survive switching editors. When Neovim itself switches to
 * another document's buffer (Ctrl-O across files, {@code 'A}, {@code :b}), Eclipse follows by
 * activating that document's editor (only the last one, when a command such as {@code :bufdo}
 * walks through many). Which editors share, find and give up a buffer is decided by
 * {@link EditorBuffers} (unit-tested without Eclipse); this class adds the workbench glue.
 *
 * <p>Neovim can also change documents that are not attached ({@code :bufdo}), and Eclipse can change
 * documents whose editor is in the background (a rename refactoring). An
 * {@link UnattachedDocumentSync} per document with a buffer carries those changes across. When
 * Neovim writes a document's buffer ({@code :bufdo update}), Eclipse saves the document
 * ({@link #saveForNeovim}).
 *
 * <p>The problems Eclipse shows in each such document (errors, warnings, infos) go to its buffer as
 * Neovim diagnostics, for Neovim's own {@code ]d} / {@code [d}: a {@link DiagnosticsSync} per
 * document with a buffer, kept and dropped with its {@link UnattachedDocumentSync}.
 */
public final class EditorAttachManager {

    private static final Logger LOG = Logger.getLogger(EditorAttachManager.class.getName());

    private static final EditorAttachManager INSTANCE = new EditorAttachManager();

    /** How long Neovim waits for Eclipse to save a document whose buffer it writes; see {@link #saveForNeovim}. */
    static final long SAVE_TIMEOUT_MS = 30_000;

    /** Guarded by {@code this}. At most one editor is attached at a time (Neovim has one current window). */
    private NeovimEditorController activeController;
    /** Guarded by {@code this}. The workbench part attached to: the text editor or its multi-page host. */
    private IEditorPart attachedPart;
    /** UI thread only. Multi-page editors already given a page-change listener. */
    private final Set<MultiPageEditorPart> watchedMultiPageEditors =
            Collections.newSetFromMap(new WeakHashMap<>());
    /**
     * UI thread only. {@code true} while the plug-in turns a multi-page editor to its text page for
     * Neovim ({@link #showTextPageForNeovim}): the page-change listener then attaches nothing, since
     * the caller attaches after moving Neovim's window into the editor.
     */
    private boolean showingTextPageForNeovim;
    /** Guarded by {@code this}. The Neovim buffer of every document opened while attached, with its editors. */
    private final EditorBuffers<IDocument, IEditorPart> documents = new EditorBuffers<>();
    /**
     * Guarded by {@code this}. Each editor's Neovim window (docs/design/WINDOWS.md), by the part
     * attached to (the text editor or its multi-page host), from its first attach until it closes.
     * The token outlives a Restart Neovim: the new session opens a new window at the next attach.
     */
    private final Map<IEditorPart, EditorWindow> windows = new HashMap<>();

    /**
     * The editors {@link #closeOnce} is closing for Neovim. Seen from outside only while Eclipse's question about
     * unsaved changes is open, whose own event loop runs Neovim's next notice. UI thread only.
     */
    private final Set<IEditorPart> closing = new HashSet<>();
    /** Guarded by {@code this}. The session whose buffer switches are followed. */
    private NeovimSession followedSession;
    /**
     * Guarded by {@code this}. Keeps each document with a buffer in {@link #followedSession} in step
     * with it while it is not attached; created on the document's first attach.
     */
    private final Map<DocumentBuffer, UnattachedDocumentSync> unattachedSyncs = new HashMap<>();
    /** The documents {@link #tellOfMixedLineEndings} has looked at. Weak: an entry goes with its document. */
    private final Set<IDocument> checkedLineEndings = Collections.newSetFromMap(new WeakHashMap<>());
    /**
     * Guarded by {@code this}. Sends the problems of each document with a buffer in
     * {@link #followedSession} to it; created on the document's first attach, when its editor has an
     * annotation model.
     */
    private final Map<DocumentBuffer, DiagnosticsSync> diagnosticsSyncs = new HashMap<>();
    /** Guarded by {@code this}. The buffer of the attached document, or {@code null}. */
    private DocumentBuffer attachedBuffer;
    /**
     * Guarded by {@code this}. The document the attached controller drives, or {@code null}: an
     * attach to the attached editor is a no-op only while the editor still shows it (after a
     * rename it shows a new one, see {@link #onInputChanged}).
     */
    private IDocument attachedDocument;
    /** The workbench part a text editor belongs to (itself, or its multi-page host) and its document. */
    private record Bound(IEditorPart part, IDocument document) {
    }

    /**
     * Guarded by {@code this}. The document each text editor was last attached on, by text editor:
     * a plain one, or a page of a multi-page editor (whose pages show a document each), so that a
     * new input Eclipse gives the editor itself can be told from the old one ({@link #rebind}).
     */
    private final Map<ITextEditor, Bound> boundDocuments = new HashMap<>();
    /**
     * Guarded by {@code this}. The bound text editors whose new input came from a Save As (File &gt;
     * Save As, the deleted-file prompt, the editor's own action: {@link SaveAsWatch}), until
     * {@link #rebind} takes them: their buffer moves to the new file.
     */
    private final Set<ITextEditor> savedAs = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Eclipse's Save As command, watched from {@link #installWorkbenchListeners}; {@code null} before. UI thread. */
    private volatile SaveAsWatch saveAsWatch;
    /**
     * A text editor got a new input ({@code PROP_INPUT}): see {@link #onInputChanged}. On the text
     * editor itself, not the workbench part: a page of a multi-page editor gets its new input on its
     * own (its {@code elementMoved}), without the part's input changing. UI thread.
     */
    private final IPropertyListener inputListener = (source, propId) -> {
        if (propId == IEditorPart.PROP_INPUT && source instanceof ITextEditor text) {
            // Read now, while the command still runs: onInputChanged runs after it has ended.
            SaveAsWatch watch = saveAsWatch;
            if (watch != null && watch.running()) {
                synchronized (this) {
                    if (boundDocuments.containsKey(text)) {
                        savedAs.add(text);
                    }
                }
            }
            // After the event: the editor may still be setting itself up for the new input (a dirty
            // editor's text is put into the new document right after).
            UnattachedDocumentSync held = holdSync(text);
            SwtUiExecutor.INSTANCE.asyncExec(() -> {
                try {
                    onInputChanged(text);
                } finally {
                    if (held != null) {
                        held.resume();
                    }
                }
            });
        }
    };
    private volatile boolean autoAttach = true;

    /** Makes the controller that drives an editor: {@link NeovimEditorController#attach}. */
    @FunctionalInterface
    interface ControllerMaker {
        NeovimEditorController make(ITextEditor editor, NeovimSession session, DocumentBuffer buffer,
                EditorWindow window, boolean takeNeovimCursor) throws Exception;
    }

    /**
     * Makes each controller ({@link #attach}). Always {@link NeovimEditorController#attach}, but for
     * a test that makes it fail, to see what a failed attach leaves behind
     * ({@code EditorEndToEndTest.aFailedAttachHandsTheDocumentBackToItsSync}). UI thread.
     */
    private ControllerMaker controllerMaker = NeovimEditorController::attach;
    /**
     * An editor's dirty flag changed (it was saved, reverted, or edited): Neovim's {@code 'modified'}
     * for its document follows, so {@code :update} writes what Eclipse would save. UI thread.
     */
    private final IPropertyListener dirtyListener = (source, propId) -> {
        if (propId == IEditorPart.PROP_DIRTY && source instanceof IEditorPart part) {
            onDirtyChanged(part);
        }
    };
    /**
     * At Eclipse's start (EarlyStartup, off the UI thread): with a blank preference and no verified
     * dedicated Neovim, opens <i>Get Neovim</i> once, as the first editor's failed start would
     * ({@code StartFailureNotice}); that first failure then stays quiet, being the same report.
     */
    public static void offerGetNeovimAtStart(String configured) {
        if (NvimExecutable.find(configured).kind() == NvimExecutable.Kind.NO_DEDICATED) {
            StartFailureNotice.report(configured, new NeovimNotFoundException("No verified dedicated Neovim at start"));
        }
    }

    /** Guarded by {@code this}. */
    private boolean listenersRegistered;
    private final IPartListener2 partListener = new IPartListener2() {
        @Override
        public void partOpened(IWorkbenchPartReference partRef) {
            if (partRef instanceof IEditorReference eref) {
                EditorSplits.opened(eref.getEditor(false)); // one of Eclipse's halves: the focus
            }
            maybeAutoAttach(partRef);
        }

        @Override
        public void partActivated(IWorkbenchPartReference partRef) {
            NeovimSession session;
            synchronized (EditorAttachManager.this) {
                session = followedSession;
            }
            if (session != null && partRef instanceof IEditorReference) {
                // A tab click or F3 forgets the Ctrl-O steps Ctrl-I would undo (NavigationHistorySteps).
                NavigationHistorySteps.afterSwitch(partRef.getPage(), NavigationHistorySteps.trailOf(session));
            }
            if (partRef instanceof IEditorReference eref) {
                EditorSplits.activated(eref.getEditor(false)); // the editor before is Ctrl-W p's
                takeFocusFromPage(session, eref.getEditor(false));
            }
            maybeAutoAttach(partRef);
            ToggleButtonRefresh.request(); // the button is about the editor in front, Neovim or not
        }

        @Override
        public void partClosed(IWorkbenchPartReference partRef) {
            if (partRef instanceof IEditorReference eref) {
                IEditorPart closed = eref.getEditor(false);
                if (closed == null) {
                    return;
                }
                if (isAttachedPart(closed)) {
                    // Re-checked later: by then the next editor may already be attached, and stays so.
                    SwtUiExecutor.INSTANCE.asyncExec(() -> {
                        if (isAttachedPart(closed)) {
                            detachQuietly();
                        }
                    });
                }
                releaseFileBuffersOf(closed); // before releaseDocumentsOf, which forgets the part's text editors
                releaseDocumentsOf(closed);
                ToggleButtonRefresh.request(); // the last editor closed: "no editor open"
            }
        }

        @Override public void partBroughtToTop(IWorkbenchPartReference partRef) { }
        @Override public void partDeactivated(IWorkbenchPartReference partRef) { }
        @Override public void partHidden(IWorkbenchPartReference partRef) { }
        @Override public void partVisible(IWorkbenchPartReference partRef) { }
        /**
         * Nothing: a new input reaches {@link #inputListener} on the text editor itself, which also
         * hears it for a multi-page editor's page, whose part's input stays the same.
         */
        @Override public void partInputChanged(IWorkbenchPartReference partRef) { }
    };

    private EditorAttachManager() {
    }

    public static EditorAttachManager getInstance() {
        return INSTANCE;
    }

    /**
     * Redraws the mode in the status bar, the attached editor's and the one of the pages
     * ({@code :messages}, {@code :help}), which have an item of their own (a status bar preference changed).
     */
    public void refreshStatusLine() {
        NeovimEditorController controller = liveController();
        if (controller != null) {
            controller.refreshStatusLine();
        }
        PageStatus.refreshAll();
    }

    /** Re-applies the Ctrl-key choices to the attached editor (a Ctrl-key preference changed). */
    public void refreshKeyContext() {
        NeovimEditorController controller = liveController();
        if (controller != null) {
            controller.refreshKeyContext();
        }
    }

    // ---- what the rest of the plug-in may ask of the attached editor ----
    //
    // The controller itself is never handed out: who had it would have to check each time that it is there, still open
    // and the one for the editor meant, and could keep it past its end. Here the check is made once (liveController),
    // and every call says what it does when Neovim is attached elsewhere or nowhere.

    /** The text editor Neovim is attached to (of a multi-page editor, the page), or {@code null}. Any thread. */
    ITextEditor attachedEditor() {
        NeovimEditorController controller = liveController();
        return controller == null ? null : controller.getEditor();
    }

    /** Whether Neovim is attached to text editor {@code editor}; {@code false} for {@code null}. Any thread. */
    boolean isAttachedTo(ITextEditor editor) {
        return liveController(editor) != null;
    }

    /** Whether Neovim is attached to {@code editor} and has its keys: {@code false} in Eclipse mode. Any thread. */
    boolean isNeovimModeOn(ITextEditor editor) {
        NeovimEditorController controller = liveController(editor);
        return controller != null && controller.isNeovimModeActive();
    }

    /**
     * Switches {@code editor} between Neovim and Eclipse mode. UI thread.
     *
     * @return {@code false}, and nothing is done, if Neovim is not attached to it
     */
    boolean toggleNeovimMode(ITextEditor editor) {
        NeovimEditorController controller = liveController(editor);
        if (controller == null) {
            return false;
        }
        controller.toggleNeovimMode(); // asks ToggleButtonRefresh to redraw the button
        return true;
    }

    /**
     * Sends {@code key} (Neovim notation, {@code <C-v>}) to Neovim as if typed in the attached editor; in Eclipse mode
     * it is dropped. UI thread.
     *
     * @return {@code false} if Neovim is attached to no editor
     */
    boolean sendKey(String key) {
        NeovimEditorController controller = liveController();
        if (controller == null) {
            return false;
        }
        controller.sendKey(key);
        return true;
    }

    /**
     * Shows {@code message} on Neovim's own line in {@code editor}. Any thread; off the UI thread it is queued there.
     *
     * @return {@code false}, and nothing is shown, if Neovim is not attached to {@code editor}
     */
    boolean showMessage(ITextEditor editor, String message, boolean error) {
        NeovimEditorController controller = liveController(editor);
        if (controller == null) {
            return false;
        }
        HostCommands.runOnUi(() -> controller.showMessage(message, error)); // nothing if it has closed by then
        return true;
    }

    /** The controller while it drives an editor, or {@code null}. Call it outside this lock: its methods may take others. */
    private synchronized NeovimEditorController liveController() {
        return activeController == null || activeController.isClosed() ? null : activeController;
    }

    /** {@link #liveController()} if it drives {@code editor}, else {@code null}. */
    private NeovimEditorController liveController(ITextEditor editor) {
        NeovimEditorController controller = liveController();
        return controller != null && controller.getEditor() == editor ? controller : null;
    }

    /** The controller itself, closed or not, for tests that look inside it. */
    synchronized NeovimEditorController activeControllerForTests() {
        return activeController;
    }

    public void setAutoAttach(boolean autoAttach) {
        this.autoAttach = autoAttach;
    }

    public boolean isAutoAttach() {
        return autoAttach;
    }

    /**
     * Register workbench part listeners (idempotent). Call once the workbench is up.
     */
    public void installWorkbenchListeners() {
        IWorkbench workbench = PlatformUI.getWorkbench();
        if (workbench == null) {
            return;
        }
        // Called from both Activator.start and EarlyStartup; claim the registration atomically.
        synchronized (this) {
            if (listenersRegistered) {
                return;
            }
            listenersRegistered = true;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            // The page editors' tabs Eclipse kept from the last session show nothing: closed first.
            NeovimPageEditor.closeLeftovers(workbench);
            for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                addPartListener(window);
            }
            saveAsWatch = SaveAsWatch.install(workbench.getService(ICommandService.class),
                    SaveAsBuffers.install()::beforeCommand);
            NeovimExit.install(workbench, () -> Activator.getDefault() == null ? null : Activator.getDefault().currentSession());
            workbench.addWindowListener(new IWindowListener() {
                @Override
                public void windowOpened(IWorkbenchWindow window) {
                    addPartListener(window);
                }

                @Override
                public void windowClosed(IWorkbenchWindow window) { }

                /**
                 * Back in a window whose editor was active all along (a second window closed, or
                 * the user clicked into this one): Eclipse reports no part activation, since the
                 * part did not change in its window, so Neovim would stay with the other window's
                 * editor. The active part is taken as activated again, by the same path.
                 */
                @Override
                public void windowActivated(IWorkbenchWindow window) {
                    IWorkbenchPage page = window.getActivePage();
                    IWorkbenchPartReference active = page == null ? null : page.getActivePartReference();
                    if (active != null) {
                        maybeAutoAttach(active);
                    }
                }

                @Override
                public void windowDeactivated(IWorkbenchWindow window) { }
            });
            LOG.info("EditorAttachManager: auto-attach listeners installed");

            attachActiveEditor();
        });
    }

    private void addPartListener(IWorkbenchWindow window) {
        for (IWorkbenchPage page : window.getPages()) {
            page.addPartListener(partListener);
        }
    }

    /**
     * Attaches to the currently active text editor, if any (no dialog). Must run on the UI thread.
     */
    public void attachActiveEditor() {
        IWorkbench workbench = PlatformUI.getWorkbench();
        IWorkbenchWindow window = workbench == null ? null : workbench.getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        IEditorPart editor = page == null ? null : page.getActiveEditor();
        watchPageChanges(editor);
        if (textEditorOf(editor) != null) {
            try {
                attach(editor, false);
            } catch (Exception e) {
                LOG.log(levelFor(e), "Auto-attach to active editor failed", e);
            }
        }
    }

    /**
     * The attached text editor activated again without the focus events (a click back from the
     * messages page, or from a view after the page closed): it takes the focus back, still
     * attached, with no new attach ({@link NeovimEditorController#takeFocusBack}). Decided on what
     * this thread itself sees, the router's target ({@link NeovimEditorController#hasFocus}), not on
     * Neovim's state the input thread writes: a click back before Neovim even entered the page
     * still comes back, its {@code focusAttached} queued behind the page's {@code focusPage}.
     * Another editor activated attaches as always, and its attach takes the focus from any page
     * ({@code DocumentBuffers.show}).
     */
    private void takeFocusFromPage(NeovimSession session, IEditorPart activated) {
        NeovimEditorController controller;
        synchronized (this) {
            controller = activated != null && activated == attachedPart ? activeController : null;
        }
        if (session != null && controller != null && !controller.isClosed() && !controller.hasFocus()) {
            controller.takeFocusBack();
        }
    }

    /**
     * Attaches to {@code partRef}'s editor, opened or activated, once the events of the moment are
     * through, and only if it is then the page's active editor: Neovim follows the editor Eclipse
     * makes active. On macOS, Toggle Split Editor opens its new half without activating either
     * half: the first half stays the active editor, and the new half only sends {@code partOpened}.
     * Attached to the new half, Neovim would work there while Eclipse takes the first as current,
     * and {@code Ctrl-W j} would start from the wrong half.
     */
    private void maybeAutoAttach(IWorkbenchPartReference partRef) {
        if (!autoAttach) {
            return;
        }
        if (!(partRef instanceof IEditorReference eref)) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            try {
                IEditorPart editor = eref.getEditor(false);
                watchPageChanges(editor);
                if (textEditorOf(editor) != null && editor == eref.getPage().getActiveEditor()) {
                    attach(editor, false);
                }
            } catch (Exception e) {
                LOG.log(levelFor(e), "Auto-attach failed for " + partRef.getTitle(), e);
            }
        });
    }

    /**
     * How loud an auto-attach's failure is logged: {@code FINE} while Neovim is held
     * ({@link NeovimHeldException}), which every editor switch would otherwise repeat in the Error
     * Log; {@code WARNING} for anything else.
     */
    private static Level levelFor(Exception e) {
        return e instanceof NeovimHeldException ? Level.FINE : Level.WARNING;
    }

    /**
     * The text editor to drive for a workbench editor: the editor itself, or the selected page of a
     * multi-page editor when that page is a text editor. {@code null} otherwise.
     */
    static ITextEditor textEditorOf(IEditorPart editor) {
        if (editor instanceof ITextEditor textEditor) {
            return textEditor;
        }
        if (editor instanceof MultiPageEditorPart multiPage
                && multiPage.getSelectedPage() instanceof ITextEditor textEditor) {
            return textEditor;
        }
        return null;
    }

    /** Follows tab switches in a multi-page editor (idempotent). Must run on the UI thread. */
    private void watchPageChanges(IEditorPart editor) {
        if (editor instanceof MultiPageEditorPart multiPage && watchedMultiPageEditors.add(multiPage)) {
            multiPage.addPageChangedListener(event -> onPageChanged(multiPage));
        }
    }

    private void onPageChanged(MultiPageEditorPart multiPage) {
        if (showingTextPageForNeovim) {
            ToggleButtonRefresh.request();
            return; // the caller attaches, after Neovim's window travelled here
        }
        try {
            if (textEditorOf(multiPage) == null) {
                if (isAttachedPart(multiPage)) {
                    detachForGood(); // switched to a form page: hand keys back to Eclipse
                }
            } else if (autoAttach) {
                attach(multiPage, false);
            }
        } catch (Exception e) {
            LOG.log(levelFor(e), "Attach after page change failed for " + multiPage.getTitle(), e);
        }
        ToggleButtonRefresh.request(); // a text page or a form page: the button's tooltip differs
    }

    /**
     * The workbench part that owns {@code editor}: its multi-page host when attached through one,
     * else the editor itself. Save and close must go through this part, since a nested page is not
     * a workbench part of its own.
     */
    synchronized IEditorPart workbenchPartOf(ITextEditor editor) {
        if (activeController != null && activeController.getEditor() == editor && attachedPart != null) {
            return attachedPart;
        }
        // One Neovim is not attached to: its nested site knows the host.
        return editor.getEditorSite() instanceof MultiPageEditorSite nested ? nested.getMultiPageEditor() : editor;
    }

    /**
     * The text editor {@code command} acts on, decided when it is carried out, from the buffer it ran
     * in ({@link EditorBuffers#ranIn}):
     * <ul>
     *   <li>{@code focused}, when that shows the buffer, else the open editor that does.</li>
     *   <li>When none does (a file whose editor is not open yet, a help page's buffer, a plug-in's), a
     *       command that acts on the one file it ran in ({@link HostCommand#actsOnItsFile}) has no
     *       editor: {@code null}. Example: {@code :help}, {@code :q!} at once; by the focus it closed
     *       the editor behind the help page and threw its changes away.</li>
     *   <li>Any other command is {@code focused}'s ({@code :wa}, {@code :e b.txt}), or, when a command
     *       before it closed that, the editor's in front now: {@code :q!}, {@code :e b.txt} goes on
     *       where Eclipse is, as Vim's goes on in the next window. {@code null} when that is none.</li>
     * </ul>
     * {@code null} too when the editor has no text page for the file. UI thread.
     */
    ITextEditor editorFor(HostCommand command, ITextEditor focused) {
        IEditorPart focusedPart = workbenchPartOf(focused);
        Optional<EditorBuffers.Showing<IDocument, IEditorPart>> ranIn;
        synchronized (this) {
            NeovimSession session = followedSession;
            ranIn = session == null ? Optional.empty()
                    : documents.ranIn(command.buffer(), buffer -> buffer.isOpenIn(session), focusedPart);
        }
        if (ranIn.isEmpty()) {
            if (command.buffer() != HostCommand.NO_BUFFER && command.actsOnItsFile()) {
                return null;
            }
            if (focused.getSite().getPage() != null) { // a closed editor has none
                return focused;
            }
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            IWorkbenchPage page = window == null ? null : window.getActivePage();
            IEditorPart front = page == null ? null : page.getActiveEditor();
            return front == null ? null : textEditorOf(front);
        }
        if (documentOf(focused) == ranIn.get().document()) {
            return focused;
        }
        return TextPages.textPage(ranIn.get().editor(), ranIn.get().document());
    }

    /** Whether the workbench part Neovim is attached through is {@code editor}: for a multi-page editor the host, not its page. */
    private synchronized boolean isAttachedPart(IEditorPart editor) {
        return activeController != null && editor.equals(attachedPart);
    }

    /**
     * The running session, or Neovim started for it: on the UI thread, synchronously, under the
     * busy cursor (see {@link BusyStart} for why it blocks). Off the UI thread, or with Neovim
     * already running, just the session.
     */
    private static NeovimSession startWithBusyCursor() throws Exception {
        Activator activator = Activator.getDefault();
        Display display = Display.getCurrent();
        boolean starting = display != null && activator.currentSession() == null;
        return BusyStart.run(starting, work -> BusyIndicator.showWhile(display, work), activator::getOrCreateSession);
    }

    /**
     * Attaches Neovim to the given editor (detaching any other one first). Preserves the Eclipse
     * caret as the Neovim cursor. Attaching the already-attached editor is a no-op.
     *
     * @param manual {@code true} when triggered by the user from the menu (currently informational)
     */
    public void attach(IEditorPart editor, boolean manual) throws Exception {
        attach(editor, manual, false);
    }

    /** @param takeNeovimCursor Neovim jumped into this editor's document: keep Neovim's cursor */
    private synchronized NeovimEditorController attach(IEditorPart editor, boolean manual,
            boolean takeNeovimCursor) throws Exception {
        ITextEditor textEditor = textEditorOf(editor);
        if (textEditor == null) {
            throw new IllegalArgumentException("Not a text editor (for a multi-page editor, select its "
                    + "source tab): " + editor.getTitle());
        }

        // Already attached to this editor, on the document it shows. Not when Eclipse has given the
        // editor a new input since (a rename): the controller still drives the old document. Nor when
        // its Neovim has ended (a crash): then a new one is started below, as for any other editor.
        // Without that check Neovim > Attach Neovim did nothing for the editor in front.
        if (activeController != null && activeController.getEditor().equals(textEditor)
                && !activeController.isClosed() && documentOf(textEditor) == attachedDocument
                && followedSession != null && followedSession.isAlive()) {
            return activeController;
        }

        detachQuietly();

        NeovimSession session;
        try {
            session = startWithBusyCursor();
            StartFailureNotice.clear();
            WelcomeNotice.afterStart(); // the welcome, once per installation (and per minor version)
            StartupErrorNotice.afterStart(session); // errors in init.lua, once per Neovim
        } catch (NeovimHeldException e) {
            throw e; // no notice: NeovimLeftNotice said why, and this repeats at every attach
        } catch (Exception e) {
            StartFailureNotice.report(Activator.getDefault().getNvimExecutable(), e);
            throw e;
        }
        if (session != followedSession) { // first attach, or Neovim was restarted
            followedSession = session;
            HostCommands.forgetOutcome();
            session.setBufferEnterHandler(this::onNeovimEnteredBuffer);
            session.setProjectFileHandler(this::onNeovimEnteredProjectFile);
            session.setReloadHandler(this::onNeovimReloadedDocument);
            session.setBufferClosedHandler(this::onNeovimClosedBuffer);
            session.setWriteHandler(this::saveForNeovim);
            session.setFileFormatHandler(this::onFileFormatSet);
            session.setCommandWaitHandler((id, limitMs) -> CommandAnswers.answerWhenDone(session, id, limitMs));
            session.setQuickfixHandler(QuickfixLists.handlerFor(session)); // :Eproblems, :Etasks, :copen
            // Neovim then reads no project's file by itself (docs/design/BUFFER_NUMBERS.md, 2.3).
            ProjectFolders.sendTo(session);
            // A new Neovim has none of the old buffers; each document gets a new one below.
            unattachedSyncs.values().forEach(UnattachedDocumentSync::close);
            unattachedSyncs.clear();
            diagnosticsSyncs.values().forEach(DiagnosticsSync::close);
            diagnosticsSyncs.clear();
        }
        IDocument document = documentOf(textEditor);
        if (document == null) {
            throw new IllegalStateException("Editor has no document: " + editor.getTitle());
        }
        // A new input not handled yet (onInputChanged runs later): the old document is given up or
        // its buffer moved first, as there. The controller is closed already (detachQuietly above).
        Rebound rebound = rebind(textEditor, document, session);
        if (rebound != null) {
            closeReleased(session, rebound.released());
        }
        boundDocuments.put(textEditor, new Bound(editor, document));
        textEditor.addPropertyListener(inputListener); // once: a listener list holds it once
        DocumentBuffer buffer = documents.add(document, editor, () -> bufferName(textEditor.getEditorInput()));
        // Neovim's 'modified' follows the editor's dirty flag, from the first load on.
        editor.addPropertyListener(dirtyListener); // once per editor: a listener list holds it once
        session.setModifiedAsync(buffer, editor.isDirty());
        session.setShownOnly(buffer, EclipseFileCommands.isShownOnly(textEditor));
        UnattachedDocumentSync sync = startUnattachedSync(document, buffer, session);
        sync.attach(); // before the controller's synchronizer takes over
        attachedBuffer = buffer;
        attachedDocument = document;
        EditorWindow window = windows.computeIfAbsent(editor, part -> new EditorWindow());
        try {
            activeController = controllerMaker.make(textEditor, session, buffer, window, takeNeovimCursor);
        } catch (Exception | Error e) {
            // No controller: the document's own sync carries the changes across again. Without
            // this it would stay "attached" to nothing, and :bufdo edits of the document (or
            // Eclipse's background edits of it) would reach neither side until the next attach.
            detachQuietly();
            throw e;
        }
        attachedPart = editor;
        // After the controller: its attach queued the buffer's creation and first load, and the
        // problems sent now are queued behind them, so they land on the document's text.
        startDiagnostics(textEditor, document, buffer, session);
        tellOfMixedLineEndings(textEditor, document, session);
        openInBackground(session);
        ToggleButtonRefresh.request(); // the toolbar button shows this editor's mode
        LOG.fine("Attached Neovim to: " + textEditor.getTitle());
        return activeController;
    }

    /**
     * A show that a plug-in's handler held up is over ({@link DocumentPush.Again}), and Neovim is in the
     * window it was in before that show: {@code nvim_open_tabpage} goes back there as it returns. So
     * Neovim is brought to what the user is in now, whatever that is:
     * <ul>
     *   <li>still {@code held}'s editor: it is attached anew, as if the user had left it and come back.
     *       Not only its text is missing: the wrap, the folds, the searches and the problems were
     *       queued behind the show, and skipped a buffer without its text. Neovim mode stays off if
     *       the user turned it off meanwhile, to type;</li>
     *   <li>a page (help, messages) opened from it: Neovim goes back into the page, and the editor is
     *       detached, so that it is attached anew when the user comes back to it;</li>
     *   <li>another editor: that one is attached already, and Neovim goes back into its window.</li>
     * </ul>
     * Any thread.
     */
    void showAgain(NeovimEditorController held, NeovimSession session, boolean takeNeovimCursor) {
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            synchronized (this) {
                IEditorPart part = activeController == held && !held.isClosed() ? attachedPart : null;
                boolean inPage = session.pageHasFocus();
                boolean modeOff = part != null && !held.isNeovimModeActive(); // read before the detach
                if (part != null) {
                    stopDiagnostics(attachedBuffer); // they send only what changed since
                    detachQuietly();
                }
                if (part != null && !inPage) {
                    try {
                        NeovimEditorController again = attach(part, false, takeNeovimCursor);
                        if (modeOff) {
                            again.setNeovimModeActive(false);
                        }
                    } catch (Exception e) {
                        LOG.log(levelFor(e), "Could not attach again to " + part.getTitle(), e);
                    }
                } else {
                    session.returnToAttachedBufferAsync();
                }
            }
        });
    }

    /**
     * Gives a new Neovim every other document the last one had a buffer for
     * ({@link UnattachedDocumentSync#open}). So after any attach, each document that has a buffer here has
     * one in the Neovim that runs, and Neovim takes none of their files for one no editor shows. After the
     * attach, so that the editor in front comes first. A document that has its sync already has its buffer
     * too: nothing is done for it, as for all of them at every attach but a new Neovim's first. Its
     * problems come when its editor is shown. Guarded by {@code this}. UI thread.
     */
    private void openInBackground(NeovimSession session) {
        for (EditorBuffers.Showing<IDocument, IEditorPart> open : documents.all()) {
            DocumentBuffer buffer = documents.bufferOf(open.document()).orElseThrow();
            if (!unattachedSyncs.containsKey(buffer)) {
                session.setModifiedAsync(buffer, open.editor().isDirty());
                ITextEditor text = textEditorOf(open.editor());
                session.setShownOnly(buffer, text != null && EclipseFileCommands.isShownOnly(text));
                startUnattachedSync(open.document(), buffer, session).open();
            }
        }
    }

    /**
     * Says once for each document that its file has more than one kind of line ending, and how to make them
     * one ({@link LineEndings}); the plug-in changes none unasked. Not for a text Eclipse only shows, which
     * cannot be converted. After the attach, so that the message comes last. UI thread.
     */
    private void tellOfMixedLineEndings(ITextEditor editor, IDocument document, NeovimSession session) {
        if (!checkedLineEndings.add(document) || EclipseFileCommands.isShownOnly(editor)) {
            return;
        }
        LineEndings endings = LineEndings.of(document.get());
        if (endings.mixed()) {
            session.echoAsync(endings.mixedMessage(editor.getEditorInput().getName()), false);
        }
    }

    /**
     * {@code :set ff=dos} in {@code buffer}: its document gets those line endings
     * ({@link UnattachedDocumentSync#setFileFormat}), whether its editor is in front or not ({@code :bufdo set
     * ff=unix}). Queued on the UI thread like Neovim's text and its writes, so in their order: {@code :set
     * ff=dos | w} saves the converted text. RPC thread.
     */
    private void onFileFormatSet(DocumentBuffer buffer, LineEndings.Format format) {
        SwtUiExecutor.INSTANCE.asyncExec(() -> convert(buffer, format));
    }

    /**
     * Gives {@code buffer}'s document these line endings ({@link UnattachedDocumentSync#setFileFormat}). The caret
     * of each editor that shows it stays on its line and column ({@link CaretPlace}), and Neovim, whose cursor is
     * there, hears nothing of how it got there. The view keeps its top line, which the viewer would lose for the
     * same reason: it came out one line further up each time. UI thread.
     */
    private void convert(DocumentBuffer buffer, LineEndings.Format format) {
        UnattachedDocumentSync sync;
        IDocument document;
        NeovimEditorController attached;
        List<ITextEditor> editors = new ArrayList<>();
        Map<ITextViewer, Integer> topLines = new HashMap<>();
        synchronized (this) {
            sync = unattachedSyncs.get(buffer);
            document = documents.editorShowing(buffer).map(EditorBuffers.Showing::document).orElse(null);
            attached = document != null && document == attachedDocument ? activeController : null;
            boundDocuments.forEach((text, bound) -> {
                if (bound.document() == document) {
                    editors.add(text);
                }
            });
        }
        if (sync == null) {
            return;
        }
        Runnable change = () -> sync.setFileFormat(format);
        if (document != null) {
            List<EditorCaret> carets = new ArrayList<>();
            for (ITextEditor editor : editors) {
                ITextViewer viewer = NeovimEditorController.viewerOf(editor);
                StyledText widget = viewer == null ? null : viewer.getTextWidget();
                if (widget != null && !widget.isDisposed()) {
                    carets.add(new StyledTextCaret(widget, new WidgetOffsets(widget, viewer)));
                    topLines.put(viewer, viewer.getTopIndex());
                }
            }
            Runnable convert = change;
            change = () -> {
                CaretPlace.keep(carets, document, convert);
                topLines.forEach((viewer, line) -> {
                    if (viewer.getTopIndex() != line) {
                        viewer.setTopIndex(line);
                    }
                });
            };
        }
        if (attached != null) {
            attached.runAsFromNeovim(change);
        } else {
            change.run();
        }
    }

    /**
     * The {@link UnattachedDocumentSync} of {@code buffer}, started for {@code document} if it has
     * none yet. Guarded by {@code this}.
     */
    private UnattachedDocumentSync startUnattachedSync(IDocument document, DocumentBuffer buffer, NeovimSession session) {
        return unattachedSyncs.computeIfAbsent(buffer, b -> {
            UnattachedDocumentSync created = new UnattachedDocumentSync(document, b, session, SwtUiExecutor.INSTANCE);
            created.start();
            // A file the quickfix list named by path only (a closed file's line) now has an editor:
            // its entries get columns (QuickfixLists).
            QuickfixLists.changed(session);
            return created;
        });
    }

    /**
     * Stops {@code buffer}'s {@link UnattachedDocumentSync} and {@link DiagnosticsSync}: they listen
     * to a document that is gone (its last editor closed, or the editor moved to a new document).
     * Guarded by {@code this}.
     */
    private void stopSyncs(DocumentBuffer buffer) {
        UnattachedDocumentSync sync = unattachedSyncs.remove(buffer);
        if (sync != null) {
            sync.close();
        }
        stopDiagnostics(buffer);
    }

    /**
     * Keeps Neovim's changes to the document {@code text} was bound to until {@link #onInputChanged} has
     * found out where they belong ({@link UnattachedDocumentSync#hold}).
     *
     * @return its sync, to resume, or {@code null} if it has none
     */
    private synchronized UnattachedDocumentSync holdSync(ITextEditor text) {
        Bound bound = boundDocuments.get(text);
        DocumentBuffer buffer = bound == null ? null : documents.bufferOf(bound.document()).orElse(null);
        UnattachedDocumentSync sync = buffer == null ? null : unattachedSyncs.get(buffer);
        if (sync != null) {
            sync.hold();
        }
        return sync;
    }

    /**
     * The syncs of {@code buffer}, if it has any, go on with {@code fresh}, the document its text moved to
     * ({@link UnattachedDocumentSync#moveTo}); {@code editor} is in the background. Guarded by {@code this}.
     */
    private void moveSyncs(ITextEditor editor, IDocument fresh, DocumentBuffer buffer, NeovimSession session) {
        UnattachedDocumentSync before = unattachedSyncs.get(buffer);
        stopDiagnostics(buffer); // it listens to the old document's annotation model
        if (before != null) {
            unattachedSyncs.put(buffer, before.moveTo(fresh));
            QuickfixLists.changed(session); // as startUnattachedSync: the file's entries may be found again
            startDiagnostics(editor, fresh, buffer, session);
        }
    }

    /**
     * Starts sending {@code document}'s problems to its buffer, unless that already happens, the user
     * turned it off ({@code vim.g.neovim4eclipse_problems = 0}), or its editor has no annotation model
     * (some editors have none: nothing to send). Guarded by {@code this}.
     */
    private void startDiagnostics(ITextEditor editor, IDocument document, DocumentBuffer buffer, NeovimSession session) {
        if (!session.problemsEnabled() || diagnosticsSyncs.containsKey(buffer)) {
            return;
        }
        IAnnotationModel model = editor.getDocumentProvider() == null ? null
                : editor.getDocumentProvider().getAnnotationModel(editor.getEditorInput());
        if (model == null) {
            return;
        }
        // Through QuickfixLists.watching: a changed list of problems also updates :Eproblems's list.
        DiagnosticsSync sync = new DiagnosticsSync(document, model, buffer, QuickfixLists.watching(session),
                SwtUiExecutor.INSTANCE, ProblemAnnotations::severityOf);
        sync.start();
        diagnosticsSyncs.put(buffer, sync);
    }

    /** Stops sending {@code buffer}'s problems (its document went away). Guarded by {@code this}. */
    private void stopDiagnostics(DocumentBuffer buffer) {
        DiagnosticsSync sync = diagnosticsSyncs.remove(buffer);
        if (sync != null) {
            sync.close();
        }
    }

    /**
     * Neovim switched by itself to the buffer of another document (called on an RPC thread). Shows
     * that document's editor, or sends Neovim back if no editor can show it.
     */
    private void onNeovimEnteredBuffer(int bufnr) {
        SwtUiExecutor.INSTANCE.asyncExec(() -> followNeovimInto(bufnr));
    }

    private void followNeovimInto(int bufnr) {
        NeovimSession session;
        Optional<EditorBuffers.Showing<IDocument, IEditorPart>> showing;
        EditorWindow mover;
        DocumentBuffer leftBehind;
        boolean jumped;
        boolean fromPage;
        synchronized (this) {
            leftBehind = attachedBuffer;
            session = followedSession;
            if (session == null) {
                return;
            }
            // Entered in a page's window (gf on a path in the page): the page's window keeps the
            // page (DocumentBuffers.onEntered put it back), and the editor followed into shows the
            // file in its own window. Nothing travels: a page's window never swaps with an editor's.
            fromPage = session.wasEnteredFromPage();
            mover = fromPage || attachedPart == null ? null : windows.get(attachedPart);
            if (bufnr == session.getAttachedBufnr()) {
                if (fromPage && attachedPart != null) {
                    // gf in the page onto the code's own file: back to the code, whose activation
                    // gives it the focus again (takeFocusFromPage).
                    IEditorPart code = attachedPart;
                    SwtUiExecutor.INSTANCE.asyncExec(() -> {
                        if (code.getSite().getPage().findEditor(code.getEditorInput()) != null) { // still open
                            code.getSite().getPage().activate(code);
                            code.setFocus();
                        }
                    });
                }
                return; // Eclipse switched there itself in the meantime
            }
            jumped = session.wasEnteredByJump();
            if (bufnr != session.getEnteredBufnr()) {
                // Neovim has entered another buffer since, whose own follow-up is queued behind this
                // one. :bufdo, :argdo and :cdo enter every buffer in turn; following each would flick
                // through all their editors (and attach to each), so only the last one is followed,
                // and Eclipse ends where Vim ends.
                return;
            }
            showing = documents.editorShowing(bufnr, buffer -> buffer.isOpenIn(session));
        }
        try {
            if (showing.isPresent()) {
                IEditorPart target = showing.get().editor();
                showTextPageForNeovim(target, TextPages.inputOf(showing.get().document()));
                // Eclipse records the switch in its Back history; noted as the plug-in's, and as one
                // for Back to step over when Neovim's jump history has it (NavigationHistorySteps).
                NavigationHistorySteps.activateForNeovim(target.getSite().getPage(), target, jumped);
                ITextEditor textEditor = textEditorOf(target);
                // A multi-page editor may open on a form page: no text editor to follow into.
                if (textEditor != null && documentOf(textEditor) == showing.get().document()) {
                    travel(session, mover, target, leftBehind);
                    attach(target, false, true);
                    return;
                }
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not follow Neovim into buffer " + bufnr, e);
        }
        session.returnToAttachedBufferAsync();
    }

    /**
     * Neovim switched by itself to a file that has no editor ({@code gf}, {@code 'A},
     * {@code :b} into a closed file, a quickfix entry), which the plug-in read for it
     * ({@code LuaScripts.PROJECT_FILES}): a project's file, or one outside the open projects
     * ({@code gf} on {@code /usr/include/stdio.h}). Called on an RPC thread; see {@link #followNeovimIntoFile}.
     *
     * <p>The workspace file is looked up in a {@link Job} first, not on the UI thread: a file made on
     * disk since Eclipse's last refresh is refreshed then ({@link ProjectFileEditors#workspaceFile}),
     * and a refresh waits for the workspace while another job holds it. A build holds it for as long
     * as it runs, and the UI would freeze that long. Not on this RPC thread either, which reads every
     * notification Neovim sends. Example: {@code git checkout} adds {@code B.java} and starts a build;
     * {@code gf} onto it waits in the job, Eclipse stays usable, and the editor opens when the build
     * is done (unless Neovim has moved on meanwhile).
     */
    private void onNeovimEnteredProjectFile(int bufnr, String file) {
        Job lookup = Job.create("Neovim: find " + file, monitor -> {
            IFile target = ProjectFileEditors.workspaceFile(file);
            // In no open project: opened by its location. A workspace file the lookup refused (not
            // accessible) is not opened by location either: Neovim goes back, as before.
            Path outside = target == null ? ProjectFileEditors.outsidePath(file) : null;
            SwtUiExecutor.INSTANCE.asyncExec(() -> followNeovimIntoFile(bufnr, file, target, outside));
        });
        lookup.setSystem(true); // no progress shown: it takes milliseconds, unless a build runs
        lookup.schedule();
    }

    /**
     * Opens the editor of {@code file}, the project file Neovim moved into, and follows as
     * {@link #followNeovimInto} does for an open document: the window that jumped travels into the
     * new editor, so {@code Ctrl-O} there goes back, and the attach takes Neovim's cursor (where
     * {@code gf}, a mark or the quickfix entry put it). The attach finds the buffer by its name and
     * keeps it (its number, its marks: docs/design/BUFFER_NUMBERS.md, 2.2). A file in no open
     * project opens by its location ({@link ProjectFileEditors#openOutside}), as <i>File › Open
     * File...</i> opens one. A file Eclipse cannot open here (a folder, a name with no file) sends
     * Neovim back. UI thread.
     *
     * @param target the workspace file at {@code file}, or {@code null} when it is no open project's
     * @param outside {@code file} as a path when it is in no open project, else {@code null}
     */
    private void followNeovimIntoFile(int bufnr, String file, IFile target, Path outside) {
        NeovimSession session;
        EditorWindow mover;
        DocumentBuffer leftBehind;
        IWorkbenchPage page;
        boolean jumped;
        synchronized (this) {
            session = followedSession;
            if (session == null || bufnr == session.getAttachedBufnr()) {
                return;
            }
            if (bufnr != session.getEnteredBufnr()) {
                return; // Neovim has moved on since (:cdo walks every entry): only the last is followed
            }
            jumped = session.wasEnteredByJump();
            // From a page's window: no travel, as in followNeovimInto.
            mover = session.wasEnteredFromPage() || attachedPart == null ? null : windows.get(attachedPart);
            leftBehind = attachedBuffer;
            page = attachedPart == null ? null : attachedPart.getSite().getPage();
        }
        try {
            if (page == null) {
                IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                page = window == null ? null : window.getActivePage();
            }
            IEditorPart opened = page == null ? null
                    : target != null ? ProjectFileEditors.open(page, target)
                    : outside != null ? ProjectFileEditors.openOutside(page, outside) : null;
            if (opened != null) {
                showTextPageForNeovim(opened, target != null ? TextPages.inputOf(target) : ProjectFileEditors.inputOf(outside));
                NavigationHistorySteps.activateForNeovim(page, opened, jumped);
                if (textEditorOf(opened) != null) {
                    travel(session, mover, opened, leftBehind);
                    attach(opened, false, true);
                    return;
                }
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not open " + file + " for Neovim", e);
        }
        session.returnToAttachedBufferAsync();
    }

    /**
     * Turns {@code editor}, when it is a multi-page editor, to its text page for {@code input}
     * before Neovim follows into it ({@link TextPages}). Without it, Neovim moving into a file the
     * editor shows on a form page (the manifest editor opens {@code plugin.xml} on the page it
     * showed last) would be sent back, and the next keys go to the form. UI thread.
     */
    private void showTextPageForNeovim(IEditorPart editor, IEditorInput input) {
        showingTextPageForNeovim = true;
        try {
            TextPages.show(editor, input);
        } finally {
            showingTextPageForNeovim = false;
        }
    }

    /**
     * Neovim loaded {@code buffer} empty by itself: a plug-in unloaded it ({@code :bunload}) and it
     * was read later, with no text kept from the unload (an {@code :edit!} keeps it, and needs
     * nothing from here: {@code LuaScripts.DOCUMENT_BUFFER_MODULE}). The plug-in did not read the
     * disk, so the document's text, unsaved changes included, goes into it again. Called on an RPC
     * thread; the document is read on the UI thread.
     */
    private void onNeovimReloadedDocument(DocumentBuffer buffer) {
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            NeovimSession session;
            Optional<EditorBuffers.Showing<IDocument, IEditorPart>> showing;
            synchronized (this) {
                session = followedSession;
                showing = session == null ? Optional.empty() : documents.editorShowing(buffer);
            }
            showing.ifPresent(s -> session.reloadDocumentAsync(buffer, BufferSynchronizer.documentToLines(s.document())));
        });
    }

    /**
     * The window that jumped into {@code target}'s document travels to {@code target}
     * (docs/design/WINDOWS.md, E2, "window travels"): the two editors swap Neovim windows, so the
     * jump history stays one chain, as it was with one window, and {@code Ctrl-O} in {@code target}
     * goes back to the file it came from (which travels back the same way). Queued on the input
     * thread before the attach's push, which then finds {@code target}'s window current already.
     * Nothing when the attached editor had no window ({@code mover} {@code null}) or is
     * {@code target} itself. UI thread.
     *
     * @param leftBehind the document the jump left, which {@code target}'s old window now shows
     */
    private void travel(NeovimSession session, EditorWindow mover, IEditorPart target, DocumentBuffer leftBehind) {
        EditorWindow other;
        synchronized (this) {
            other = windows.computeIfAbsent(target, part -> new EditorWindow());
        }
        if (mover != null && mover != other && leftBehind != null) {
            session.travelWindowAsync(mover, other, leftBehind);
        }
    }

    /**
     * {@code :bd 3 other.txt}: closes the editors of the named buffers, as {@code :bd} alone closes
     * the current one ({@code HostCommand.Kind.BUFFER_DELETE}). Neovim has made each name a buffer
     * number when the command ran ({@link BufferRefs}). A buffer no editor shows gets Vim's error, shown by Neovim (ui2). With two editors on one file
     * ({@code :split}, Window > Editor > Clone) all of them close, as Vim closes every window on the buffer. UI thread.
     *
     * @param from    the editor the command was typed in, for error messages
     * @param buffers the buffers: {@code [3, 4]}
     * @param force   {@code :bd!}: close without asking about changes
     */
    void closeBuffers(ITextEditor from, List<String> buffers, boolean force) {
        NeovimSession session;
        synchronized (this) {
            session = followedSession;
        }
        for (String ref : buffers) {
            if (session == null || !BufferRefs.isNumber(ref)) {
                HostCommands.showError(from, BufferRefs.notFoundMessage(ref));
            } else {
                closeBufferEditor(session, Integer.parseInt(ref), ref, force, from);
            }
        }
    }

    /**
     * Neovim deleted {@code buffer}'s Neovim buffer, or quit its window, by itself ({@code <Cmd>bd},
     * {@code vim.cmd.quit()}, {@code :bufdo bd}, a plug-in's {@code :bwipeout}): closes the editor
     * showing it, asking about changes as {@code :q} does. Nothing happens when no editor shows it
     * any more. Of several editors showing it, the one whose window {@code quit} was ({@code null}:
     * not known, then the first opened). RPC thread; the closing is done on the UI thread.
     *
     * <p>The editor is found by the document buffer itself, which the session took from the number
     * as Neovim's notice was read ({@code DocumentBuffers.onClosed}), not by that number: a show
     * queued before the notice may have made a wiped buffer anew under another number by the time
     * this runs on the UI thread (see {@link EditorBuffers#editorShowing(DocumentBuffer)}).
     *
     * <p>Neovim tells of a wipe twice ({@code BufDelete}, then {@code BufWipeout}). While Eclipse asks
     * about the changes for the first, the second finds the editor still open, and would ask again
     * after <i>Cancel</i>: an editor that is being closed already is left alone ({@link #closing}).
     */
    private void onNeovimClosedBuffer(DocumentBuffer buffer, EditorWindow quit) {
        NeovimSession session;
        synchronized (this) {
            session = followedSession;
        }
        if (session == null) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            Optional<EditorBuffers.Showing<IDocument, IEditorPart>> showing;
            synchronized (this) {
                // A notice from a Neovim since restarted is ignored: the restarted one makes the
                // document's buffer anew, and nothing closed that.
                showing = session != followedSession ? Optional.empty()
                        : documents.editorShowing(buffer, part -> quit != null && windows.get(part) == quit);
            }
            showing.ifPresent(s -> closeOnce(List.of(s.editor()), true));
        });
    }

    /**
     * Closes {@code parts}, but for those a close for Neovim is asking about already. The editors of one page
     * close together, so that Eclipse asks once about the changes of a file they share, and <i>Cancel</i> keeps
     * them all.
     *
     * <p>With editors in more than one Eclipse window the question comes first, about all of them, and then they
     * close without one. Eclipse closes several editors together only within one window, and asked there it says
     * that the file "is still open elsewhere", so that closing loses nothing, or, with <i>Do not prompt to save on
     * close when still open elsewhere</i>, does not ask at all. That is wrong here: the others close too. UI thread.
     *
     * @param parts editors of one file
     * @param save  whether to ask about unsaved changes
     */
    private void closeOnce(List<IEditorPart> parts, boolean save) {
        List<IEditorPart> mine = parts.stream().filter(closing::add).toList();
        try {
            // One page for each Eclipse window; Eclipse closes several editors together only within one.
            Map<IWorkbenchPage, List<IEditorReference>> byPage = new LinkedHashMap<>();
            for (IEditorPart part : mine) {
                IWorkbenchPage page = part.getSite().getPage();
                if (page.getReference(part) instanceof IEditorReference reference) {
                    byPage.computeIfAbsent(page, p -> new ArrayList<>()).add(reference);
                }
            }
            boolean ask = save;
            if (ask && byPage.size() > 1) {
                IWorkbenchWindow window = byPage.keySet().iterator().next().getWorkbenchWindow();
                if (!PlatformUI.getWorkbench().saveAll(window, window,
                        (saveable, containing) -> Stream.of(containing).anyMatch(mine::contains), true)) {
                    return; // Cancel
                }
                ask = false; // answered
            }
            for (Map.Entry<IWorkbenchPage, List<IEditorReference>> window : byPage.entrySet()) {
                window.getKey().closeEditors(window.getValue().toArray(IEditorReference[]::new), ask);
            }
        } finally {
            mine.forEach(closing::remove);
        }
    }

    /** Closes the editors showing buffer {@code bufnr}, or shows {@code ref}'s error. UI thread. */
    private void closeBufferEditor(NeovimSession session, int bufnr, String ref, boolean force, ITextEditor from) {
        List<IEditorPart> editors;
        synchronized (this) {
            editors = bufnr <= 0 || session != followedSession ? List.of()
                    : documents.editorShowing(bufnr, buffer -> buffer.isOpenIn(session))
                            .map(showing -> documents.editorsOf(showing.document())).orElse(List.of());
        }
        if (editors.isEmpty()) {
            HostCommands.showError(from, BufferRefs.notFoundMessage(ref));
            return;
        }
        closeOnce(editors, !force);
    }

    /**
     * Neovim writes a document's buffer ({@code :update}, {@code :bufdo update}, {@code :wall}, a
     * mapping's {@code :w}; see {@code core/LuaScripts.DOCUMENT_BUFFER_MODULE}). Called on the RPC
     * thread while Neovim waits for the answer; saves on the UI thread.
     *
     * <p>The wait is bounded ({@value #SAVE_TIMEOUT_MS} ms), like the clipboard paste's
     * ({@link ClipboardBridge}): were the UI thread ever waiting for Neovim, the two would otherwise
     * wait for each other forever. It is long because a save may ask a question (a read-only file, a
     * file changed on disk). A save that takes longer still finishes; Neovim is told it did not, and
     * leaves the buffer modified.
     *
     * @param request what to write where: the editor's file, or a copy ({@code :w other.txt})
     * @return the written message, or the error that fails the write
     */
    private DocumentWrite.Result saveForNeovim(DocumentBuffer buffer, DocumentWrite.Request request) {
        Display display = SwtUiExecutor.display();
        CompletableFuture<DocumentWrite.Result> result = new CompletableFuture<>();
        if (display == null || !SwtUiExecutor.post(display, () -> {
            try {
                result.complete(saveOnUi(buffer, request));
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
        })) {
            return DocumentWrite.Result.failed("Eclipse is shutting down; " + buffer.name() + " was not saved");
        }
        try {
            return result.get(SAVE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOG.warning("Eclipse did not save " + buffer.name() + " within " + SAVE_TIMEOUT_MS + " ms; Neovim was told so");
            return DocumentWrite.Result.failed("Eclipse did not finish saving " + buffer.name()
                    + " in time; check whether it was saved");
        } catch (ExecutionException e) {
            LOG.log(Level.WARNING, "Saving " + buffer.name() + " for Neovim failed", e.getCause());
            return DocumentWrite.Result.failed("Eclipse could not save " + buffer.name() + " (see the Error Log)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DocumentWrite.Result.failed("Interrupted; " + buffer.name() + " may not have been saved");
        }
    }

    /**
     * Saves {@code buffer}'s document through the first editor open on it, as {@code :w} does: a file
     * that does not exist yet is created ({@code NewFiles}, which shows its own {@code [New]}
     * message), any other is saved by Eclipse, and Vim's written message is the answer. A write to
     * another file goes to {@link OtherFileWrites} instead. UI thread.
     */
    private DocumentWrite.Result saveOnUi(DocumentBuffer buffer, DocumentWrite.Request request) {
        if (!request.createFolders()) {
            return write(buffer, request);
        }
        // Looked up before the write, which may give the buffer another name (NewFiles.write).
        IFile named = workspaceFileNamed(request.kind() == DocumentWrite.Kind.OWN ? buffer.name() : request.target());
        try {
            return write(buffer, request);
        } finally {
            // Also after a refused write: Neovim's ++p has made the folders before it asked.
            WritePlace.removeHiddenFolders(named);
        }
    }

    /** The workspace file of a name Neovim gave, or {@code null}; also for one the file system cannot hold. */
    private static IFile workspaceFileNamed(String name) {
        try {
            return NewFiles.workspaceFileAt(Path.of(name));
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** {@link #saveOnUi} without the folders {@code ++p} leaves behind. */
    private DocumentWrite.Result write(DocumentBuffer buffer, DocumentWrite.Request request) {
        Optional<EditorBuffers.Showing<IDocument, IEditorPart>> showing;
        synchronized (this) {
            NeovimSession session = followedSession;
            showing = session == null ? Optional.empty()
                    : documents.editorShowing(buffer).filter(s -> buffer.isOpenIn(session));
        }
        if (showing.isEmpty()) {
            return DocumentWrite.Result.failed("Eclipse has no editor open on " + buffer.name() + "; nothing was saved");
        }
        IEditorPart part = showing.get().editor();
        ITextEditor text = textEditorOf(part);
        if (request.kind() != DocumentWrite.Kind.OWN) {
            if (text == null) {
                return DocumentWrite.Result.failed(part.getTitle() + " has no text to write");
            }
            Path target;
            try {
                target = Path.of(request.target());
            } catch (InvalidPathException e) {
                // A name the file system cannot hold (:w a<b.txt on Windows): Vim's error for a
                // file it cannot open, not "Eclipse could not save" the editor's own file.
                return DocumentWrite.Result.failed("E212: Can't open file for writing: " + request.target());
            }
            if (OtherFileWrites.isOwnByAnotherName(text, target)) {
                return switch (request.kind()) {
                    case COPY -> saveOwnFile(buffer, part, text, request);
                    // As Neovim's hook answers for the file's own name (core/lua/document_buffer.lua).
                    case LINES, APPEND -> DocumentWrite.Result.failed("Eclipse saves this file only whole; use :w");
                    default -> DocumentWrite.Result.failed("\"" + target.getFileName()
                            + "\" is this editor's own file; use :w");
                };
            }
            // request.force() is the !: it also lets a write through a symbolic link to a missing
            // file, which Neovim's own E13 check takes for a missing file (DanglingLinks).
            return switch (request.kind()) {
                case LINES -> OtherFileWrites.lines(text, target, request.first(), request.last(), request.createFolders(),
                        request.force(), request.format());
                case APPEND -> OtherFileWrites.append(text, target, request.first(), request.last(), request.force(),
                        request.createFolders(), request.format());
                case SAVE_AS -> part == text ? OtherFileWrites.saveAs(text, target, request.createFolders(), request.force(),
                        request.format())
                        : DocumentWrite.Result.failed("Eclipse cannot save a page of " + part.getTitle()
                                + " as another file; use File > Save As");
                // :w a.txt: a copy, or for an untitled editor a save as (OtherFileWrites.copyOrSaveAs)
                default -> OtherFileWrites.copyOrSaveAs(text, part, target, request.createFolders(), request.force(),
                        request.format());
            };
        }
        return saveOwnFile(buffer, part, text, request);
    }

    /** Gives {@code editor}'s document these line endings, as {@code :set ff=dos} in it does. UI thread. */
    void convert(ITextEditor editor, LineEndings.Format format) {
        DocumentBuffer buffer;
        synchronized (this) {
            buffer = documents.bufferOf(documentOf(editor)).orElse(null);
        }
        if (buffer != null) {
            convert(buffer, format);
        }
    }

    /**
     * {@code :w ++ff=dos} of the file the editor shows: its document gets those line endings first,
     * as {@code :set ff=dos} would give it. Vim converts only what it writes and leaves {@code 'fileformat'},
     * so its next plain {@code :w} turns the file back. Eclipse's document has the line ends in its text, and a
     * saved document that is not what is on disk would be reported as changed by another program. UI thread.
     */
    private void convertFor(DocumentBuffer buffer, DocumentWrite.Request request) {
        request.format().ifPresent(format -> convert(buffer, format));
    }

    /**
     * Saves the editor's own file for {@link #saveOnUi}.
     *
     * @param text {@code part}'s text editor, or {@code null}
     */
    private DocumentWrite.Result saveOwnFile(DocumentBuffer buffer, IEditorPart part, ITextEditor text, DocumentWrite.Request request) {
        if (text == null) {
            return EclipseFileCommands.savePart(part) ? DocumentWrite.Result.saved("")
                    : DocumentWrite.Result.failed("Eclipse could not save " + part.getTitle() + " (see the Error Log)");
        }
        if (EclipseFileCommands.isShownOnly(text)) {
            return DocumentWrite.Result.failed("Eclipse only shows " + part.getTitle()
                    + ", it has no file to save it to; :w {file} writes a copy");
        }
        convertFor(buffer, request);
        // Even if unchanged: Neovim asks only for :w, or for :update of a modified buffer, and
        // 'modified' follows Eclipse's dirty flag; so this is a write Vim would make.
        NewFiles.Missing missing = NewFiles.missingFileOf(text);
        if (missing != null) {
            // A new file: its error goes back to Neovim, which reports it (NewFiles.write), so the
            // refusal of a dangling link (:w! may write through it, :w may not; DanglingLinks) or
            // E212 for a missing folder is what Neovim shows last.
            return NewFiles.write(text, part, missing, request.createFolders(), true, request.force());
        }
        if (!EclipseFileCommands.saveOwn(part, text, request.force())) {
            // No "see the Error Log": usually Eclipse has already said why in a dialog (a read-only
            // file whose "make writable?" was answered No), and the log has nothing more.
            return DocumentWrite.Result.failed("Eclipse could not save " + part.getTitle());
        }
        return DocumentWrite.Result.saved(EclipseFileCommands.writtenMessage(text));
    }

    /**
     * Gives {@code editor} a new input for the same file while keeping its Neovim buffer, and with
     * it Neovim's undo history, marks and buffer number. UI thread.
     *
     * <p>Why it is needed: Eclipse reads the new input into a new {@link IDocument}, and buffers are
     * kept per document ({@link EditorBuffers}). Without the move the next attach would find no
     * buffer for the new document and make a fresh one, as if the file had just been opened.
     *
     * <p>The steps: stop listening to the old document (the controller and the document's
     * {@link UnattachedDocumentSync}), set the input, move the buffer to the new document
     * ({@link EditorBuffers#move}), and attach again if the editor was attached, with the caret
     * following Neovim's cursor, which did not move. The text is the same, so the attach's push
     * changes nothing in Neovim (it sends only the lines that differ).
     *
     * <p>Example: a new file's editor is opened by location; after its first {@code :w} it is
     * switched to the workspace file ({@link NewFiles#save}).
     *
     * @return {@code false}, with the input unchanged, if the editor cannot take a new input or
     *         another editor shows the same document (it would be left on a document without a
     *         buffer)
     */
    boolean replaceInputKeepingBuffer(ITextEditor editor, IEditorInput input) throws Exception {
        if (!(editor instanceof IReusableEditor reusable)) {
            return false;
        }
        IDocument old = documentOf(editor);
        boolean wasAttached;
        synchronized (this) {
            if (old != null && isShownInAnotherEditor(editor)) {
                return false;
            }
            wasAttached = isAttachedPart(editor);
            if (wasAttached) {
                // The controller goes, but the document's sync is not handed the document, as
                // detachQuietly would: it would push the old document just before the buffer
                // moves to the new one. The attach below takes over again; should anything on
                // the way fail, the catch hands the document to its sync instead.
                closeControllerQuietly();
                attachedPart = null;
                attachedBuffer = null;
                attachedDocument = null;
            }
        }
        try {
            Runnable releaseOldBuffer = FileBufferRelease.before(editor);
            try {
                reusable.setInput(input); // outside the lock: it notifies listeners
            } finally {
                releaseOldBuffer.run();
            }
            IDocument fresh = documentOf(editor);
            synchronized (this) {
                if (old != null && fresh != null && fresh != old) {
                    DocumentBuffer buffer = documents.move(old, fresh);
                    // So that onInputChanged, which follows, has nothing to do.
                    boundDocuments.computeIfPresent(editor, (text, bound) -> new Bound(bound.part(), fresh));
                    String name = bufferName(editor.getEditorInput());
                    if (buffer != null && followedSession != null && !buffer.name().equals(name)) {
                        // :saveas: Neovim has renamed its buffer already, and this only records the
                        // name, for a buffer made again after Restart Neovim.
                        followedSession.renameBufferAsync(buffer, name);
                    }
                    if (buffer != null && !wasAttached && followedSession != null) {
                        // One in the background (a new file that :wa created) needs its syncs now:
                        // without them a later :bufdo %s/x/y/ | update changed Neovim's buffer but
                        // not the document, and saved Eclipse's old text.
                        moveSyncs(editor, fresh, buffer, followedSession);
                    } else if (buffer != null) {
                        stopSyncs(buffer); // the attach below makes them again
                    }
                }
            }
            if (wasAttached) {
                attach(editor, false, true);
            }
        } catch (Exception | Error e) {
            if (wasAttached) {
                // Both documents: the old one keeps its sync when the input or the buffer's move
                // failed, the new one has one when the re-attach failed after making it.
                handBackToSync(old);
                handBackToSync(documentOf(editor));
            }
            throw e;
        }
        return true;
    }

    /**
     * Gives {@code document}'s changes back to its own {@link UnattachedDocumentSync}, if it has one:
     * no controller carries them any more. Nothing when the document has no buffer or no sync yet.
     */
    private synchronized void handBackToSync(IDocument document) {
        DocumentBuffer buffer = document == null ? null : documents.bufferOf(document).orElse(null);
        UnattachedDocumentSync sync = buffer == null ? null : unattachedSyncs.get(buffer);
        if (sync != null && (activeController == null || attachedBuffer != buffer)) {
            sync.detach(UnattachedDocumentSync.NeovimText.BEHIND); // the controller is gone, and with it what it knew of Neovim's text
        }
    }

    /**
     * What {@link #rebind} did: the editor to attach again (it was attached, and its controller is
     * closed now), or {@code null}; whether the Neovim buffer moved to the new document; and the
     * buffers no editor shows any more, which the caller closes in Neovim ({@link #closeReleased}).
     */
    private record Rebound(IEditorPart reattach, boolean kept, List<DocumentBuffer> released) {
    }

    /**
     * Eclipse gave {@code text} a new input itself, and with it a new {@link IDocument}: a rename or
     * move of its open file (Refactor > Rename, a move in the Project Explorer: the document
     * provider tells the editor, whose {@code AbstractTextEditor.ElementStateListener.elementMoved}
     * calls {@code setInput}, and that connects a new document), File > Save As, or an editor
     * reused for another file. Without this the controller, its {@link BufferSynchronizer} and the
     * document's {@link UnattachedDocumentSync} would go on driving the old document, which no
     * editor shows: an edit in Neovim would reach no editor, and the next save would write
     * Eclipse's text without it. The plug-in's own input changes move the buffer themselves
     * ({@link #replaceInputKeepingBuffer}) and leave nothing to do here.
     *
     * <p>{@code text} is a plain text editor or a page of a multi-page editor (a page moves to the
     * renamed file by itself, while the multi-page editor's own input stays). It is bound to its new
     * document ({@link #rebind}), and its editor is attached again if it was attached. Example:
     * {@code a.txt} attached, {@code x} typed in Neovim, the file renamed to {@code b.txt}: the
     * buffer is {@code b.txt} now, and {@code u} brings the deleted character back. UI thread.
     */
    private void onInputChanged(ITextEditor text) {
        Rebound rebound;
        NeovimSession session;
        synchronized (this) {
            session = followedSession;
            rebound = session == null ? null : rebind(text, documentOf(text), session);
        }
        if (rebound == null) {
            return;
        }
        closeReleased(session, rebound.released());
        if (rebound.reattach() != null) {
            try {
                // A kept buffer has Neovim's cursor where the caret was; a new one gets the caret's.
                attach(rebound.reattach(), false, rebound.kept());
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Could not attach again to " + rebound.reattach().getTitle()
                        + " after its input changed", e);
            }
        }
    }

    /**
     * Binds {@code editor} to {@code fresh}, the document it shows now, when it was attached on
     * another one before; {@code null} when there is nothing to do (never attached, or bound to it
     * already). Guarded by {@code this}.
     *
     * <p>The old document's controller (if attached) and syncs stop. Its Neovim buffer moves to the
     * new document, keeping its number, undo history and marks, and is renamed after the new file
     * ({@link NeovimSession#renameBufferAsync}, which also records the name for a Neovim started
     * later), when all of these hold:
     * <ul>
     *   <li>The editor moved with its file: the old file is gone (a rename or move: Eclipse moved
     *       it, then gave the editor the new one), or the new input came during a Save As: the
     *       command, or inside the editor's {@code doSaveAs} or {@code performSaveAs}, as from the
     *       prompt for a deleted file ({@link SaveAsWatch}). Not an editor reused for another file (Eclipse
     *       reuses search results' editors), even one with the same text (two empty files): that
     *       file would get the old file's undo history, and {@code u} would turn it into the old
     *       file.</li>
     *   <li>Every editor of the old document shows the new one now. Clones (Window › Editor ›
     *       Clone) share a document, and each moves with the file by its own {@code setInput}, all
     *       in one notification, so they have all moved by the time this runs.</li>
     *   <li>The new document has no buffer yet.</li>
     * </ul>
     * Otherwise only this editor gives up the old document (its buffer is closed once no editor
     * shows it), and the new document gets its own buffer at the next attach. The rules themselves
     * are {@link InputRebind}; this finds the facts and carries the answer out.
     */
    private Rebound rebind(ITextEditor editor, IDocument fresh, NeovimSession session) {
        boolean wasSavedAs = savedAs.remove(editor);
        Bound bound = boundDocuments.get(editor);
        if (bound == null || fresh == null || bound.document() == fresh) {
            return null;
        }
        IDocument old = bound.document();
        IEditorPart part = bound.part();
        DocumentBuffer buffer = documents.bufferOf(old).orElse(null);
        List<IEditorPart> sharing = documents.editorsOf(old);
        // The rules are InputRebind (tested in tests/unit). Not from the text: an editor reused for
        // another file with the same text (two empty files) would look like a Save As, and that
        // file would get the old one's undo history.
        boolean kept = InputRebind.keepsBuffer(new InputRebind.Facts(
                buffer != null,
                buffer != null && LocalFiles.isMissingPath(buffer.name()),
                wasSavedAs,
                documents.bufferOf(fresh).isPresent(),
                sharing.stream().allMatch(other -> other == part || showsDocument(other, fresh))));
        IEditorPart reattach = null;
        // No editor is attached when attach() calls this, after its detachQuietly: an attach that came
        // before onInputChanged, as when Windows activates the editor again as the wait of a rename during
        // a build ends. The list of editors cannot be asked about null.
        if (InputRebind.reattaches(activeController != null && attachedDocument == old, kept,
                attachedPart != null && sharing.contains(attachedPart), attachedPart == part)) {
            reattach = attachedPart;
            closeControllerQuietly(); // its sync is closed below, not handed the old document
            attachedPart = null;
            attachedBuffer = null;
            attachedDocument = null;
        }
        List<DocumentBuffer> released;
        if (kept) {
            documents.move(old, fresh);
            boundDocuments.replaceAll((text, b) -> b.document() == old ? new Bound(b.part(), fresh) : b);
            if (reattach == null) {
                moveSyncs(editor, fresh, buffer, session);
            } else {
                stopSyncs(buffer); // an attached editor gets them at its attach
            }
            String name = bufferName(editor.getEditorInput());
            if (!buffer.name().equals(name)) {
                session.renameBufferAsync(buffer, name);
            }
            released = List.of();
        } else {
            boundDocuments.remove(editor);
            DocumentBuffer unused = documents.removeFrom(old, part); // null while a clone still shows it
            released = unused == null ? List.of() : List.of(unused);
            released.forEach(this::stopSyncs);
        }
        return new Rebound(reattach, kept, released);
    }

    /** Whether {@code part} shows {@code document}: in itself, or in its selected text page. */
    private static boolean showsDocument(IEditorPart part, IDocument document) {
        ITextEditor text = textEditorOf(part);
        return text != null && documentOf(text) == document;
    }

    /** Closes in Neovim the buffers no editor shows any more, as {@link #releaseDocumentsOf} does. */
    private static void closeReleased(NeovimSession session, List<DocumentBuffer> released) {
        if (released.isEmpty() || session == null || !session.isAlive()) {
            return;
        }
        released.forEach(session::closeBufferAsync);
        QuickfixLists.changed(session); // their entries go back to the markers, by file name
    }

    /**
     * Tells Neovim whether {@code part}'s document has unsaved changes, and after a save of the
     * attached editor has its document compared with Neovim's buffer
     * ({@link NeovimEditorController#afterSave}). UI thread.
     */
    private void onDirtyChanged(IEditorPart part) {
        ITextEditor text = textEditorOf(part); // a multi-page editor's text page too
        IDocument document = text == null ? null : documentOf(text);
        Optional<DocumentBuffer> buffer;
        NeovimSession session;
        NeovimEditorController controller;
        synchronized (this) {
            session = followedSession;
            buffer = document == null ? Optional.empty() : documents.bufferOf(document);
            controller = activeController;
        }
        if (session != null && buffer.isPresent() && buffer.get().isOpenIn(session)) {
            session.setModifiedAsync(buffer.get(), part.isDirty());
        }
        // No longer dirty: saved (or reverted, where the comparison finds nothing to repair either).
        if (!part.isDirty() && controller != null && text != null && controller.getEditor() == text
                && !controller.isClosed()) {
            controller.afterSave();
        }
    }

    /**
     * Sees to it that {@code part}, which is closing, lets go of its own file buffers and no other editor's
     * ({@link FileBufferRelease}). Eclipse says that a part closes, then disposes it, all in one go, so what
     * is queued here runs after its editors have left their documents. An editor that fails here (another
     * plug-in's document provider) is passed over, so that Neovim still closes the part's window and buffers.
     */
    private void releaseFileBuffersOf(IEditorPart part) {
        for (ITextEditor text : textEditorsOf(part)) {
            try {
                SwtUiExecutor.INSTANCE.asyncExec(FileBufferRelease.before(text));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Could not guard the file buffers at the close of " + part.getTitle(), e);
            }
        }
    }

    /** {@code part}'s text editors: itself, or a multi-page editor's pages (those shown so far). */
    Set<ITextEditor> textEditorsOf(IEditorPart part) {
        Set<ITextEditor> texts = new LinkedHashSet<>();
        synchronized (this) {
            boundDocuments.forEach((text, bound) -> {
                if (bound.part() == part) {
                    texts.add(text); // the part itself, or a multi-page editor's pages
                }
            });
        }
        ITextEditor inFront = textEditorOf(part); // with Neovim mode off it was never bound
        if (inFront != null) {
            texts.add(inFront);
        }
        return texts;
    }

    /**
     * Forgets {@code part}: its Neovim window and tabpage are closed, and the buffer of a document
     * whose last editor closed is unloaded and unlisted in Neovim, as {@code :bd} does
     * ({@link NeovimSession#closeBufferAsync}).
     */
    private void releaseDocumentsOf(IEditorPart part) {
        part.removePropertyListener(dirtyListener);
        List<DocumentBuffer> unused;
        NeovimSession session;
        EditorWindow window;
        synchronized (this) {
            session = followedSession;
            window = windows.remove(part);
            // The part's text editors: itself, or a multi-page editor's pages.
            boundDocuments.entrySet().removeIf(entry -> {
                if (entry.getValue().part() != part) {
                    return false;
                }
                entry.getKey().removePropertyListener(inputListener);
                savedAs.remove(entry.getKey());
                return true;
            });
            unused = documents.remove(part);
            unused.forEach(this::stopSyncs);
        }
        if (session != null && session.isAlive()) {
            if (window != null) {
                session.closeWindowAsync(window); // first: the buffer is wiped from no window then
            }
            unused.forEach(session::closeBufferAsync);
            if (!unused.isEmpty()) {
                QuickfixLists.changed(session); // their entries go back to the markers, by file name
            }
        }
    }

    /**
     * The number of {@code document}'s buffer in the running Neovim, or 0 when it has none there (no
     * attach yet, or a Neovim restarted since: the old number could be another buffer's). Any thread.
     */
    int bufferNumberOf(IDocument document) {
        DocumentBuffer buffer;
        NeovimSession session;
        synchronized (this) {
            session = followedSession;
            buffer = documents.bufferOf(document).orElse(null);
        }
        return session != null && buffer != null && buffer.isOpenIn(session) && buffer.bufnr() > 0 ? buffer.bufnr() : 0;
    }

    static IDocument documentOf(ITextEditor editor) {
        return editor.getDocumentProvider() == null ? null
                : editor.getDocumentProvider().getDocument(editor.getEditorInput());
    }

    /**
     * Name for a document's Neovim buffer: the file's absolute path when there is one (shown by
     * {@code :ls} and {@code %f}), else the editor input's name.
     */
    static String bufferName(IEditorInput input) {
        if (input == null) {
            return "";
        }
        Path file = fileOf(input);
        if (file != null) {
            return file.toString();
        }
        if (input instanceof IURIEditorInput uriInput && uriInput.getURI() != null) {
            return uriInput.getURI().toString(); // a remote or virtual file: no local path
        }
        return input.getName();
    }

    /**
     * Whether an editor input has no file at all: an untitled document (File › New › Untitled Text
     * File). Not a remote or virtual file, which has a URI, and not read-only contents from
     * elsewhere ({@link IStorageEditorInput}: a file's revision in Git's history, an entry in a
     * jar), which have a name and are written elsewhere only as copies. Vim's {@code :w a.txt} gives
     * a buffer without a file the name {@code a.txt} ({@code :help cpo-F}), so the plug-in saves such
     * a document as that file ({@link OtherFileWrites#copyOrSaveAs}).
     */
    static boolean hasNoFile(IEditorInput input) {
        return input != null && fileOf(input) == null && !(input instanceof IStorageEditorInput)
                && !(input instanceof IURIEditorInput uriInput && uriInput.getURI() != null);
    }

    /**
     * Whether another editor shows {@code editor}'s document too (Window › Editor › Clone). UI thread.
     *
     * <p>The editors are counted as workbench parts, as the attach registers them: a multi-page
     * editor's text page is its multi-page part here. Compared with the page itself, the part would
     * count as "another editor", and {@code :q} in the POM editor's source page would close it
     * without asking about its changes ({@code EclipseFileCommands.close}).
     */
    boolean isShownInAnotherEditor(ITextEditor editor) {
        IDocument document = documentOf(editor);
        synchronized (this) {
            Bound bound = boundDocuments.get(editor);
            IEditorPart part = bound == null ? editor : bound.part();
            return document != null && documents.isSharedWithAnotherEditor(document, part);
        }
    }

    /**
     * The local file an editor input shows, or {@code null} (an untitled document, a remote file, a
     * class file inside a jar). Workspace files are resolved to their location on disk.
     */
    static Path fileOf(IEditorInput input) {
        if (input == null) {
            return null;
        }
        try {
            if (input instanceof DanglingLinkInput linked) {
                return linked.link(); // its editor reads the link's target; the file is the link
            }
            IFile file = input.getAdapter(IFile.class);
            if (file != null && file.getLocation() != null) {
                return Path.of(file.getLocation().toOSString());
            }
            if (input instanceof IPathEditorInput pathInput) {
                return Path.of(pathInput.getPath().toOSString());
            }
            if (input instanceof IURIEditorInput uriInput && uriInput.getURI() != null
                    && "file".equals(uriInput.getURI().getScheme())) {
                return Path.of(uriInput.getURI());
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "No path for editor input " + input.getName(), e);
        }
        return null;
    }

    public synchronized void detachQuietly() {
        UnattachedDocumentSync sync = attachedBuffer == null ? null : unattachedSyncs.get(attachedBuffer);
        if (activeController != null && sync != null) {
            activeController.handOverTo(sync); // from the close below on, this one pushes
        }
        closeControllerQuietly();
        if (sync != null) {
            sync.detach(UnattachedDocumentSync.NeovimText.NOT_FOLLOWED); // if there was no controller: its attach failed
        }
        attachedPart = null;
        attachedDocument = null;
        attachedBuffer = null;
    }

    /** For tests: {@code maker} makes the controllers from now on; {@code null} puts the real one back. UI thread. */
    void setControllerMakerForTests(ControllerMaker maker) {
        controllerMaker = maker == null ? NeovimEditorController::attach : maker;
    }

    /** Closes the attached editor's controller, if any; a failure is only logged. Guarded by {@code this}. */
    private void closeControllerQuietly() {
        if (activeController != null) {
            try {
                activeController.close();
            } catch (Exception e) {
                LOG.log(Level.FINE, "Error closing controller", e);
            }
            activeController = null;
        }
    }

    public synchronized void detach() {
        detachForGood();
        LOG.info("Detached Neovim");
    }

    /**
     * Detaches, and takes the editor's status row and line numbers away with it: Neovim leaves this editor for
     * good, not for another editor (where {@link #detachQuietly} keeps the row, as Neovim keeps a
     * background window's status line). Example: Detach Neovim, or a form page. Guarded by {@code this}.
     */
    private synchronized void detachForGood() {
        NeovimEditorController leaving = activeController;
        detachQuietly();
        if (leaving != null) {
            leaving.releaseWindowViews();
        }
    }
}
