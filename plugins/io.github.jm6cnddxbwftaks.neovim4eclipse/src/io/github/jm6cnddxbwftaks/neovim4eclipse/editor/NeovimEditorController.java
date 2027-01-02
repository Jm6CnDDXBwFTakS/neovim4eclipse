// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.ITextViewerExtension;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.SourceViewer;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Caret;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.editors.text.EditorsUI;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditorPreferenceConstants;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.ui.texteditor.ITextEditorActionConstants;
import org.eclipse.ui.texteditor.ITextEditorActionDefinitionIds;
import org.eclipse.ui.texteditor.ITextEditorExtension6;
import org.eclipse.ui.texteditor.IUpdate;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.EditorWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.FocusTarget;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.FoldState;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.IdeAction;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.KeyRouter;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SearchPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.TypedText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.VisualSelection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ViewportPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.BufferSynchronizer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.UnattachedDocumentSync;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandWindowView;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Indentation;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimKeys;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimCtrlKeys;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.OverlayColors;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimModes;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WheelScroll;

/**
 * Binds one {@link ITextEditor} to a {@link NeovimSession}.
 * Neovim owns keys; Eclipse shows mode status, caret style, visual selection, and buffer text.
 *
 * <p>This class is the wiring: it creates one helper per concern, connects each to the session's
 * listeners, and switches them together between Neovim mode and Eclipse mode. The helpers:
 * <ul>
 *   <li>{@link KeyInterceptor}: which keys go to Neovim;</li>
 *   <li>{@link BufferSynchronizer}: document text, both directions;</li>
 *   <li>{@link CaretSync}: caret and cursor, both directions;</li>
 *   <li>{@link EditorKeyContext}: when the Vim Ctrl-key bindings are active;</li>
 *   <li>{@link VisualSelectionView}, {@link CursorStyleController}, {@link ModeStatusContribution},
 *       {@link FloatingWindows}: what is drawn (Neovim's command line and messages among the floats);</li>
 *   <li>{@link InsertTracker}: what was typed in insert mode, for {@code .}.</li>
 *   <li>{@link FoldMirror}: the editor's folds and Neovim's, kept the same (when the editor folds
 *       and the user has not turned it off with {@code vim.g.neovim4eclipse_folds = 0}).</li>
 * </ul>
 *
 * <h2>Columns</h2>
 * Neovim columns are UTF-8 <em>byte</em> offsets; Eclipse columns are UTF-16 chars. Every
 * conversion between the two goes through {@link DocumentPositions}; never pass a Neovim column
 * straight to an Eclipse offset.
 *
 * <h2>Threading</h2>
 * Constructed and closed on the UI thread. Session callbacks arrive on other threads and hop to
 * the UI thread before touching SWT.
 */
public final class NeovimEditorController implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(NeovimEditorController.class.getName());

    private final ITextEditor editor;
    private final NeovimSession session;
    private final StyledText styledText;
    private final KeyInterceptor keyInterceptor;
    /** Ends the insert typed for a rename when Enter accepts it (UI thread). */
    private final LinkedEditWatch linkedEditWatch;
    /** Viewer the key interceptor is prepended to; {@code null} if it sits on the widget instead. */
    private final ITextViewerExtension keyViewer;
    private final BufferSynchronizer synchronizer;
    /** Pushes the document into Neovim on attach and when Neovim mode is switched back on. */
    private final DocumentPush documentPush;
    /** Remembers the text before an Eclipse-driven insert so "." can repeat what was typed. */
    private final InsertTracker insertTracker;
    /** Eclipse's Copy, Paste, Cut and Select All, pointed at Neovim's command line while one is open. */
    private final CommandLineEditHandlers commandLineEdits;
    private final EarlyPaste earlyPaste;
    /** Neovim's command-line window ({@code q:}), drawn over the bottom of the editor while it is open. */
    private final NeovimWindowPanel commandWindowPanel;
    /** Neovim's floating windows, drawn over the text; the one with the focus with Neovim's cursor. */
    private final FloatingWindows floatingWindows;
    /** An input method's composition on Neovim's command line, while one is open. */
    private final LineInputMethod lineInput;
    /**
     * Whether the command-line window is open, set on the RPC thread as the session reports it:
     * its mode, which is Neovim's in that window, then does not reach the editor
     * ({@link #onModeChanged}). Read on any thread.
     */
    private volatile boolean commandWindowShown;

    /**
     * Whether this editor attached with Ex mode's window open, which a line's jump brought along. What the
     * attach sends for Neovim's current window (the word wrap, the lines shown, for the matches) was then
     * skipped, since that window shows another buffer; it is sent again once the window closes. Example:
     * {@code b other.txt} in Ex mode, from an editor with word wrap to one without: until then Neovim wraps
     * other.txt's lines, and {@code gj} would land on a row Eclipse does not have.
     */
    private volatile boolean attachedInExMode;
    /** Whether the {@code 'background'} last sent was dark; {@code null} before the first. UI thread. */
    private Boolean darkSent;
    /** The left mouse button, handed to Neovim in normal and visual mode. */
    private final NeovimMouse mouse;
    private final ModeStatusContribution modeStatus;
    /** Abandons an open {@code :} line when the keyboard goes to another part ({@link LineOnFocusLoss}). */
    private final LineOnFocusLoss lineOnFocusLoss;
    /**
     * Every editor's status row ({@link StatusRows}): a row outlives its controller, so that an
     * editor in the background keeps its window's line, as Neovim keeps every window's.
     */
    private static final StatusRows STATUS_ROWS = new StatusRows(SwtUiExecutor.INSTANCE);
    /** Neovim's status line of this editor's window, under the text: {@link #STATUS_ROWS}'s, not closed with this. */
    private final StatusLineRow statusLineRow;
    /** Every editor's column of Neovim's line numbers ({@link LineNumberColumns}), kept like {@link #STATUS_ROWS}. */
    private static final LineNumberColumns LINE_NUMBER_COLUMNS = new LineNumberColumns(SwtUiExecutor.INSTANCE,
            AbstractDecoratedTextEditorPreferenceConstants.EDITOR_LINE_NUMBER_RULER,
            AbstractDecoratedTextEditorPreferenceConstants.EDITOR_LINE_NUMBER_RULER_COLOR);
    private final CursorStyleController cursorStyle;
    /** Paints Neovim's search matches; {@code null} when search highlighting is off or the viewer cannot. */
    private final SearchHighlighter searchHighlighter;
    private final SearchColors searchColors;
    /**
     * Paints Neovim's own highlights (the yank flash, window matches); {@code null} when they are off
     * or the viewer cannot. Made after {@link #searchHighlighter}, so its colors lie over a search
     * match's (the viewer calls its presentation listeners in the order they were added).
     */
    private final NeovimHighlighter neovimHighlighter;
    /**
     * Set when Neovim's matches or highlights were ignored while Eclipse typed; cleared when they are
     * asked for again (one request serves both: {@link SearchPort#resendSearchAsync}).
     */
    private volatile boolean searchSkipped;
    /** Neovim's visual selection shown in the widget (native selection or blockwise overlay). */
    private final VisualSelectionView selectionView;
    /** When the Vim Ctrl-key bindings are active for this editor. */
    private final EditorKeyContext keyContext;
    /** Ends a pending {@code Ctrl-X} when a key Eclipse binds runs a command instead (KeyRouter). */
    private final OtherCommandWatch otherCommandWatch;
    /** Caret and Neovim cursor, kept in the same place. */
    private final CaretSync caretSync;
    /** Widget offsets to document offsets and back (folded code is not in the widget). */
    private final WidgetOffsets offsets;
    /** The Neovim buffer of this editor's document. */
    private final DocumentBuffer buffer;
    /**
     * The editor's folds mirrored into Neovim; {@code null} when folding is off in Neovim (the
     * opt-out) or the editor cannot fold (no {@link ProjectionViewer}). See {@link #sendFolds()}.
     */
    private final FoldMirror foldMirror;
    /** Neovim's window kept the size of this editor's text area, and {@code 'wrap'} its word wrap. */
    private final ViewportFollower viewport;
    private final ViewportEditor viewportEditor = new ViewportEditor();
    /** The wheel through Neovim: it scrolls Neovim's window, as in a terminal. */
    private final NeovimWheel wheel;
    private volatile boolean closed;
    /**
     * Set when {@link #start} begins. Until then Neovim mode counts as off: should building a part
     * fail in the constructor, the parts built before it (the mouse, the synchronizer) keep their
     * widget and document listeners, as nobody has the half-built controller to close; this flag
     * keeps them from sending anything to Neovim.
     */
    private volatile boolean started;
    /**
     * What {@link #close} takes back, newest first. Every part made and every listener added below goes on it in the
     * next line; one that does not can keep this controller in memory for as long as the editor is open. The one
     * exception is the push at Esc ({@link #start}).
     */
    private final CleanupList cleanup = new CleanupList();
    /** When false, keys go to Eclipse (plain editing); Neovim session stays alive. */
    private volatile boolean neovimModeActive = true;

    /**
     * What this editor shows while it has the focus ({@link FocusTarget}, given to the session's
     * {@link io.github.jm6cnddxbwftaks.neovim4eclipse.core.FocusRouter} at {@link #start}): the
     * mode, the status bar, the {@code :} box, messages, floats, the completion list, and the
     * commands Neovim hands to Eclipse. The document events (cursor, selection, folds, wrap, top
     * line, search, highlights) stay ordinary listeners below: they are this editor's while it is
     * attached, whichever part has the focus.
     */
    private final FocusTarget focusTarget = new FocusTarget() {
        @Override public void onMode(String mode) { onModeChanged(mode); }
        @Override public void onRecording(String register) { onRecordingChanged(register); }
        @Override public void onIdeAction(IdeAction action) { NeovimEditorController.this.onIdeAction(action); }
        @Override public void onHostCommand(HostCommand command) { NeovimEditorController.this.onHostCommand(command); }
        @Override public void onCmdlineType(String type) { NeovimEditorController.this.onCmdlineType(type); }
        @Override public void onCommandWindow(CommandWindowView view) { NeovimEditorController.this.onCommandWindow(view); }
        @Override public void onFloatingWindows(List<FloatWindow> windows) { NeovimEditorController.this.onFloatingWindows(windows); }
        @Override public String toString() { return "focus of " + NeovimEditorController.this; }
    };
    private final Consumer<CursorPos> cursorListener = this::onCursorChanged;
    private final Consumer<VisualSelection> selectionListener = this::onVisualSelection;
    private final Consumer<Integer> followedSelectionListener = this::onFollowedSelection;
    /**
     * A click into the text or a loss of the focus while Neovim completes, or while a
     * {@code Ctrl-X} waits for its second key, ends that ({@link #endCompletion}): the list belongs to the word at the caret, and Neovim would go on
     * taking every key for it.
     */
    private final Listener endCompletionListener = e -> endCompletion();
    private final Consumer<FoldState> foldListener = this::onFolds;
    private final Consumer<HandFolds.Command> foldCommandListener = this::onFoldCommand;
    private final Consumer<Integer> linesPushedListener = this::onLinesPushed;
    private final Consumer<ViewportPort.WrapChange> wrapListener = this::onNeovimWrap;
    private final Consumer<ViewportPort.TopLine> topLineListener = this::onNeovimTopLine;
    private final Consumer<SearchPort.Matches> searchListener = this::onSearchMatches;
    private final Consumer<SearchPort.Highlights> highlightsListener = this::onHighlights;
    /** The mode last logged: Neovim reports the mode again after every key, which is not a change. */
    private volatile String loggedMode;

    /**
     * Builds the editor's parts; {@link #start} then hands the editor to Neovim. The parts only
     * watch the widget and the document here, and send nothing to Neovim before the start.
     */
    private NeovimEditorController(ITextEditor editor, NeovimSession session, StyledText styledText,
            DocumentBuffer buffer, EditorWindow window) {
        this.editor = editor;
        this.session = session;
        this.styledText = styledText;
        this.keyInterceptor = new KeyInterceptor(session);
        // In a plug-in's window every letter is Neovim's (KeyContextRule), also when an insert Eclipse
        // types was carried into it, or a binding conflict left the key to the widget.
        this.keyInterceptor.setCtrlKeyFilter(letter -> hasFocusedFloat() || EditorKeyContext.isCtrlKeyNormal(letter));
        this.keyInterceptor.setInsertCtrlKeyFilter(letter -> hasFocusedFloat() || EditorKeyContext.isCtrlKeyInsert(letter));
        this.synchronizer = new BufferSynchronizer(documentOf(editor), buffer, session, SwtUiExecutor.INSTANCE);
        cleanup.add("the text sync", synchronizer::close);
        this.offsets = new WidgetOffsets(styledText, viewerOf(editor));
        this.buffer = buffer;
        this.foldMirror = session.foldsEnabled() && viewerOf(editor) instanceof ProjectionViewer projection
                ? new FoldMirror(projection, SwtUiExecutor.INSTANCE, (list, folding, folds, keep, skipped) -> session.setFoldsAsync(buffer, list, folding, folds, keep, skipped),
                        session::isTypingMode, // held while Eclipse types: Neovim lacks those lines until Esc
                        (list, indexes, done) -> session.reopenFoldsAsync(buffer, list, indexes, done))
                : null;
        StyledTextCaret caret = new StyledTextCaret(styledText, offsets);
        if (foldMirror != null) {
            cleanup.add("the folds", foldMirror::close);
            caret.setFoldPlaces(foldMirror::captionOffset, foldMirror::afterFoldOffset); // a closed fold's caption, and the line after it for a selection's end
        }
        this.viewport = new ViewportFollower(styledText, new ViewportSession(session, buffer), viewportEditor);
        cleanup.add("the view", viewport::close);
        this.caretSync = new CaretSync(caret, session, SwtUiExecutor.INSTANCE,
                () -> documentOf(editor), this::isNeovimModeActive, synchronizer::isApplyingRemote);
        cleanup.add("the cursor", caretSync::dispose);
        this.synchronizer.setCaretKeeper((edit, eclipseAhead) ->
                caretSync.beforeNeovimChange(edit, eclipseAhead, session::getLastCursor));
        this.documentPush = new DocumentPush(new SessionPushTarget(session, buffer, window, windowFolder(editor)),
                synchronizer, caretSync, this::showAgain);
        // Eclipse types (not Neovim): Neovim's lines are behind until Esc, so its cursor reports are
        // echoes; and while Esc is handled they are of a cursor about to move (KeyInput.leavingInsert).
        this.caretSync.findNeovimLinesWith(synchronizer::documentLineOf);
        this.caretSync.findNeovimColumnsWith(synchronizer::documentColumnOf);
        this.caretSync.leaveCursorToPushDuring(synchronizer::isEclipseEditing);
        this.caretSync.dropNeovimCursorWhile(() -> eclipseTyping() || session.isLeavingInsertMode());
        // Outside insert mode, while Neovim completes, and in any insert Neovim types (recording a
        // macro, after a completion plug-in's mapped Ctrl-N, the moment after a Ctrl key): Neovim
        // types then, so a change Eclipse makes by itself (a paste with the mouse, an accepted
        // proposal) is not typing that Esc hands over, and Neovim's next line events, or the text it
        // sends when the completion or the insert ends, would take it away again. Eclipse itself
        // never types in such an insert (eclipseTyping), so nothing pushed here is handed over twice.
        // Such a change ends the completion: Neovim's completion remembers the line as it was, and its
        // next Ctrl-N or Ctrl-E would put that line back, without the change (endCompletion does
        // nothing when no completion is going on).
        this.synchronizer.setBeforeUnpushedEdit(this::beforeEclipsesChange);
        this.synchronizer.setAfterNeovimsLines(session::neovimsLinesShown);
        this.synchronizer.pushLocalChanges(
                () -> isNeovimModeActive() && (!session.isTypingMode() || session.isWaitingForArgument()
                        || session.isCompleting() || session.isNeovimDrivenInsert()), push -> {
                    caretSync.pushThenPlaceCursor(push);
                    endCompletionAfterPush();
                });
        this.synchronizer.setInsertMode(session::isTypingMode);
        this.synchronizer.setRepairReporting(new RepairNotice(editor, session));
        this.insertTracker = new InsertTracker(documentOf(editor), this::isTrackableInsertChange);
        cleanup.add("the insert's lines", insertTracker::dispose);
        this.modeStatus = new ModeStatusContribution();
        cleanup.add("the status bar item", modeStatus::dispose);
        this.cursorStyle = new CursorStyleController(styledText);
        cleanup.add("the caret's shape", cursorStyle::dispose);
        ITextViewer textViewer = viewerOf(editor);
        if (session.searchEnabled() && textViewer != null && SearchHighlighter.supports(textViewer)) {
            SearchHighlighter[] made = new SearchHighlighter[1];
            this.searchColors = new SearchColors(styledText, new ThemeColorSource(), (match, box) -> {
                if (made[0] == null) {
                    made[0] = new SearchHighlighter(textViewer, match, box);
                } else {
                    made[0].setColors(match, box);
                }
            });
            this.searchHighlighter = made[0];
            cleanup.add("the search matches", searchHighlighter::dispose);
            cleanup.add("the search colors", searchColors::dispose);
        } else {
            this.searchColors = null;
            this.searchHighlighter = null;
        }
        this.neovimHighlighter = session.highlightsEnabled() && textViewer != null && SearchHighlighter.supports(textViewer)
                ? new NeovimHighlighter(textViewer) : null;
        if (neovimHighlighter != null) {
            cleanup.add("Neovim's highlights", neovimHighlighter::dispose);
        }

        this.keyViewer = viewerExtensionOf(editor); // the key interceptor goes there in start()
        // A rename begun in normal mode and accepted with Enter ends the insert typed for it.
        this.linkedEditWatch = new LinkedEditWatch(() -> documentOf(editor), this::leaveInsertAtCaret);
        cleanup.add("the watch on a rename", linkedEditWatch::insertEnded); // one may still be going on
        this.selectionView = new VisualSelectionView(caret, new BlockOverlay(styledText, offsets),
                caretSync::runAsFromNeovim);
        cleanup.add("the visual selection", selectionView::dispose);
        this.keyContext = new EditorKeyContext(styledText, session::getMode, this::isNeovimModeActive,
                this::commandLineHasFocus, session::isNeovimDrivenInsert, session::completesInNeovim,
                () -> session.completesInNeovim() && (session.takesEveryCtrlLetter() || keyInterceptor.isCtrlXPending()),
                this::hasFocusedFloat);
        cleanup.add("the Vim key contexts", keyContext::dispose);
        // A key can change which letters are Neovim's without a mode change (KeyRouter): Ctrl-N starts
        // a completion and Ctrl-X waits for its second key, and then every Ctrl letter is Neovim's;
        // an insert becomes Neovim-driven. Look after each key.
        keyInterceptor.setAfterKey(keyContext::update);
        this.commandLineEdits = new CommandLineEditHandlers(
                editor.getSite().getService(IHandlerService.class), this::pasteIntoCommandLine);
        cleanup.add("the command line's edit commands", commandLineEdits::dispose);
        this.earlyPaste = new EarlyPaste(styledText, new EarlyPaste.Neovim() {
            @Override
            public boolean takesPaste() {
                return !closed && isNeovimModeActive() && session.takesPaste();
            }

            @Override
            public void paste(String text, Consumer<String> notTaken) {
                session.pasteIntoInsertAsync(text, () -> SwtUiExecutor.INSTANCE.asyncExec(() -> notTaken.accept(text)));
            }
        });
        cleanup.add("the early paste", earlyPaste::dispose);
        this.commandWindowPanel = new NeovimWindowPanel(styledText, new PanelCommands(session),
                () -> session.bottomRows().command(), this::onCommandLineStateChanged);
        cleanup.add("the command-line window", commandWindowPanel::dispose);
        this.floatingWindows = new FloatingWindows(styledText, this::floatMouse, this::mouseThroughFloat);
        cleanup.add("the floating windows", floatingWindows::dispose);
        // Neovim's floats count their columns from Neovim's leftcol, which the editor cannot always
        // scroll to (docs/design/VIEWPORT.md, "Where Eclipse cannot follow"); the follower knows it.
        floatingWindows.followNeovimLeftCol(viewport::neovimLeftColAhead);
        this.lineOnFocusLoss = new LineOnFocusLoss(styledText,
                () -> !closed && neovimModeActive && session.commandLineOpen(),
                this::abandonLine,
                () -> !closed && neovimModeActive ? session.pluginFloat() : -1, session::moveOutOfFloatAsync);
        cleanup.add("the watch on the focus", lineOnFocusLoss::dispose);
        this.statusLineRow = STATUS_ROWS.rowFor(styledText, window, window::winid, new SessionStatusLines(session));
        if (textViewer instanceof SourceViewer viewer) { // an editor with a ruler at its left, as every text editor has
            LINE_NUMBER_COLUMNS.follow(viewer, window::winid, new SessionLineNumbers(session), EditorsUI.getPreferenceStore());
        }
        // Under Neovim's floats, highest first: the q: panel, then the status line's row.
        commandWindowPanel.lieUnder(floatingWindows);
        floatingWindows.keepUnder(statusLineRow::control, false);
        this.lineInput = new LineInputMethod(styledText, this::compositionCell, this::commitComposition,
                cursorStyle::composing, () -> !closed && composesInNeovim(session.commandLineOpen()),
                () -> compositionPlace(session, session.commandLineOpen()));
        cleanup.add("the input method", lineInput::dispose);
        // A press NeovimMouse takes for Neovim no other display filter sees: it also ends the
        // keyboard watch a closed page editor started (KeyboardHandBack, whose own filter misses it).
        this.mouse = new NeovimMouse(styledText, offsets::toModel, () -> documentOf(editor),
                this::neovimHandlesMouse, session::mouseAsync, () -> {
                    KeyboardHandBack.userClicked();
                    lineInput.endComposition(); // before the line goes: the composition is Neovim's either way
                    abandonLineAndFloat();
                }, this::leaveFloatForEclipse);
        cleanup.add("the mouse", mouse::dispose);
        this.wheel = new NeovimWheel(styledText, this::neovimHandlesMouse, viewport::rows,
                lines -> session.scrollLinesAsync(buffer, lines, viewportEditor.lastTopLine() + 1),
                () -> neovimHandlesMouse() && !styledText.getWordWrap(), // wrapped, nothing scrolls sideways
                cells -> session.scrollColumnsAsync(buffer, cells));
        cleanup.add("the mouse wheel", wheel::dispose);
        keyInterceptor.setSyncPointSupplier(this::consumeSyncPoint);
        keyInterceptor.setCompletion(this::runCompletion);
        keyInterceptor.setEclipseBinding(this::runEclipseBinding);
        // The workbench's own command service, not the site's: the site hands out its window's, which
        // the window disposes when it closes (OtherCommandWatch.dispose). Tied to the text widget
        // too, so that the watch also ends with the editor if close() never runs.
        this.otherCommandWatch = new OtherCommandWatch(
                editor.getSite().getWorkbenchWindow().getWorkbench().getService(ICommandService.class),
                styledText, keyInterceptor::cancelCtrlX);
        cleanup.add("the watch on commands", otherCommandWatch::dispose);
    }

    /**
     * Hands the editor to Neovim: keys, session listeners, the status bar item, the first push.
     * Separate from the constructor so that {@link #attach} can undo all of it ({@link #close})
     * when a step fails half-way. Before, a step that threw (the status bar, the push, the viewport)
     * left the key interceptor and the session listeners registered on a controller nobody had: it
     * went on sending the editor's keys to Neovim and running host commands, and a {@code :q}
     * typed in another editor closed this one too. UI thread.
     */
    private void start(boolean takeNeovimCursor) {
        started = true; // a failure from here on is undone by close(), which attach calls
        // Prepend on the viewer so Neovim sees keys before the editor's own listeners: otherwise
        // content assist auto-activates on keys Neovim consumes (e.g. the "i" that enters insert
        // mode in m2e's POM editor), since a listener added to the widget runs after them.
        if (keyViewer != null) {
            keyViewer.prependVerifyKeyListener(keyInterceptor);
            cleanup.add("the keys", () -> keyViewer.removeVerifyKeyListener(keyInterceptor));
        } else {
            styledText.addVerifyKeyListener(keyInterceptor);
            cleanup.add("the keys", () -> {
                if (!styledText.isDisposed()) {
                    styledText.removeVerifyKeyListener(keyInterceptor);
                }
            });
        }
        keyInterceptor.install(styledText); // an Esc that Eclipse took first (linked mode) still ends insert mode
        cleanup.add("the watch on Esc", () -> keyInterceptor.uninstall(styledText));
        // At Esc and at a sync point, only the lines typed since Neovim's buffer last equaled the document.
        // Not on the clean-up list: an Esc pressed just before this editor is left is handled after that, and looks
        // here for the push of the buffer it was pressed in (NeovimSession.handingOver). The next editor's takes its
        // place; until then the session keeps this one controller.
        session.setLeaveInsertPush(buffer, () -> {
            try {
                synchronizer.pushChangedLinesToNeovim();
            } catch (Exception e) {
                LOG.log(Level.WARNING, "push on leave insert failed", e);
            }
        });
        // Eclipse scrolled alone while it typed (D6): its view is kept, and Neovim's window,
        // which has the lines and the final cursor now, is scrolled to it; a cursor the view
        // left behind is dragged in, as Neovim's own wheel would have dragged it, but only if the
        // editor no longer showed its caret: else a count's copies below the view keep Neovim's
        // cursor on the last, and Neovim scrolls to it. Read on the UI thread, which never waits
        // for the session's threads (no deadlock).
        session.setLeaveInsertView(() -> {
            int[] view = { 0, ViewportSize.NO_LEFTCOL };
            boolean[] caretShown = { true };
            SwtUiExecutor.INSTANCE.syncExec(() -> {
                if (!closed && !styledText.isDisposed()) {
                    view[0] = viewport.eclipseTopLine();
                    view[1] = viewport.eclipseLeftCol(); // Eclipse kept its caret in view sideways too
                    caretShown[0] = viewport.caretInView();
                }
            });
            try {
                session.leaveInsertTopLine(buffer, view[0], view[1], caretShown[0]);
            } catch (Exception e) {
                LOG.log(Level.FINE, "the editor's view at Esc", e);
            }
        });
        cleanup.add("the view at Esc", () -> session.setLeaveInsertView(null)); // the next editor's attach sets its own

        session.setTypedTextSource(this::takeTypedText);
        cleanup.add("the typed text", () -> session.setTypedTextSource(null));
        session.setComposing(lineInput::composing);
        cleanup.add("the word being composed", () -> session.setComposing(null));
        session.setInsertEnding(() -> insertsEnding.get() > 0);
        cleanup.add("the insert's end", () -> session.setInsertEnding(null));

        session.focus(focusTarget);
        cleanup.add("the focus", () -> session.releaseFocus(focusTarget));
        cleanup.listen(styledText, SWT.Paint, e -> followTheme()); // as OverlayFrame notices a change of the editor's colors
        followTheme();
        session.addCursorListener(cursorListener);
        cleanup.add("the cursor listener", () -> session.removeCursorListener(cursorListener));
        session.addSelectionListener(selectionListener);
        cleanup.add("the selection listener", () -> session.removeSelectionListener(selectionListener));
        session.addFollowedSelectionListener(followedSelectionListener);
        cleanup.add("the followed selection listener",
                () -> session.removeFollowedSelectionListener(followedSelectionListener));
        cleanup.listen(styledText, SWT.MouseDown, endCompletionListener);
        cleanup.listen(styledText, SWT.FocusOut, endCompletionListener);
        // A float reported before this editor listened (it lives in this editor's tab page, and
        // Neovim showed it again when the tab page came back) would stay unseen until it changes.
        onFloatingWindows(session.floatingWindows());
        // The same for Ex mode's window, which stays open over the file one of its lines jumped to (`b other.txt`):
        // Neovim reported it to the editor left. Undrawn, it would leave the keyboard with the text, and the next line
        // would be typed into the file. Only after such a jump, the same condition by which Neovim keeps the window
        // (SHOW_WINDOW): for any other reason this editor's show closes it.
        if (takeNeovimCursor && session.isCommandWindowOpen()) {
            attachedInExMode = true;
            onCommandWindow(session.commandWindow());
            if (!session.isCommandWindowOpen()) {
                onCommandWindow(CommandWindowView.CLOSED); // closed meanwhile, its report maybe handled before the line above
            }
        }
        if (foldMirror != null) {
            session.addFoldStateListener(foldListener);
            cleanup.add("the fold listener", () -> session.removeFoldStateListener(foldListener));
            session.addFoldCommandListener(foldCommandListener);
            cleanup.add("the fold command listener", () -> session.removeFoldCommandListener(foldCommandListener));
            session.addLinesPushedListener(linesPushedListener);
            cleanup.add("the lines pushed listener", () -> session.removeLinesPushedListener(linesPushedListener));
        }
        session.addWrapListener(wrapListener);
        cleanup.add("the wrap listener", () -> session.removeWrapListener(wrapListener));
        session.addTopLineListener(topLineListener);
        cleanup.add("the top line listener", () -> session.removeTopLineListener(topLineListener));
        if (searchHighlighter != null) {
            session.addSearchListener(searchListener); // the attach's window switch has them sent (SEARCH)
            cleanup.add("the search listener", () -> session.removeSearchListener(searchListener));
        }
        if (neovimHighlighter != null) {
            session.addHighlightsListener(highlightsListener); // as the matches (HIGHLIGHTS)
            cleanup.add("the highlights listener", () -> session.removeHighlightsListener(highlightsListener));
        }

        modeStatus.addTo(editor.getEditorSite());
        cleanup.add("the status bar", () -> modeStatus.removeFrom(editor.getEditorSite()));

        // Before the push, as in setNeovimModeActive: a word half composed in the text leaves the document.
        compositionsFollow(session.commandLineOpen());
        int[] lineCol = DocumentPositions.offsetToCursor(documentOf(editor), offsets.caretModelOffset());

        viewport.sendSizeFirst(); // before the push: Neovim places its cursor in the editor's rows
        pushDocumentAndCursorAsync(lineCol[0], lineCol[1], takeNeovimCursor);
        viewport.start(); // after the push: the wrap is for this editor's buffer
        // After the push, which makes the buffer: the lines this editor shows, then its matches and
        // highlights, asked for whether or not Neovim's window changed (a re-attach to the same
        // window fires no WinEnter, and Neovim would send nothing new). Without search highlighting
        // the highlights take Neovim's visible lines alone.
        askForHighlights();

        onModeChanged(session.getMode());
        // Each row's line as last evaluated, until Neovim sends its window's again (a window may
        // have travelled to this editor or from it, or be one opened just now: then every
        // window's line is asked for).
        STATUS_ROWS.showLastLines();
        session.refreshStatusLinesAsync();
        session.announceLineNumbersAsync(); // the same for the column of line numbers
        Consumer<NeovimEditorController> hook = startedHookForTests;
        if (hook != null) {
            hook.accept(this);
        }
        LOG.fine("Attached Neovim to editor: " + editor.getTitle());
    }

    /** Sends Neovim the lines this editor shows, then asks for their search matches and highlights. UI thread. */
    private void askForHighlights() {
        if (searchHighlighter != null) {
            searchHighlighter.setViewListener((top1, bottom1) -> session.setSearchViewAsync(buffer, top1, bottom1));
        }
        if (searchHighlighter != null || neovimHighlighter != null) {
            session.resendSearchAsync(buffer);
        }
    }

    /**
     * For tests: run as the last step of {@link #start}, where it may throw, to see that a failed
     * start leaves nothing registered ({@code EditorEndToEndTest.aFailedStartLeavesNoControllerBehind}).
     * {@code null} in normal use.
     */
    static volatile Consumer<NeovimEditorController> startedHookForTests;

    /**
     * Pushes the Eclipse document and caret into Neovim without blocking the UI thread; the steps and
     * their order are in {@link DocumentPush}. The tab width and indentation are read here, on the UI
     * thread.
     */
    private void pushDocumentAndCursorAsync(int line1, int col0, boolean takeNeovimCursor) {
        // The push brings the text typed in this insert so far: Esc would type it a second time.
        insertTracker.reset();
        int tabWidth = styledText.isDisposed() ? 0 : styledText.getTabs();
        documentPush.start(tabWidth, indentationOf(tabWidth), line1, col0, takeNeovimCursor);
        sendFolds();
    }

    /** The show a plug-in's handler held up can be done now ({@link DocumentPush.Again}). Any thread. */
    private void showAgain(boolean takeNeovimCursor) {
        EditorAttachManager.getInstance().showAgain(this, session, takeNeovimCursor);
    }

    /**
     * Sends the editor's folds to Neovim, queued after the push (one input thread), so that the lines
     * are there: Eclipse's regions when the editor folds, an empty list when it cannot, which turns
     * folding off in Neovim's window so that a {@code 'foldmethod'} of the user's cannot hide lines
     * Eclipse shows. Nothing when the user turned folding off ({@code vim.g.neovim4eclipse_folds = 0}):
     * then Neovim's folding is left as the user has it. UI thread.
     */
    private void sendFolds() {
        if (foldMirror != null) {
            foldMirror.send();
        } else if (session.foldsEnabled()) {
            session.setFoldsAsync(buffer, -1, false, List.of(), FoldRegions.Kept.NONE, () -> { }); // no mirror: nothing reads the number
        }
    }

    /**
     * A push of Eclipse's lines changed a buffer in Neovim: if it is this editor's, its folds go to
     * Neovim again (FoldMirror#afterPush, which says why). Session thread.
     */
    private void onLinesPushed(int bufnr) {
        if (!closed && foldMirror != null && bufnr == buffer.bufnr()) {
            foldMirror.afterPush();
        }
    }

    /**
     * Neovim's closed folds after a key: collapse and expand Eclipse's to match, on the UI thread,
     * before the caret moves (the session reports folds before the cursor, and both go through the
     * same UI queue). Only for this editor's buffer and in Neovim mode. Session thread.
     */
    private void onFolds(FoldState folds) {
        if (closed || !neovimModeActive || folds.bufnr() != buffer.bufnr()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && !styledText.isDisposed()) {
                // As from Neovim: collapsing a fold that holds the caret makes the widget move the
                // caret out of the hidden lines (to the line after the fold), and that move must not
                // reach Neovim as the user's. Example: zc inside a method left Neovim's cursor on the
                // line after it, where zo found no fold. The cursor that follows puts the caret on
                // the fold's caption line.
                caretSync.runAsFromNeovim(() -> foldMirror.applyNeovimState(folds.list(), folds.closed()));
            }
        });
    }

    /**
     * A fold command typed in Neovim ({@code zf}, {@code zd}, {@code zE}, {@code :fold}) in this
     * editor's buffer: the fold mirror carries it out ({@code util/HandFolds}), and its message, if
     * any, shows in Neovim as Neovim's own would. As from Neovim: collapsing a new fold that holds the
     * caret moves the caret out of its lines, and that move must not reach Neovim as the user's (the
     * redraw that closes the fold in Neovim brings Neovim's cursor back to Eclipse). Session thread.
     */
    private void onFoldCommand(HandFolds.Command command) {
        if (closed || !neovimModeActive || command.bufnr() != buffer.bufnr()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && !styledText.isDisposed()) {
                HandFolds.Decision[] decision = new HandFolds.Decision[1];
                caretSync.runAsFromNeovim(() -> decision[0] = foldMirror.handCommand(command));
                if (decision[0] != null && decision[0].message() != null) {
                    session.echoAsync(decision[0].message(), decision[0].error());
                }
            }
        });
    }

    /**
     * The matches of Neovim's search in its window's visible lines changed: paint them, when they
     * are this editor's buffer's and Neovim has the keys (in Eclipse mode they are cleared, and asked
     * for again when Neovim mode is back). Session thread.
     */
    private void onSearchMatches(SearchPort.Matches matches) {
        if (closed || !neovimModeActive || matches.bufnr() != buffer.bufnr()) {
            return;
        }
        if (skipWhileEclipseTypes()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            // Again here: Eclipse may have begun typing since the matches arrived, and the document
            // listener, which keeps shown matches in step, has not seen these.
            if (!closed && neovimModeActive && !styledText.isDisposed() && !skipWhileEclipseTypes()) {
                searchHighlighter.show(matches.matches());
            }
        });
    }

    /**
     * Neovim's own highlights in its window's visible lines changed: paint them, under the same
     * rules as the search matches ({@link #onSearchMatches}). Session thread.
     */
    private void onHighlights(SearchPort.Highlights highlights) {
        if (closed || !neovimModeActive || highlights.bufnr() != buffer.bufnr()) {
            return;
        }
        if (skipWhileEclipseTypes()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && neovimModeActive && !styledText.isDisposed() && !skipWhileEclipseTypes()) {
                neovimHighlighter.show(highlights.highlights(), highlights.labels());
            }
        });
    }

    /**
     * Whether Neovim's matches (and highlights) must be ignored now: Neovim's lines are behind the
     * document until Esc (Eclipse types), so its columns are of older text, and painted they would
     * land on the wrong characters. The highlighter keeps its own matches in step with the typing
     * meanwhile, and the matches are asked for again once the insert has ended: at the mode change
     * (onModeChanged), or now if that came already (the Esc is still being handled). Any thread.
     */
    private boolean skipWhileEclipseTypes() {
        if (!eclipseTyping() && !session.isLeavingInsertMode()) {
            return false;
        }
        searchSkipped = true;
        if (!typingSeen) {
            resendSkippedSearch();
        }
        return true;
    }

    /**
     * Asks for the matches again if some were ignored while Eclipse typed (onSearchMatches): queued
     * after the push at Esc, so Neovim has the typed text. Nothing when none were ignored, so an
     * insert without a search costs nothing more.
     */
    private void resendSkippedSearch() {
        if ((searchHighlighter != null || neovimHighlighter != null) && searchSkipped) {
            searchSkipped = false;
            session.resendSearchAsync(buffer);
        }
    }

    /**
     * Neovim's {@code 'wrap'} changed ({@code :set wrap}) in its window: the editor's word wrap
     * follows, when the window shows this editor's buffer. Session thread.
     */
    private void onNeovimWrap(ViewportPort.WrapChange change) {
        if (closed || change.bufnr() != buffer.bufnr()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && !styledText.isDisposed()) {
                viewport.onNeovimWrap(change.wrap());
            }
        });
    }

    /**
     * Neovim's window scrolled: the editor scrolls to its top line, on the UI thread, before the
     * caret of the same key moves (the session reports the top line first, and both go through the
     * same UI queue). Only for this editor's buffer and in Neovim mode, and not while Eclipse types
     * or Esc is handled: Neovim's lines are behind until the push at Esc, so its view is of another
     * text (decision D6: Eclipse scrolls alone in insert mode, and its view is kept at Esc; the
     * re-typing of the typed text would otherwise scroll the editor back first). Session thread.
     */
    private void onNeovimTopLine(ViewportPort.TopLine top) {
        // Dropped while the attach places Neovim's cursor at the caret, as the cursor reports are:
        // entering the editor's window reports the view the window remembers, before the attach
        // sends the editor's own (docs/design/WINDOWS.md, "The viewport"), and following it would
        // scroll the editor to the old view and back. (An attach that follows a jump of Neovim's
        // takes Neovim's cursor and view instead, and drops nothing.) The span ends with the push's
        // last request, so a report Neovim queued during it and sends after it is followed: harmless,
        // since Neovim had the editor's size before the cursor (DocumentPush), so its view fits.
        if (closed || !neovimModeActive || top.bufnr() != buffer.bufnr() || eclipseTyping()
                || session.isLeavingInsertMode() || caretSync.isPlacingNeovimCursor()) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && !styledText.isDisposed()) {
                caretSync.runAsFromNeovim(() -> viewport.onNeovimTopLine(top.line1(), top.leftcol()));
                floatingWindows.placeAgain(); // the editor may not have moved: no paint places them
            }
        });
    }

    /** Whether Eclipse types in insert mode now (Neovim gets the text at Esc). */
    private boolean eclipseTyping() {
        return session.isEclipseTypingReady() && !session.isNeovimDrivenInsert();
    }

    /**
     * Eclipse is about to change the document. An insert it may not type in yet becomes Neovim's for now, as with a key
     * typed then ({@code KeyRouter}), so that the change is pushed. Example: a line a view adds to the file just after
     * {@code i}: not pushed, it hid the letters Neovim typed next, and Esc took them away. UI thread.
     */
    private void beforeEclipsesChange() {
        if (isNeovimModeActive() && session.takesPaste()) {
            session.driveInsertFromNeovim();
        }
    }

    /**
     * {@link TypedText.Source}: an insert ends in Neovim, which waits for the text Eclipse typed in it. Not at the
     * user's own Esc or {@code Ctrl} key ({@code isLeavingInsertMode}), which hands the text over itself: asked
     * first, so that an Esc does not wait for the UI thread, and again there, where the key is routed.
     */
    private TypedText takeTypedText() {
        if (!isTypedByEclipse()) {
            return null;
        }
        TypedText[] taken = new TypedText[1];
        SwtUiExecutor.INSTANCE.syncExec(() -> {
            if (!isTypedByEclipse() || styledText.isDisposed()) {
                return;
            }
            lineInput.beforeHandOver(); // here already: the lines are read before the sync point
            BufferSynchronizer.TypedLines typed = synchronizer.takeTypedText();
            if (typed != null) {
                // In this order: Neovim's cursor reports are followed again once Eclipse types no more.
                caretSync.holdNeovimCursor();
                session.stopEclipseTyping();
                InsertReplay.Plan plan = consumeSyncPoint().typed();
                taken[0] = new TypedText(typed.lines(), caretSync.caretForNeovim(), plan == null ? "" : plan.keys(),
                        typed.written());
            }
        });
        return taken[0];
    }

    /** Whether Eclipse types an insert in this editor now, which no key of the user's is ending. */
    private boolean isTypedByEclipse() {
        return !closed && neovimModeActive && eclipseTyping() && !session.isLeavingInsertMode()
                && !session.isOtherDocumentAttached(buffer);
    }

    /** {@link ViewportFollower}'s way to the session, for this editor's buffer. */
    private final class ViewportSession implements ViewportFollower.Neovim {
        private final NeovimSession session;
        private final DocumentBuffer buffer;

        ViewportSession(NeovimSession session, DocumentBuffer buffer) {
            this.session = session;
            this.buffer = buffer;
        }

        @Override
        public void sendSize(int columns, int rows) {
            // Not while a page has the focus events (the router's target, which the UI thread
            // itself sets): Neovim's screen is the page's then, and this editor sends its size
            // again when it takes the focus back (takeFocusBack sets the target first). Example:
            // a text font change resizes both; the page keeps the screen. With no target at all
            // (a page closed and Eclipse activated a view, say), nothing holds the screen, and
            // the code's resize goes through, as before pages had windows of their own.
            if (!session.pageHasFocus()) {
                session.setEditorSizeAsync(columns, rows);
            }
        }

        @Override
        public void sendWrap(boolean wrap) {
            session.setWrapAsync(buffer, wrap);
        }

        @Override
        public void sendTopLine(int line1, int leftcol) {
            session.setTopLineAsync(buffer, line1, leftcol);
        }

        @Override
        public void sendScroll(int line1, int leftcol) {
            // In insert mode Eclipse scrolls alone (D6) and Esc sends the view; in Eclipse mode
            // (the toolbar button off) Neovim does not follow the editor at all.
            if (neovimModeActive && !session.isTypingMode()) {
                session.scrollToAsync(buffer, line1, leftcol);
            }
        }

        @Override
        public void sendFit(int leftcol) {
            if (neovimModeActive && !session.isTypingMode()) {
                session.fitLeftColAsync(buffer, leftcol);
            }
        }
    }

    /**
     * {@link ViewportFollower}'s view of this editor: word wrap through the editor, top lines through
     * its text viewer, in document lines (the viewer converts to the widget's lines where code is
     * folded). A top line hidden in a fold that Neovim keeps closed becomes that fold's caption line,
     * which the widget shows (as for the caret, {@link FoldMirror#captionOffset}). UI thread.
     */
    private final class ViewportEditor implements ViewportFollower.Editor {
        @Override
        public void setWordWrap(boolean wrap) {
            if (editor instanceof ITextEditorExtension6 wrapping) { // it does nothing where wrap is not supported
                wrapping.setWordWrap(wrap);
                // Eclipse's key and button run an action that updates the toolbar's toggle buttons
                // afterward; setWordWrap alone does not. Word wrap on also ends block selection, so
                // that button would otherwise stay pressed after a :set wrap.
                updateAction(ITextEditorActionConstants.WORD_WRAP);
                updateAction(ITextEditorActionConstants.BLOCK_SELECTION_MODE);
            }
        }

        private void updateAction(String id) {
            if (editor.getAction(id) instanceof IUpdate action) {
                action.update();
            }
        }

        @Override
        public int topLine() {
            ITextViewer viewer = viewerOf(editor);
            return viewer == null ? styledText.getTopIndex() : Math.max(0, viewer.getTopIndex());
        }

        @Override
        public void setTopLine(int line0) {
            ITextViewer viewer = viewerOf(editor);
            if (viewer == null) {
                styledText.setTopIndex(line0);
                return;
            }
            TopLines.show(styledText, viewer, captionLine(viewer, line0));
        }

        /** The last top line the editor can show ({@link TopLines#last}), for the wheel. */
        int lastTopLine() {
            ITextViewer viewer = viewerOf(editor);
            return viewer == null ? styledText.getLineCount() - 1 : TopLines.last(styledText, viewer);
        }

        private int captionLine(ITextViewer viewer, int line0) {
            IDocument document = viewer.getDocument();
            if (foldMirror == null || document == null) {
                return line0;
            }
            try {
                int caption = foldMirror.captionOffset(document.getLineOffset(line0));
                return caption < 0 ? line0 : document.getLineOfOffset(caption);
            } catch (BadLocationException e) {
                return line0; // past the end: the viewer clamps
            }
        }
    }

    /**
     * The document's indentation style (read from its text), for Neovim's indent options. A file
     * with no indented lines yet uses the "Insert spaces for tabs" text editor preference. UI thread.
     */
    private Indentation indentationOf(int tabWidth) {
        IDocument doc = documentOf(editor);
        boolean spaces = EditorsUI.getPreferenceStore()
                .getBoolean(AbstractDecoratedTextEditorPreferenceConstants.EDITOR_SPACES_FOR_TABS);
        List<String> lines = doc == null ? List.of() : BufferSynchronizer.documentToLines(doc);
        return Indentation.detect(editor.getEditorInput().getName(), lines, Math.max(1, tabWidth), spaces);
    }

    /**
     * The folder this editor's Neovim window works in ({@code :lcd}), set once when the window is
     * opened (docs/design/WINDOWS.md, "Working folder per window"), so that a {@code :lcd} the user
     * types stays with the editor: {@code :e} completion, {@code :!} and {@code :find} start at the
     * project's root, or at the file's folder for a file outside any project. A relative {@code :e}, {@code :w}, {@code :wq} or {@code :x} name is relative
     * to it, as in Neovim ({@code util/EditPath}).
     * For an untitled document opened by {@code :enew}, {@code null}: its window keeps the folder
     * it copies from the window it opens from, the one of the editor {@code :enew} was typed in,
     * {@code :lcd} included ({@code util/EnewEditors}). For one opened from Eclipse's menu, the root of
     * the project selected in the project tree ({@link SelectedProject}: the one right-clicked for
     * <i>New → Untitled Text File</i>); with none, {@code null} too: its window takes the folder of
     * the editor attached before it, or the home folder ({@link NeovimSession#showWindow}).
     */
    private static String windowFolder(ITextEditor editor) {
        Path folder = EclipseFileCommands.windowFolder(editor);
        if (folder == null && !EclipseFileCommands.ENEW_EDITORS.isOpenedByEnew(editor.getEditorInput())) {
            folder = SelectedProject.root(editor.getSite().getWorkbenchWindow());
        }
        return folder == null ? null : folder.toString();
    }

    /**
     * The editor's current document (looked up each time; may be {@code null}). {@code null} too once
     * the editor is closing: its document provider is gone before this controller is closed, and work
     * queued for the UI thread before (CaretSync's caret read) may still run then. Example: a second
     * workbench window closed while Neovim's cursor report for its editor was on its way.
     */
    private static IDocument documentOf(ITextEditor editor) {
        org.eclipse.ui.texteditor.IDocumentProvider provider = editor.getDocumentProvider();
        return provider == null ? null : provider.getDocument(editor.getEditorInput());
    }

    /** The editor's text viewer, if it supports ordered key listeners (all JFace source viewers do). */
    private static ITextViewerExtension viewerExtensionOf(ITextEditor editor) {
        return viewerOf(editor) instanceof ITextViewerExtension extension ? extension : null;
    }

    /** Runs a change to the caret that Neovim's cursor needs no telling of ({@link CaretSync#runAsFromNeovim}). UI thread. */
    void runAsFromNeovim(Runnable change) {
        caretSync.runAsFromNeovim(change);
    }

    /** The editor's text viewer, or {@code null}. */
    static ITextViewer viewerOf(ITextEditor editor) {
        if (editor.getAdapter(ITextViewer.class) instanceof ITextViewer viewer) {
            return viewer;
        }
        // AbstractTextEditor answers its source viewer as the text operation target.
        return editor.getAdapter(ITextOperationTarget.class) instanceof ITextViewer viewer ? viewer : null;
    }

    /**
     * @param buffer           the Neovim buffer of the editor's document
     * @param takeNeovimCursor {@code true} when Neovim jumped into this document: the caret follows
     *                         Neovim's cursor instead of Neovim's cursor following the caret
     */
    public static NeovimEditorController attach(IEditorPart part, NeovimSession session, DocumentBuffer buffer,
            EditorWindow window, boolean takeNeovimCursor) throws Exception {
        if (!(part instanceof ITextEditor textEditor)) {
            throw new IllegalArgumentException("Active part is not an ITextEditor");
        }

        StyledText widget = null;
        Control control = textEditor.getAdapter(Control.class);
        if (control instanceof StyledText st) {
            widget = st;
        } else {
            ITextViewer viewer = textEditor.getAdapter(ITextViewer.class);
            if (viewer != null) {
                widget = viewer.getTextWidget();
            }
        }
        if (widget == null) {
            throw new IllegalStateException("Could not obtain StyledText from editor");
        }

        if (documentOf(textEditor) == null) {
            throw new IllegalStateException("Editor has no IDocument");
        }
        NeovimEditorController controller = new NeovimEditorController(textEditor, session, widget, buffer, window);
        try {
            controller.start(takeNeovimCursor);
        } catch (RuntimeException | Error e) {
            // Undo what start registered (close is safe for steps that did not happen), so that no
            // controller the attach manager does not know of keeps the editor's keys.
            try {
                controller.close();
            } catch (RuntimeException | Error closing) {
                e.addSuppressed(closing);
            } finally {
                controller.releaseWindowViews(); // never attached: no Neovim line, no command line row
            }
            throw e;
        }
        return controller;
    }

    /**
     * Takes away what shows this editor's Neovim window beyond the controller's life, its status row
     * ({@link StatusRows#release}) and its line numbers ({@link LineNumberColumns}): Neovim leaves the
     * editor for good (Detach Neovim, a form page, a failed attach), not for another editor, where
     * both stay. Close the controller first. UI thread.
     */
    void releaseWindowViews() {
        STATUS_ROWS.release(styledText);
        LINE_NUMBER_COLUMNS.release(styledText);
    }

    /**
     * Takes away the rows and line numbers that show {@code session}'s windows, once it has ended
     * (shut down, restarted or the plug-in stopped): its window ids mean nothing any more. Those of a
     * newer session stay.
     * Any thread; the work is queued on the UI thread.
     */
    public static void releaseWindowViews(NeovimSession session) {
        if (SwtUiExecutor.INSTANCE.isAvailable()) { // not once the workbench has closed: the rows went with it
            SwtUiExecutor.INSTANCE.asyncExec(() -> {
                STATUS_ROWS.release(new SessionStatusLines(session));
                LINE_NUMBER_COLUMNS.release(new SessionLineNumbers(session));
            });
        }
    }

    public ITextEditor getEditor() {
        return editor;
    }

    /**
     * Eclipse saved this editor's document: compare it with Neovim's buffer and repair a drift
     * ({@link BufferSynchronizer#checkAfterSaveAsync}), unless Eclipse is typing an insert, whose
     * text reaches Neovim at {@code Esc}. UI thread.
     */
    void afterSave() {
        if (!closed) {
            synchronizer.checkAfterSaveAsync(
                    () -> isNeovimModeActive() && !session.isTypingMode() && !session.isLeavingInsertMode());
        }
    }

    public boolean isClosed() {
        return closed;
    }

    /**
     * @return {@code true} if Neovim currently owns keys
     */
    public boolean isNeovimModeActive() {
        return started && neovimModeActive && !closed;
    }

    /**
     * Toggle Neovim key handling vs plain Eclipse editing.
     * @return the new state ({@code true} = Neovim mode)
     */
    public boolean toggleNeovimMode() {
        return setNeovimModeActive(!neovimModeActive);
    }

    /**
     * Enable or disable Neovim key handling without detaching the session.
     * Switching <em>to</em> Neovim mode pushes the current Eclipse document into Neovim.
     *
     * @return the applied state ({@code true} = Neovim mode)
     */
    public boolean setNeovimModeActive(boolean active) {
        if (closed) {
            return false;
        }
        neovimModeActive = active;
        keyInterceptor.setEnabled(active);
        if (active) {
            // First: text the input method is still composing leaves the document, before it is pushed.
            // Not in an insert Eclipse types, where the composition goes on.
            compositionsFollow(session.commandLineOpen());
            // Eclipse may have edited the document while Neovim mode was off: resync into Neovim.
            // Must not block here (this runs on the UI thread).
            int offset = styledText.isDisposed() ? 0 : offsets.caretModelOffset();
            int[] lineCol = DocumentPositions.offsetToCursor(documentOf(editor), offset);
            pushDocumentAndCursorAsync(lineCol[0], lineCol[1], false);
            modeStatus.setMode(session.getMode());
            cursorStyle.updateForMode(session.getMode());
            if (searchHighlighter != null || neovimHighlighter != null) {
                session.resendSearchAsync(buffer); // cleared in Eclipse mode
            }
            floatingWindows.setInsertMode(VimModes.isTyping(session.getMode()));
            showFloats(session.floatingWindows()); // cleared in Eclipse mode too
            LOG.info("Mode → NEOVIM (keys to nvim)");
        } else {
            modeStatus.setHostEclipseMode();
            // Neovim's command line, if one is open, would wait for keys it no longer gets: it is
            // abandoned, as a click away from it does.
            if (VimModes.isCmdline(session.getMode())) {
                session.abandonLineAsync();
            }
            if (session.inPluginFloat()) {
                session.leaveFloatAsync(); // a picker's prompt would take keys that are Eclipse's now
            }
            commandLineEdits.update(false);
            lineInput.lineOpen(false);
            if (commandWindowPanel.isOpen()) { // the same for the command-line window
                session.closeCommandWindowAsync();
                commandWindowShown = false;
                commandWindowPanel.show(CommandWindowView.CLOSED);
            }
            floatingWindows.clear(); // Neovim's windows are not shown in Eclipse mode; they come back with Neovim mode
            cursorStyle.setHidden(false); // Eclipse's caret, whatever Neovim's cursor was in
            session.endCompletionAsync(); // Neovim would wait for the list's next key, which it no longer gets
            cursorStyle.updateForMode("i"); // thin caret for normal typing
            selectionView.clearBlock();
            LINE_NUMBER_COLUMNS.visualCursor(styledText, 0); // a selection made now is Eclipse's
            if (searchHighlighter != null) {
                searchHighlighter.clear(); // Neovim's search is not Eclipse's: nothing of it stays
            }
            if (neovimHighlighter != null) {
                neovimHighlighter.clear(); // nor are its matches
            }
            LOG.info("Mode → ECLIPSE (keys to IDE)");
        }
        keyContext.update();
        ToggleButtonRefresh.request(); // the toolbar button: pressed or raised
        return neovimModeActive;
    }

    /** A key mapped in Neovim ({@code gd}, {@code gt}, ...) asks Eclipse to act. Session thread. */
    private void onIdeAction(IdeAction action) {
        if (closed || !neovimModeActive) {
            return;
        }
        HostCommands.runOnUi(() -> {
            if (!closed && !styledText.isDisposed()) {
                IdeActions.run(action, editor, viewerOf(editor), offsets.caretModelOffset(),
                        session::normalAsync, NavigationHistorySteps.trailOf(session));
            }
        });
    }

    /**
     * Neovim handed a command to Eclipse ({@code :q} as {@code :Eclipse quit}). It is this editor's
     * when Neovim drives it: one Neovim serves every editor, and only the attached one listens.
     * Session thread; the work goes to the UI thread.
     */
    private void onHostCommand(HostCommand command) {
        if (closed || !neovimModeActive) {
            return;
        }
        HostCommands.run(command, editor);
    }

    /**
     * A command line opened ({@code ":"}, {@code "/"} ...) or closed ({@code ""}): Neovim draws it
     * (ui2, as a float). The editor lets Eclipse's Paste reach it while it is open
     * ({@link CommandLineEditHandlers}), gives a typed search's match the current-match color, and
     * puts the keys back into the command-line window when a line typed there ends. RPC thread.
     */
    private void onCmdlineType(String type) {
        if (closed || !neovimModeActive) {
            return;
        }
        HostCommands.runOnUi(() -> {
            if (!closed && !styledText.isDisposed()) {
                boolean open = !type.isEmpty();
                commandLineEdits.update(open);
                // Not "open": a mapping's :...<CR> has opened and closed the line before this runs, and a word
                // begun since would be taken for the line's, and end with it. A float's prompt composes in Neovim too.
                compositionsFollow(session.commandLineOpen());
                if (searchHighlighter != null) {
                    searchHighlighter.setSearchTyped("/".equals(type) || "?".equals(type));
                }
                if (!open && commandWindowPanel.isOpen()) {
                    commandWindowPanel.focus(); // a : typed in the command-line window ended: back to the window
                }
            }
        });
    }

    /**
     * Eclipse's Paste while a command line is open: the clipboard's text goes to Neovim's line as a
     * paste ({@code nvim_paste}), whatever it holds. UI thread.
     */
    private void pasteIntoCommandLine() {
        if (closed || styledText.isDisposed()) {
            return;
        }
        SystemClipboard.INSTANCE.paste(ClipboardPort.Selection.CLIPBOARD).filter(text -> !text.isEmpty())
                .ifPresent(session::pasteAsync);
    }

    /**
     * Sets Neovim's {@code 'background'} to dark or light as the editor's background is, when that
     * changed since the last time: at the start, and after a switch between Eclipse's light and
     * dark theme. Neovim's colorscheme then picks the matching variant for the command-line
     * window's highlights. UI thread.
     */
    private void followTheme() {
        if (closed || styledText.isDisposed()) {
            return;
        }
        org.eclipse.swt.graphics.Color background = OverlayFrame.intendedBackground(styledText);
        boolean dark = OverlayColors.isDark((background.getRed() << 16) | (background.getGreen() << 8) | background.getBlue());
        if (darkSent == null || darkSent != dark) {
            darkSent = dark;
            session.setBackgroundAsync(dark);
        }
    }

    /**
     * Neovim's command-line window opened, was redrawn or closed: the panel shows it. While it is
     * open, Neovim's mode is the window's and does not reach the editor; when it closes, the editor
     * takes the mode Neovim is in then. RPC thread.
     */
    private void onCommandWindow(CommandWindowView view) {
        if (closed) {
            return;
        }
        if (!view.open() && attachedInExMode) { // also in Eclipse mode: switching to it is what closed the window
            attachedInExMode = false;
            HostCommands.runOnUi(() -> {
                if (!closed && !styledText.isDisposed()) {
                    viewport.resendWrap();
                    askForHighlights();
                }
            });
        }
        if (!neovimModeActive) {
            return;
        }
        commandWindowShown = view.open();
        HostCommands.runOnUi(() -> {
            if (!closed && !styledText.isDisposed()) {
                commandWindowPanel.setInsertMode(VimModes.isTyping(session.getMode()));
                commandWindowPanel.show(view);
            }
        });
        if (!view.open()) {
            onModeChanged(session.getMode());
        }
    }

    /**
     * Ends Neovim's completion, if one is going on, so that Eclipse types again; and forgets a
     * {@code Ctrl-X} still waiting for its second key. Why the second: while it waits, every
     * {@code Ctrl} letter is Neovim's. Example: {@code Ctrl+X} pressed for Cut out of habit, a
     * click elsewhere, then {@code Ctrl+S}: without this, Neovim would get {@code Ctrl-X Ctrl-S}
     * (spelling suggestions) and nothing would be saved. UI thread.
     */
    private void endCompletion() {
        if (!closed && keyInterceptor.isCtrlXPending()) {
            keyInterceptor.cancelCtrlX();
            keyContext.update(); // the letters are Eclipse's again where they are not ticked
        }
        if (!closed && session.isCompleting()) {
            session.endCompletionAsync();
        }
    }

    /**
     * Neovim's floating windows changed (one opened, was redrawn, moved or closed, or Neovim's
     * cursor went into one or left it): they are drawn over this editor's text, which is the one
     * Neovim's window shows. Not in Eclipse mode, where nothing of Neovim's is shown. RPC thread.
     */
    private void onFloatingWindows(List<FloatWindow> windows) {
        if (closed || !neovimModeActive) {
            return;
        }
        HostCommands.runOnUi(() -> {
            if (!closed && neovimModeActive && !styledText.isDisposed()) {
                showFloats(windows);
            }
        });
    }

    /**
     * Draws {@code windows}, and hides the editor's caret while Neovim's cursor is in one of them
     * that a plug-in opened ({@code FloatingWindows.hasFocusedFloat}: a picker's prompt), shows it
     * again once the cursor is back. UI thread.
     */
    private void showFloats(List<FloatWindow> windows) {
        floatingWindows.show(windows);
        lineInput.windowsDrawn();
        cursorStyle.setHidden(floatingWindows.hasFocusedFloat());
        compositionsFollow(session.commandLineOpen());
        keyContext.update(); // in a plug-in's window every Ctrl letter is Neovim's (KeyContextRule)
    }

    /**
     * An input method's committed text ({@link LineInputMethod}): on a command line as a paste, so
     * that it is text whatever it holds; elsewhere (the text in Normal mode, an insert Neovim types,
     * a plug-in's float) as typed keys, as a terminal sends a commit, because Neovim may be in
     * Normal mode, where a paste would change its buffer and keys are commands, or waiting for the
     * key of {@code r}. Example: か committed after {@code r} in the text replaces the character under
     * the cursor.
     *
     * <p>In an insert the keys go to Neovim in one input, as a terminal sends them: it reads them all before it runs
     * a timer, a scheduled function or a {@code TextChangedI} handler, so none of these can end the insert inside the
     * word. Sent one by one, {@code ddd} composed in Replace mode could be a {@code d} and then, after a plug-in's
     * {@code stopinsert}, {@code dd}: a line gone. (What runs at each letter still can, as in a terminal: an
     * {@code InsertCharPre} handler, an insert mapping. And Neovim drops what is over 16 KB, some 5,000 Japanese
     * characters in one commit.) In Normal mode each character is a key of its own, as if typed: the session looks
     * at each one ({@code @} and the register, {@code x}).
     *
     * <p>In an insert Eclipse may not type in yet (Neovim's answer to a {@code Ctrl-W} is still on its way),
     * Neovim types until it has these keys, as after any other key typed then ({@link KeyRouter}).
     */
    private void commitComposition(String text) {
        if (session.commandLineOpen()) {
            session.pasteAsync(text);
        } else if (session.isNeovimDrivenInsert()) {
            session.inputAsync(NvimKeys.escapeLiteral(text)); // also while the insert waits for a key (Ctrl-V)
        } else if (session.isTypingMode() && !session.isWaitingForArgument()) {
            // Not for the character r waits for, which Neovim reports as Replace mode.
            session.driveInsertFromNeovim();
            session.inputAsync(NvimKeys.escapeLiteral(text));
        } else {
            LineComposition.asKeys(text).forEach(session::inputAsync);
        }
    }

    /** Tells the input method's handling whose a composition is now, and where Neovim's cursor is. UI thread. */
    private void compositionsFollow(boolean lineOpen) {
        lineInput.follow(composesInNeovim(lineOpen), compositionPlace(session, lineOpen));
        commandWindowPanel.compositionFollows();
    }

    /**
     * Where Neovim's cursor is now, for an input method's composition. All of it from the session, which has a report
     * before the editor has dealt with it: the floats drawn here are older than the mode, and a word begun as a
     * picker closes would be taken for its prompt's.
     */
    private static LineComposition.Place compositionPlace(NeovimSession session, boolean lineOpen) {
        return LineComposition.Place.of(lineOpen, session.pluginFloat(), VimModes.isTyping(session.getMode()));
    }

    /** Whether an input method's composition is Neovim's now ({@link LineComposition#composesInNeovim}). */
    private boolean composesInNeovim(boolean lineOpen) {
        return neovimModeActive && LineComposition.composesInNeovim(lineOpen, session.isWaitingForArgument(),
                VimModes.isTyping(session.getMode()), eclipseTyping());
    }

    /**
     * Where an input method's composition is drawn and its candidates listed
     * ({@link LineInputMethod}): Neovim's cursor in a window drawn here ({@code FloatingWindows.cursorCell}),
     * or, while that cursor is in the text itself (Normal mode, no line open, no float entered), the
     * editor's caret, which stands on it. {@code null} while neither is known. Example: {@code r}
     * then Japanese in Normal mode; the composing か is drawn over the character it will replace.
     */
    private Rectangle compositionCell() {
        Rectangle drawn = floatingWindows.cursorCell();
        if (drawn != null || session.commandLineOpen() || hasFocusedFloat()) {
            return drawn;
        }
        Caret caret = styledText.getCaret();
        return caret == null || caret.isDisposed() ? null : caret.getBounds();
    }

    /** The input method's handling, for tests that commit a composition without an input method. */
    LineInputMethod lineInputForTests() {
        return lineInput;
    }

    /** Whether Neovim's cursor is in a plug-in's window drawn here; {@code false} while the editor is being built. */
    private boolean hasFocusedFloat() {
        return floatingWindows != null && floatingWindows.hasFocusedFloat();
    }

    /**
     * The mouse on a plug-in's floating window goes to Neovim when a click in the text would
     * ({@link #neovimHandlesMouse}), and only while this editor has the keyboard: Neovim's windows
     * are this editor's then. Not during an insert Eclipse types, even with the cursor in a float
     * (one a mapping entered on the same buffer): Neovim's text is behind Eclipse's until Esc.
     * While the command-line window ({@code q:}) has the keyboard, in every mode: all its keys are
     * Neovim's, an insert there too, and a click on a float over it enters that float with the
     * insert going on, as in a terminal ({@code entered_float} in {@code core/lua/windows/floats.lua}
     * lets Neovim stay there). Neovim decides that from its own state at the click, not Eclipse from
     * the mode it last heard of, which is behind when the click comes right after the {@code i}.
     * Unlike a click in the text it leaves nothing: the picker stays open. UI thread.
     */
    private void floatMouse(int grid, String button, String action, String modifier, int row, int col) {
        boolean eclipseTypes = VimModes.isTyping(session.getMode()) && !session.isNeovimDrivenInsert();
        if (commandLineHasFocus() || (styledText.isFocusControl() && neovimHandlesMouse() && !eclipseTypes)) {
            session.floatMouseAsync(grid, button, action, modifier, row, col);
        }
    }

    /**
     * The mouse that fell through a float with {@code mouse = false} onto the text: the left button
     * as a click in the text, the wheel as the wheel on it, sideways too
     * ({@code WheelScroll.throughFloat}: the sideways wheel and Shift+wheel scroll sideways), when
     * Neovim scrolls for the wheel now ({@link NeovimWheel}). The middle button in the text stays Eclipse's
     * ({@link NeovimMouse}), and Eclipse does not see an event on the float's canvas, so it does
     * nothing here. UI thread.
     */
    private void mouseThroughFloat(String button, String action, String modifier, int x, int y) {
        if ("left".equals(button)) {
            mouse.fromFloat(action, modifier, x, y);
        } else if ("wheel".equals(button)) {
            switch (WheelScroll.throughFloat(action, modifier)) {
                case LINES_UP -> wheel.notch(true);
                case LINES_DOWN -> wheel.notch(false);
                case CELLS_LEFT -> wheel.sidewaysNotch(true);
                case CELLS_RIGHT -> wheel.sidewaysNotch(false);
                case NONE -> { }
            }
        }
    }

    /**
     * Runs before each click {@link NeovimMouse} hands to Neovim, and when the keyboard goes to
     * another part ({@link LineOnFocusLoss}): a {@code :}, {@code /} or {@code ?} line that is open
     * is abandoned ({@code <C-c>}), as clicking away from a field does; a click then lands in the
     * text, in that order on the input thread. The float the cursor is in goes too: for a click
     * {@link #abandonLineAndFloat}, for the keyboard leaving {@link LineOnFocusLoss} itself: Neovim
     * moves out of it, and its plug-in decides whether it closes. Also right after this editor
     * closed, for the line it left open: the session goes on with the next editor. UI thread.
     */
    private void abandonLine() {
        if (neovimModeActive && VimModes.isCmdline(session.getMode())) {
            session.abandonLineAsync();
        }
    }

    /**
     * Before each click {@link NeovimMouse} hands to Neovim: {@link #abandonLine}, and Neovim moved
     * out of the plug-in's float its cursor is in (a picker's prompt), its insert ended
     * ({@code NeovimSession.moveOutOfFloatAsync}), so that the click lands in the editor's window,
     * as in a terminal. Telescope closes itself then; fzf-lua's list stays, drawn without the focus.
     */
    private void abandonLineAndFloat() {
        // With a line open the cursor is on Neovim's command line, so the session cannot see a float
        // behind it: Neovim is asked, and does nothing when there is none.
        boolean lineOpen = VimModes.isCmdline(session.getMode());
        abandonLine();
        if (!closed && neovimModeActive && (lineOpen || session.inPluginFloat())) {
            session.moveOutOfFloatAsync(-1);
        }
    }

    /**
     * For a press that stays Eclipse's (a right click, Ctrl+click): what Eclipse then does acts on
     * the document, so Neovim moves out of a plug-in's float with the keyboard, and a {@code :} line
     * opened from it goes. A line opened from the editor stays. Neovim decides, for the reason above.
     */
    private void leaveFloatForEclipse() {
        if (!closed && neovimModeActive && (session.inPluginFloat() || VimModes.isCmdline(session.getMode()))) {
            session.leaveFloatWithLineAsync();
        }
    }

    /**
     * Whether a left click goes to Neovim's mouse ({@link NeovimMouse}): in Neovim mode, except in
     * insert and replace mode, where Eclipse places the caret itself. On a {@code :} line it first
     * abandons the line ({@link #abandonLine}). In a plug-in's float (a picker's prompt, in an
     * insert or not) the click is Neovim's too: Neovim moves out of the float first, and the click
     * lands in the editor's window, as in Normal mode.
     */
    private boolean neovimHandlesMouse() {
        String mode = session.getMode();
        return !closed && started && neovimModeActive && (!VimModes.isTyping(mode) || session.inPluginFloat());
    }

    /**
     * Whether the command-line window ({@code q:}) has the keyboard focus (the Vim Ctrl keys then go
     * to its line).
     */
    private boolean commandLineHasFocus() {
        return commandWindowPanel != null && commandWindowPanel.hasFocus();
    }

    /**
     * The command-line window gained or lost the focus: the Vim Ctrl keys reach its line while it
     * has the focus ({@link EditorKeyContext}). UI thread.
     */
    private void onCommandLineStateChanged() {
        if (closed || keyContext == null) {
            return; // the editor is going away, or the panel reports while the controller is being built
        }
        keyContext.update();
    }

    /** Whether this editor has the focus events now (no page took them; {@link #takeFocusBack}). Any thread. */
    boolean hasFocus() {
        return session.hasFocus(focusTarget);
    }

    /**
     * This editor, still attached, takes the focus back from a page shown from a window of the
     * editing Neovim ({@code WindowPane}): the focus events come here again, Neovim enters this
     * editor's window, Neovim's screen takes this editor's size again, and the mode and status
     * bar are read anew. Example: a click from the messages page back into the code. UI thread.
     */
    void takeFocusBack() {
        if (closed) {
            return;
        }
        session.focus(focusTarget);
        session.focusAttachedAsync();
        // The line's opening or closing may have gone to the page while it had the focus: set
        // Paste's handler and the input method's filters from the last line Neovim reported, in
        // Neovim mode only (Eclipse's own Paste and input method in Eclipse mode).
        boolean lineOpen = neovimModeActive && session.commandLineOpen();
        commandLineEdits.update(lineOpen);
        compositionsFollow(lineOpen);
        viewport.resendSize();
        if (neovimModeActive) {
            // The floats changed while the page had the focus events (a picker closed as Neovim
            // left its window): draw them as they are now, and show the caret again if the float
            // with the cursor is gone. Neovim sends no new list when it equals the page's last.
            floatingWindows.setInsertMode(VimModes.isTyping(session.getMode()));
            showFloats(session.floatingWindows());
        }
        session.refreshStatusAsync();
    }

    /**
     * Shows a message of the plug-in's own as Neovim shows its own (ui2, {@link NeovimSession#echoAsync}),
     * e.g. {@code E37: No write since last change} from {@code :e}. Any thread.
     */
    void showMessage(String message, boolean error) {
        if (!closed) {
            session.echoAsync(message, error);
        }
    }

    /** The line numbers beside {@code text}, an editor in the background too, or {@code null}. */
    static LineNumberColumn lineNumberColumnForTests(StyledText text) {
        return LINE_NUMBER_COLUMNS.columnOf(text);
    }

    /** This editor's status row, for tests (the rows it keeps under the text). UI thread. */
    StatusLineRow statusLineRowForTests() {
        return statusLineRow;
    }

    /** A jump plug-in's labels as they would be painted now, for tests; empty without the highlighter. UI thread. */
    List<JumpLabelPainter.Painted> jumpLabelsForTests() {
        return neovimHighlighter == null ? List.of() : neovimHighlighter.paintedLabels();
    }

    /** Redraws the status bar item and re-reads Neovim's side of it (a preference changed). */
    void refreshStatusLine() {
        modeStatus.refreshNow();
        session.refreshStatusAsync();
    }

    /** Shows (or clears) {@code rec @a} after the mode in the status bar; called when a macro recording starts or stops. */
    private void onRecordingChanged(String register) {
        modeStatus.setRecording(register);
    }

    /**
     * Whether a document change right now, the first of an insert, is typing to re-type at Esc; see
     * {@link InsertReplay#tracksChange}. Only while Neovim has the text the change is made to: re-typed on
     * another text it would land on the wrong line, or come twice. So not while a push of the whole document
     * is under way, which may bring the change ({@link #pushDocumentAndCursorAsync}), nor after an edit
     * Neovim does not have. Example: Neovim mode is switched off and on in an insert, and Enter and {@code x}
     * are typed at once; the push brought the text from before the Enter, so Neovim has no line for the
     * {@code x} yet. Text that is not re-typed is among the changed lines Esc pushes; only {@code .} and a
     * count ({@code 3i}) do not know it.
     */
    private boolean isTrackableInsertChange() {
        return !documentPush.isUnderWay() && synchronizer.neovimHasEclipsesEdits()
                && InsertReplay.tracksChange(!closed && neovimModeActive, synchronizer.isApplyingRemote(),
                        session.getMode(), session.isNeovimDrivenInsert());
    }

    /**
     * Runs Eclipse's Word Completion or Content Assist for Vim's insert-mode {@code Ctrl-N},
     * {@code Ctrl-P} and {@code Ctrl-X Ctrl-O} (KeyRouter), through the editor's command handlers, as
     * {@code Alt+/} and {@code Ctrl+Space} would. Posted, so it runs after the key event that asked
     * for it. An editor without the command (no handler) just logs it. UI thread.
     */
    private void runCompletion(KeyRouter.Completion completion) {
        String commandId = completion == KeyRouter.Completion.WORD
                ? ITextEditorActionDefinitionIds.HIPPIE_COMPLETION
                : ITextEditorActionDefinitionIds.CONTENT_ASSIST_PROPOSALS;
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (closed || styledText.isDisposed()) {
                return;
            }
            try {
                editor.getSite().getService(IHandlerService.class).executeCommand(commandId, null);
            } catch (Exception e) {
                LOG.log(Level.FINE, "cannot run " + commandId + " in " + editor.getTitle(), e);
            }
        });
    }

    /**
     * Runs Eclipse's own command for {@code nvimKey} ({@code <C-w>}), which the plug-in's normal-mode
     * binding took in an insert, before the key contexts had switched to the insert letters
     * ({@link KeyRouter#routeBound}). The contexts are switched now, so the binding found is
     * Eclipse's (Close, for {@code Ctrl+W} in the Java editor), then it runs, posted after this key
     * event as a binding's command would. A key Eclipse binds nothing to does nothing. UI thread.
     */
    private void runEclipseBinding(String nvimKey) {
        char letter = VimCtrlKeys.letterOf(nvimKey);
        if (letter == 0) {
            return;
        }
        keyContext.update(); // the insert letters, now that the mode is known to be insert
        String keySequence = "CTRL+" + Character.toUpperCase(letter);
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (closed || styledText.isDisposed()) {
                return;
            }
            try {
                ParameterizedCommand command = KeyBindings.commandFor(keySequence);
                if (command != null && !VimCtrlKeys.isCtrlKeyCommand(command.getId())) {
                    editor.getSite().getService(IHandlerService.class).executeCommand(command, null);
                }
            } catch (Exception e) {
                LOG.log(Level.FINE, "cannot run Eclipse's " + keySequence + " in " + editor.getTitle(), e);
            }
        });
    }

    /**
     * Called by the key listener at a sync point (Esc, or a Ctrl key Neovim handles while Eclipse
     * types), and where Neovim asks for the text of an insert that ends ({@link #takeTypedText}). Every
     * hand-over of typed text comes through here, so here composing text leaves the document: it is not
     * typed yet, whatever the key does ({@code Ctrl-O}, a {@code Ctrl-T} mapped to {@code Esc}). UI thread.
     */
    private InsertReplay.SyncPoint consumeSyncPoint() {
        if (styledText.isDisposed()) {
            return null;
        }
        lineInput.beforeHandOver();
        return insertTracker.consumeSyncPoint(offsets.caretModelOffset());
    }

    /**
     * Sends one key (Neovim notation) to Neovim; used by the key-binding command for Vim Ctrl keys.
     * In an insert Eclipse types, the typed text goes to Neovim first (a sync point, {@link KeyRouter}).
     */
    public void sendKey(String nvimKey) {
        if (!closed && neovimModeActive && commandWindowPanel.isOpen()) {
            commandWindowPanel.ctrlKey(nvimKey); // the command-line window's, in every mode
            return;
        }
        if (!closed && neovimModeActive) {
            keyInterceptor.routeBound(nvimKey);
        }
    }

    /** Re-applies the Ctrl-key preferences (see {@link EditorKeyContext#refresh()}). */
    void refreshKeyContext() {
        keyContext.refresh();
    }

    /**
     * Ends insert mode with Neovim's cursor on the caret, for a rename that Enter accepted
     * ({@link LinkedEditWatch}). Enter puts the caret back where the rename began, on the name's
     * first letter. An Esc alone would then move the cursor one to the left, as Esc does in Vim
     * (the insert position before the {@code n} of {@code name} becomes the character before it);
     * so the cursor is put on the caret afterward, queued behind the Esc. UI thread.
     *
     * <p>The caret's place is a {@link Position}, which the document moves with its text: leaving the
     * insert takes an input method's composing text out. Example: か composed in {@code beta}, whose linked
     * edit exits after the word: the offset from before pointed at the next line once か was gone.
     */
    private void leaveInsertAtCaret() {
        IDocument document = documentOf(editor);
        Position caret = new Position(offsets.caretModelOffset());
        try {
            document.addPosition(caret);
        } catch (BadLocationException e) {
            throw new IllegalStateException("the caret is outside its document", e); // never: it was read just now
        }
        boolean left;
        try {
            left = keyInterceptor.leaveInsertMode();
        } finally {
            document.removePosition(caret);
        }
        if (left) {
            // Deleted: the caret stood inside the composing text, and is now where that was.
            int offset = caret.isDeleted() ? offsets.caretModelOffset() : caret.getOffset();
            int[] lineCol = DocumentPositions.offsetToCursor(document, offset);
            session.setCursorAsync(lineCol[0], lineCol[1]);
        }
    }

    /** A completion remembers the line as it was before a push (the constructor says more). */
    private void endCompletionAfterPush() {
        if (!closed) {
            session.endCompletionAsync();
        }
    }

    /** Whether the last mode reported was insert or replace (for {@link #linkedEditWatch}). */
    private volatile boolean typingSeen;
    /**
     * How many inserts have ended whose text is not known to be in Neovim yet, with the caret held meanwhile
     * ({@link CaretSync#holdNeovimCursor}): Eclipse does not type in the next insert before they are done
     * ({@link NeovimSession#setInsertEnding}). A count, since the next one can end while the first is finished.
     */
    private final AtomicInteger insertsEnding = new AtomicInteger();

    private void onModeChanged(String mode) {
        if (closed) {
            return;
        }
        if (!Objects.equals(mode, loggedMode)) {
            loggedMode = mode;
            LOG.fine(() -> "Mode → " + mode);
        }
        if (!neovimModeActive) {
            return; // status shows ECLIPSE until user toggles back
        }
        keyContext.updateFromAnyThread(mode);
        boolean typingNow = VimModes.isTyping(mode);
        HostCommands.runOnUi(() -> {
            if (!closed && !styledText.isDisposed()) {
                floatingWindows.setInsertMode(typingNow); // the cursor in a drawn window: a bar in an insert
                compositionsFollow(session.commandLineOpen()); // who types may have changed
            }
        });
        if (commandWindowShown) {
            // The command-line window's mode: its cursor shows it; the editor keeps its own state
            // (no thin caret, no Eclipse typing) until the window closes (onCommandWindow).
            HostCommands.runOnUi(() -> {
                if (!closed) {
                    commandWindowPanel.setInsertMode(VimModes.isTyping(mode));
                }
            });
            return;
        }
        boolean typing = VimModes.isTyping(mode);
        if (typing != typingSeen) {
            typingSeen = typing;
            // On the UI thread, where linked mode is read; in the order the modes came.
            SwtUiExecutor.INSTANCE.asyncExec(() -> {
                if (!closed) {
                    if (typing) {
                        linkedEditWatch.insertBegan();
                    } else {
                        linkedEditWatch.insertEnded();
                        synchronizer.insertEnded(editor.isDirty());
                    }
                }
            });
            if (!typing) {
                if (!session.isLeavingInsertMode()) { // an Esc of the user's hands the text over itself
                    insertsEnding.incrementAndGet(); // before the hold: no letter of Eclipse's in between
                    caretSync.holdNeovimCursor();
                    boolean queued = synchronizer.pushTypedText(push -> {
                        caretSync.pushThenPlaceCursor(push);
                        endCompletionAfterPush();
                    }, () -> {
                        // Neovim reports only a cursor that moved since its last report, which was dropped if it
                        // came while Eclipse typed: "AB" typed fast, and the last one says column 1 as well.
                        try {
                            session.syncModeAndCursorFromNeovim();
                            caretSync.releaseNeovimCursor(VimModes.isVisual(session.getMode()));
                        } finally { // on the UI thread, behind the caret's move the release asked for there
                            SwtUiExecutor.INSTANCE.asyncExec(() -> session.insertFinished(insertsEnding::decrementAndGet));
                        }
                    });
                    if (!queued) { // the push in the queue counts for this end too
                        insertsEnding.decrementAndGet();
                    }
                }
                resendSkippedSearch(); // the insert ended: Neovim has Eclipse's typing now
            }
        }
        if (!typing) {
            insertTracker.reset(); // an insert ended (or never started): drop any stale snapshot
            if (foldMirror != null) {
                // Folds held while Eclipse typed; queued after the push at Esc, so the lines are there.
                SwtUiExecutor.INSTANCE.asyncExec(() -> {
                    if (!closed && !styledText.isDisposed()) {
                        foldMirror.resume();
                    }
                });
            }
        }
        try {
            modeStatus.setMode(mode);
        } catch (Exception e) {
            LOG.log(Level.FINE, "modeStatus update failed", e);
        }
        try {
            cursorStyle.updateForMode(mode);
        } catch (Exception e) {
            LOG.log(Level.FINE, "cursorStyle update failed", e);
        }
    }

    private void onCursorChanged(CursorPos pos) {
        if (VimModes.isVisual(session.getMode())) {
            return;
        }
        caretSync.onNeovimCursor(pos);
    }

    private void onVisualSelection(VisualSelection sel) {
        if (closed) {
            return;
        }
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (closed || styledText.isDisposed()) {
                return;
            }
            try {
                IDocument doc = documentOf(editor);
                if (doc != null) {
                    selectionView.show(doc, sel);
                    showVisualCursorLine(sel.active() ? sel.cursorLine1Based() : 0);
                }
            } catch (Exception e) {
                LOG.log(Level.FINE, "Visual selection apply failed", e);
            }
        });
    }

    /** Eclipse changed the selection (Move Lines), and Neovim's cursor went along to {@code cursorLine1Based}. */
    private void onFollowedSelection(int cursorLine1Based) {
        SwtUiExecutor.INSTANCE.asyncExec(() -> {
            if (!closed && !styledText.isDisposed()) {
                showVisualCursorLine(cursorLine1Based);
            }
        });
    }

    /** The line the distances count from in a visual selection, 1-based; 0 without one. In Eclipse mode the caret's. UI thread. */
    private void showVisualCursorLine(int line1Based) {
        LINE_NUMBER_COLUMNS.visualCursor(styledText, neovimModeActive ? line1Based : 0);
    }

    /** From {@link #close} on, {@code sync} carries the document's changes ({@link BufferSynchronizer#handOverTo}). */
    void handOverTo(UnattachedDocumentSync sync) {
        synchronizer.handOverTo(sync);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        ToggleButtonRefresh.request(); // greys the toolbar button out, unless another editor attaches
        cleanup.run();
        LOG.fine("Detached Neovim from editor: " + editor.getTitle());
    }

    /** What the command-line window panel asks of Neovim; a page's panel uses it too ({@code WindowPane}). */
    record PanelCommands(NeovimSession session) implements NeovimWindowPanel.Commands {
        @Override
        public void type(String keys) {
            session.inputAsync(keys);
        }

        @Override
        public void mouse(String button, String action, String modifier, int row, int col) {
            session.commandWindowMouseAsync(button, action, modifier, row, col);
        }

        @Override
        public void close() {
            session.closeCommandWindowAsync();
        }

        @Override
        public LineComposition.Place place() {
            return compositionPlace(session, session.commandLineOpen());
        }
    }

    /**
     * The session as {@link StatusRows}' source of lines: two are the same Neovim when their
     * sessions are the same object (a record's {@code equals}).
     */
    private record SessionStatusLines(NeovimSession session) implements StatusRows.Source {
        @Override
        public void addStatusLineListener(Consumer<GridSnapshot> listener) {
            session.addStatusLineListener(listener);
        }

        @Override
        public void removeStatusLineListener(Consumer<GridSnapshot> listener) {
            session.removeStatusLineListener(listener);
        }

        @Override
        public void addBottomRowsListener(Consumer<BottomRows> listener) {
            session.addBottomRowsListener(listener);
        }

        @Override
        public void removeBottomRowsListener(Consumer<BottomRows> listener) {
            session.removeBottomRowsListener(listener);
        }

        @Override
        public BottomRows bottomRows() {
            return session.bottomRows();
        }

        @Override
        public GridSnapshot statusLine(int window) {
            return session.statusLine(window);
        }

        @Override
        public void setStatusLineWidthAsync(int window, int columns) {
            session.setStatusLineWidthAsync(window, columns);
        }
    }

    /** {@link LineNumberColumns.Source} on a session: one value for one Neovim, as a record of it is. */
    private record SessionLineNumbers(NeovimSession session) implements LineNumberColumns.Source {
        @Override
        public void addLineNumbersListener(Consumer<Void> changed) {
            session.addLineNumbersListener(changed);
        }

        @Override
        public void removeLineNumbersListener(Consumer<Void> changed) {
            session.removeLineNumbersListener(changed);
        }

        @Override
        public LineNumbers.State lineNumbers() {
            return session.lineNumbers();
        }
    }

    /**
     * {@link DocumentPush.Neovim} on the session, for this editor's buffer in its own window.
     *
     * @param folder the window's folder, or {@code null} (see {@link #windowFolder})
     */
    private record SessionPushTarget(NeovimSession session, DocumentBuffer buffer, EditorWindow window,
            String folder) implements DocumentPush.Neovim {
        @Override
        public void queue(Runnable work) {
            session.runAttachSetup(work);
        }

        @Override
        public void showDocumentBuffer(boolean jumped) throws Exception {
            session.showWindow(buffer, window, folder, jumped);
        }

        @Override
        public void setIndentation(int tabWidth, Indentation indentation) throws Exception {
            session.setIndentation(tabWidth, indentation);
        }

        @Override
        public void fitScreen() throws Exception {
            session.fitScreenToWindow();
        }

        @Override
        public void setCursor(int line1, int col0) throws Exception {
            session.setCursor(line1, col0);
        }

        @Override
        public List<String> takeChangedText() {
            return session.takeChangedText(buffer);
        }

        @Override
        public boolean goToLastPosition() throws Exception {
            return session.goToLastPositionIfReopened(buffer);
        }

        @Override
        public void takeCursorFromNeovim() {
            session.syncModeAndCursorFromNeovim();
        }

        @Override
        public boolean bufferInSyncAt(long stamp) {
            return buffer.isOpenIn(session) && buffer.isInSyncAt(stamp);
        }
    }

}
