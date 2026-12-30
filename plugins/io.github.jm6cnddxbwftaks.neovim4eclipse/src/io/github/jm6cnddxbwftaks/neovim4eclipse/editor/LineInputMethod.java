// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Caret;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.IME;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * An input method's composition (Japanese, Chinese, Korean) whenever the keys are Neovim's, not
 * Eclipse's: Neovim's cursor in a window it draws itself (its command line, a plug-in's float such
 * as a picker's prompt), or in the text outside an insert Eclipse types (Normal mode, Replace mode).
 * Shown at that cursor, and handed to Neovim at its commit, not written into the document. The
 * decisions are {@link LineComposition}'s; this is the SWT side.
 *
 * <h2>Why a filter</h2>
 * Neovim draws its command line itself (ui2), over the editor's last row, and the editor's text
 * widget keeps the keyboard, so the input method composes in the {@link StyledText}, which would
 * put the composing text into the document. In Normal mode in the text the same: each composing
 * step reached Neovim's buffer and its undo history, and {@code u} brought them back as text.
 * While the keys are Neovim's ({@link #lineOpen}), a display filter takes the
 * text widget's {@code ImeComposition} events before the widget sees them (a filter runs before any
 * listener, and an event whose type it clears goes no further):
 * <ul>
 *   <li>{@code COMPOSITION_CHANGED}: the composing text is drawn in a small box at the line's
 *       cursor; at the commit the committed text goes to Neovim (on the line as a paste, in a
 *       float as typed keys: the owner's {@code commit}), and the key presses that repeat it are dropped by a second filter (measured on GTK, Windows and macOS:
 *       every system delivers the commit as key presses too). The event is taken from the widget
 *       ({@code type} cleared) but not refused ({@code doit} stays true): on macOS a refused
 *       commit tells Cocoa no key input happened, and Cocoa then sends the raw key that ended the
 *       composition, the Enter, which would run the line (SWT's Cocoa {@code IME.insertText},
 *       {@code Composite.keyDown}).</li>
 *   <li>The candidate list: every system places it at the widget's {@link Caret} (Cocoa's
 *       {@code firstRectForCharacterRange}, GTK's {@code gtk_im_context_set_cursor_location},
 *       Windows' {@code ImmSetCandidateWindow}), not where the plug-in answers
 *       {@code COMPOSITION_OFFSET}. So while a composition goes on, the widget's caret is moved to
 *       the line's cursor, and put back when the composition ends (a commit, a cancel, the line
 *       closing): on the command line Eclipse's caret,
 *       in a float the stand-in {@code CursorStyleController} puts there while the composition
 *       goes on (a float has no caret otherwise, and the list opened elsewhere); and back there at
 *       each repaint while composing, since StyledText moves its caret to the text whenever Neovim
 *       redraws it meanwhile ({@link #onPaint}).</li>
 *   <li>{@code COMPOSITION_SELECTION}: no selection, at the document's start, or where SWT holds the
 *       composition. macOS asks for it, and SWT 3.128's Cocoa side throws without an answer.</li>
 * </ul>
 *
 * <h2>Look Up on macOS</h2>
 * macOS asks the same two questions with no composition in sight: <em>Look Up</em> (Ctrl+Cmd+D) asks
 * which character is under the pointer ({@code COMPOSITION_OFFSET}), then for the word's text, which
 * SWT cuts out of the selection ({@code COMPOSITION_SELECTION}). Answered as above it found nothing in
 * Visual mode. So while text is selected in the text and nothing is composed, both questions go to the
 * widget ({@link #askedAboutTheSelection}), as in Eclipse mode. Without a selection they do not: SWT has
 * no text to give then, in Eclipse mode either.
 *
 * <p>SWT also asks for the selection as a composition begins, and the two cannot be told apart. One begun
 * in Visual mode is therefore held at the selection, not at the document's start. That changes nothing
 * for the document, since the filter takes every {@code COMPOSITION_CHANGED} wherever it stands.
 *
 * <h2>Ending a composition</h2>
 * The line or the float it is composed for closing, the insert it is composed in ending, a click or the focus
 * leaving end it, and nothing is sent. On Linux the input
 * method ends it itself. One that commits its text then (Korean ones do, others can be set so) sends it at a
 * click or as the focus leaves; for a line, a float or an insert that is gone it is dropped, however late it comes
 * ({@link LineComposition#abandon}). On Windows SWT ends it when the focus leaves, by committing it
 * ({@code CPS_COMPLETE} in SWT 3.128's Win32 {@code IME.WM_KILLFOCUS}, before the widget's
 * {@code FocusOut}), and that commit is dropped ({@link LineComposition#commitIsAnEnd}); but SWT
 * does not end it for a click in the text: SWT asks {@code COMPOSITION_OFFSET} where the click is, the answer
 * ({@code index} 0, at the line's cursor) puts it inside the composition, and SWT hands the click
 * to the input method instead of ending the composition (SWT 3.128's Win32
 * {@code IME.WM_LBUTTONDOWN}): the Microsoft IME's candidate list stayed open until a second click.
 * On macOS it would not end it at all (measured: a click or the focus leaving never ends a
 * composition). And no system ends it when only the owner changes: Eclipse mode chosen with the
 * tool bar's button, which takes no focus. SWT has a call for none of these: GTK's
 * {@code gtk_im_context_reset}, Cocoa's {@code discardMarkedText}, and Win32's
 * {@code ImmNotifyIME} with {@code CPS_CANCEL} (which throws the composition away, where
 * {@code CPS_COMPLETE} would commit it), are called through SWT's internal classes, by reflection,
 * so a later SWT without them only leaves the composition open, as before. Until SWT has a public
 * call for it.
 *
 * <p>On macOS {@code discardMarkedText} ends the composition for the input method alone: SWT's own
 * {@code IME} keeps the composing text and where it began (the answer to
 * {@code COMPOSITION_SELECTION}, above: offset 0, or the selection), and the next commit to reach the text widget would delete
 * that range of the document (the filters take one while they are on: the next key in Eclipse mode,
 * say). Example: {@code :abc}, Japanese, {@code kyou} (今日, with Live Conversion), a click in the
 * text, then Eclipse mode and {@code x}: the file's first two characters were gone (as many as were
 * composed).
 * So an empty composing text follows ({@code [view setMarkedText:@"" selectedRange:{0, 0}]}), which
 * ends SWT's composition too; its event has no text and nothing committed, and the filter takes it,
 * so it reaches neither the line nor the document. The filter must therefore still be on: {@link #dropComposition} runs only so.
 *
 * <h2>When the keys change hands</h2>
 * A composition has one owner. When the keys change hands it ends, and the other side never gets the
 * rest of it:
 * <ul>
 *   <li>Neovim's, and the keys become Eclipse's ({@link #lineOpen} {@code false}): it is dropped, and what
 *       SWT still says of it is kept from the widget ({@link CompositionLeftover}, which outlives this
 *       object: the editor's controller may go meanwhile).</li>
 *   <li>The widget's, and the keys become Neovim's ({@code true}): its composing text leaves the document
 *       at once ({@link ComposingText#takeOut}), and what SWT still says of it stays in the filter. Example:
 *       か composed in Eclipse mode, then Neovim mode; left alone, か stayed in the file, and the rest of
 *       the word went to Neovim as commands.</li>
 * </ul>
 * So while the filters are on, nothing that SWT's {@link IME} speaks of is in the document, whoever
 * began it; the plug-in need not know when an input method has done what it was asked (it runs in a
 * process of its own).
 *
 * <p>{@code StyledText} still underlines what SWT's {@link IME} speaks of, on the user's own characters then:
 * {@link CompositionUnderline}.
 *
 * <p>UI thread only.
 */
final class LineInputMethod {

    private static final Logger LOG = Logger.getLogger(LineInputMethod.class.getName());

    private final StyledText widget;
    private final Supplier<Rectangle> cursorCell;
    private final Consumer<String> commit;
    private final Consumer<Boolean> composingCaret;
    private final LineComposition composition = new LineComposition();
    /** What the input method composes in the widget itself, while the keys are Eclipse's. */
    private final ComposingText inText;
    /** Where a composition of Neovim's goes: as {@link #follow} was last told, or where Neovim was when it began ({@link #composed}). */
    private LineComposition.Place place = LineComposition.Place.TEXT;
    private final BooleanSupplier neovimsNow;
    private final Supplier<LineComposition.Place> placeNow;
    private final Listener watchFilter = this::onWatch;
    private final Listener disposeListener = e -> dispose();
    /** The display {@link #watchFilter} is on, or {@code null}. */
    private Display watched;
    /** {@link #lineOpen} is switching the filters, or {@link #end} ending a composition, now; see {@link #onWatch}. */
    private boolean switching;
    private final Listener imeFilter = this::onIme;
    private final Listener keyFilter = this::onKey;
    private final Listener endFilter = this::onEnd;
    private final Listener paintListener = this::onPaint;
    /** The composing text, drawn over the line; {@code null} until the first composition. */
    private Canvas box;
    /** The display the filters are on, or {@code null} while they are off: the widget may be gone when they come off. */
    private Display filtered;
    /**
     * The display {@link #keyFilter} is on, or {@code null}: on with the others, and kept after them
     * while a commit's key presses are still to come ({@link LineComposition#expectsEcho}).
     */
    private Display keyFiltered;
    /** Where the editor's caret was before a composition moved it to the line, or {@code null}. */
    private Point caretBefore;
    /** The caret {@link #caretBefore} belongs to: only that one is put back there. */
    private Caret caretMoved;
    /** Where {@link #placeCaret} last put {@link #caretMoved}: a caret elsewhere was placed by StyledText since. */
    private Point caretPlaced;

    /**
     * @param widget     the editor's text widget, which keeps the keyboard meanwhile
     * @param cursorCell where Neovim's cursor is in the drawn window, in the widget's coordinates, or
     *                   {@code null} while not known ({@link FloatingWindows#cursorCell})
     * @param commit     hands committed text to Neovim
     * @param composingCaret told when a composition begins ({@code true}) and ends, before the caret
     *                   is placed: while a float has the keys the widget has no caret, and
     *                   {@code CursorStyleController.composing} gives it one meanwhile
     * @param neovimsNow whether a composition is Neovim's now, asked at each of the widget's
     *                   {@code ImeComposition} events ({@link #onWatch}); {@code null}: only
     *                   {@link #lineOpen} decides (tests)
     * @param placeNow   where Neovim's cursor is now, asked as a composition of Neovim's begins; {@code null}: only
     *                   {@link #follow} tells (tests)
     */
    LineInputMethod(StyledText widget, Supplier<Rectangle> cursorCell, Consumer<String> commit, Consumer<Boolean> composingCaret,
            BooleanSupplier neovimsNow, Supplier<LineComposition.Place> placeNow) {
        this.widget = widget;
        this.cursorCell = cursorCell;
        this.commit = commit;
        this.composingCaret = composingCaret;
        this.neovimsNow = neovimsNow;
        this.placeNow = placeNow;
        this.inText = new ComposingText(widget);
        inText.adopt();
        CompositionUnderline.changed(widget); // composed before this object was made
        watched = widget.getDisplay();
        watched.addFilter(SWT.ImeComposition, watchFilter);
        // Also when the owner never gets to dispose it (its constructor failed later): a display
        // filter would keep the widget, and through it the editor, until Eclipse exits.
        widget.addListener(SWT.Dispose, disposeListener);
    }

    /** Without a caret of its own for a float (the widget always has one): for tests of the command line. */
    LineInputMethod(StyledText widget, Supplier<Rectangle> cursorCell, Consumer<String> commit) {
        this(widget, cursorCell, commit, on -> { }, null, null);
    }

    /**
     * Each of the widget's input method events, before {@link #onIme}: the filters go on or off if
     * whose the composition is changed since {@link #lineOpen} was last told. Decided from the
     * state read now, not only from the reports that call {@code lineOpen}, since one change comes
     * with no report of its own: after {@code r} Neovim reports Replace mode at once, and only the
     * answer read after the key says it waits for one character, so the report found an insert
     * Eclipse types and the composing text went into the document. Registered before the input
     * method filter, which it adds or removes while the event is dispatched; SWT stops dispatching
     * an event whose type a filter cleared, so {@code onIme} runs once.
     *
     * <p>A composition going on stays with its owner here, Neovim or the widget: an event is no place
     * to end one, since SWT has already counted the event's text as shown. The report that calls
     * {@code lineOpen} ends it, between two events. And nothing while {@link #lineOpen} runs: the
     * cancel it sends on Windows comes back as an event at once, which the input method filter must take.
     */
    private void onWatch(Event e) {
        if (ours(e) && e.detail == SWT.COMPOSITION_CHANGED) {
            CompositionUnderline.changed(widget);
        }
        if (!ours(e) || switching || composing()) {
            return;
        }
        boolean on = filtered != null;
        boolean now = neovimsNow != null ? neovimsNow.getAsBoolean() : on;
        if (now != on && !inText.present()) {
            lineOpen(now);
            if (now) {
                onIme(e);
                return;
            }
        }
        if (filtered == null) {
            toTheWidget(e);
        }
    }

    /** The keys are Eclipse's: an event of a composition of the widget's own, or what is left of Neovim's. */
    private void toTheWidget(Event e) {
        CompositionLeftover leftover = CompositionLeftover.of(widget);
        if (leftover != null) {
            dropLateCommit(e);
            leftover.onIme(e); // here: a filter added during an event may miss it
        }
        if (e.type != SWT.None && e.detail == SWT.COMPOSITION_CHANGED) {
            IME ime = widget.getIME();
            inText.before(e, ime != null && ime.getCommitCount() == e.text.length()); // as StyledText tells it
        }
    }

    /**
     * The commit of a word whose insert is over, if {@code e} is that ({@link LineComposition#abandon}): the key
     * presses that repeat it are dropped, as after a commit of Neovim's. The event itself does not reach the
     * widget in any case ({@link CompositionLeftover}).
     */
    private void dropLateCommit(Event e) {
        IME ime = widget.getIME();
        if (e.detail == SWT.COMPOSITION_CHANGED && ime != null && composition.isLateCommit(ime.getText(), ime.getCommitCount())) {
            composition.changed(ime.getText(), ime.getCommitCount());
            if (keyFiltered == null) {
                keyFiltered = widget.getDisplay();
                keyFiltered.addFilter(SWT.KeyDown, keyFilter);
            }
        }
    }

    /**
     * Where the keys go now, at every report of Neovim's that may have changed it: whether a composition
     * is Neovim's ({@link #lineOpen}), and where Neovim's cursor is. One that was composed for a line,
     * a float or an insert that is gone ends, unsent ({@link LineComposition.Place#goneAt}); the filters may stay on
     * then, since Normal mode is Neovim's too.
     */
    void follow(boolean neovims, LineComposition.Place now) {
        if (place.goneAt(now) && composing()) {
            String word = composition.composing();
            endComposition();
            composition.abandon(word);
        }
        place = now;
        lineOpen(neovims);
    }

    /**
     * The text Eclipse typed is about to go to Neovim (the insert ends, or a {@code Ctrl} key is Neovim's):
     * what the widget still composes leaves the document first, and the composition ends. Neovim would
     * otherwise record it as typed text, for {@code .} and in its undo history, and {@code u} would bring
     * it back after it was taken out; {@code Ctrl-W} would delete it in place of the word before. What SWT
     * still says of it is kept from the widget; the next composition is the widget's again if the insert
     * goes on.
     */
    void beforeHandOver() {
        if (!inText.present() || switching) {
            return;
        }
        switching = true; // the cancel's own event comes at once on Windows and macOS
        composition.abandon(widget.getIME().getText());
        try {
            inText.takeOut();
            CompositionLeftover.keepFrom(widget);
            dropComposition();
        } finally {
            switching = false;
        }
    }

    /**
     * A composition became Neovim's ({@code true}: a command line opened, Normal mode in the text or
     * a float, an insert Neovim types or Eclipse may not type in yet; {@link LineComposition#composesInNeovim}) or the text widget's
     * (an insert Eclipse types, Eclipse mode): the filters go on or off. They come off also when the
     * widget is gone, as it is when an editor closes with a line open: a filter belongs to the
     * display, which would keep it, and through it the closed editor, until Eclipse exits.
     */
    void lineOpen(boolean open) {
        if (open == (filtered != null) || switching) {
            return;
        }
        switching = true;
        try {
            switchFilters(open);
        } finally {
            switching = false;
        }
    }

    private void switchFilters(boolean open) {
        if (open) {
            if (widget.isDisposed()) {
                return;
            }
            CompositionLeftover leftover = CompositionLeftover.of(widget);
            boolean widgets = leftover == null && CompositionLeftover.placeHeld(widget) && !widget.getIME().getText().isEmpty();
            if (widgets && inText.present()) {
                composition.abandon(widget.getIME().getText());
            }
            // At once, not when the input method has ended it: on Linux it answers later, and Neovim
            // would get the half-composed text meanwhile.
            inText.takeOut();
            if (leftover != null) {
                leftover.release(); // this filter keeps it from the widget now
            }
            Display display = widget.getDisplay();
            display.addFilter(SWT.ImeComposition, imeFilter);
            if (keyFiltered == null) {
                display.addFilter(SWT.KeyDown, keyFilter);
                keyFiltered = display;
            }
            display.addFilter(SWT.MouseDown, endFilter);
            widget.addListener(SWT.FocusOut, endFilter);
            widget.addListener(SWT.Paint, paintListener);
            filtered = display;
            if (widgets) {
                dropComposition(); // with the filters on: Windows answers at once
            }
        } else {
            Display display = filtered;
            if (!widget.isDisposed()) { // else its listeners, its caret and a composition went with it
                end(); // with the filters still on: they keep what it sends from the document
                restoreCaret();
                widget.removeListener(SWT.FocusOut, endFilter);
                widget.removeListener(SWT.Paint, paintListener);
            }
            filtered = null;
            if (!widget.isDisposed()) {
                CompositionLeftover.keepFrom(widget);
            }
            if (!display.isDisposed()) {
                display.removeFilter(SWT.MouseDown, endFilter);
                display.removeFilter(SWT.ImeComposition, imeFilter);
            }
            if (widget.isDisposed() || !composition.expectsEcho()) {
                removeKeyFilter();
            } // else it stays until the echo has come (onKey): a committed i began an insert Eclipse types
        }
    }

    /**
     * SWT asks where the composition stands: nothing selected, at the place SWT holds for it (so that
     * macOS is told one place, not two), else at the document's start.
     */
    private void answerNoSelection(Event e) {
        IME ime = widget.getIME();
        e.text = "";
        e.start = ime != null ? Math.max(0, ime.getCompositionOffset()) : 0;
        e.end = e.start;
    }

    /**
     * Whether SWT's question is the widget's to answer: on macOS, with text selected (Visual mode) and
     * nothing composed, for <em>Look Up</em> (see the class comment). Not on the {@code :} line or in a
     * float, where a composition stands at Neovim's cursor, not in the text. Nor for a selection whose
     * text is not one piece of the document (a block): SWT cuts the word out of that text by document
     * offsets, and would throw.
     */
    private boolean askedAboutTheSelection() {
        if (!PlatformUtil.isMac() || !place.inText()
                || composing() || CompositionLeftover.placeHeld(widget)) {
            return false;
        }
        Point selection = widget.getSelection();
        return selection.x != selection.y && !widget.getBlockSelection()
                && widget.getSelectionText().length() == selection.y - selection.x;
    }

    private void removeKeyFilter() {
        if (keyFiltered != null && !keyFiltered.isDisposed()) {
            keyFiltered.removeFilter(SWT.KeyDown, keyFilter);
        }
        keyFiltered = null;
    }

    void dispose() {
        lineOpen(false);
        removeKeyFilter();
        inText.forget();
        if (!widget.isDisposed()) {
            // The widget outlives this controller when the editor is detached and attached again.
            widget.removeListener(SWT.Dispose, disposeListener);
        }
        if (watched != null && !watched.isDisposed()) {
            watched.removeFilter(SWT.ImeComposition, watchFilter);
        }
        watched = null;
        if (box != null && !box.isDisposed()) {
            box.dispose();
        }
    }

    private boolean ours(Event e) {
        return !widget.isDisposed() && (e.widget == widget || e.widget == widget.getIME());
    }

    private void onIme(Event e) {
        if (!ours(e) || filtered == null) {
            return;
        }
        if ((e.detail == SWT.COMPOSITION_SELECTION || e.detail == SWT.COMPOSITION_OFFSET) && askedAboutTheSelection()) {
            return; // the widget answers
        }
        switch (e.detail) {
            case SWT.COMPOSITION_SELECTION -> answerNoSelection(e);
            case SWT.COMPOSITION_OFFSET -> {
                Rectangle cell = cursorCell.get();
                if (cell != null) {
                    e.x = cell.x;
                    e.y = cell.y;
                    e.width = cell.width;
                    e.height = cell.height;
                }
                e.index = 0;
            }
            case SWT.COMPOSITION_CHANGED -> {
                IME ime = widget.getIME();
                // The input method's whole text and its committed part are the IME object's;
                // an event without one (a test's) carries its text in the event.
                String text = ime != null && !ime.getText().isEmpty() ? ime.getText() : e.text;
                int committed = ime != null ? ime.getCommitCount() : 0;
                // Nor a commit an input method answers a cancel with (IBus can be set so).
                composed(text, committed, !switching
                        && !LineComposition.commitIsAnEnd(committed, PlatformUtil.isWindows(), widget.isFocusControl()));
            }
            default -> {
                return; // another kind: the widget's
            }
        }
        e.type = SWT.None; // the text widget does not see it, so the document is not touched
    }

    /** The composition is now {@code text}, its first {@code committed} characters committed. Also for tests. */
    void composed(String text, int committed) {
        composed(text, committed, true);
    }

    /** {@link #composed(String, int)}; {@code send} false: a commit that ends the composition unsent. */
    private void composed(String text, int committed, boolean send) {
        if (placeNow != null && !text.isEmpty() && composition.composing().isEmpty()) {
            // A new word is for where Neovim is now, not for where the last report left it. Example: a plug-in ends
            // the insert (stopinsert), and "k" is composed before that report gets here. Taken for the old insert's,
            // the word ended with it when the report came (follow), and the "i" of "ki" was a command in Normal mode.
            place = placeNow.get();
        } else if (placeNow != null && committed > 0 && place.goneAt(placeNow.get())) {
            // Its line, float or insert is gone, and that report is on its way too. Example: R, "dd" composed, a
            // plug-in's stopinsert, Return: sent, "dd" deleted a line. follow ends what is still composed.
            send = false;
        }
        if (!text.isEmpty() && cursorCell.get() != null) {
            // A caret to place, also in a float; only with a cell to put it at, or the stand-in
            // would stay where StyledText put it, in the text, with no box over it.
            composingCaret.accept(true);
        }
        placeCaret();
        String sent = composition.changed(text, committed);
        if (!sent.isEmpty() && send) {
            commit.accept(sent);
        }
        showComposing();
        if (composition.composing().isEmpty()) {
            composingCaret.accept(false); // committed or cleared: nothing for a list to stand at
            // Back where StyledText put it, at once: the line may close into Normal mode, where
            // the filters stay on and lineOpen(false), which used to put it back, never comes; the
            // next composition in the text would then stand at the line's last cell.
            restoreCaret();
        }
    }

    /** Whether something is being composed for Neovim now: not in the document, and not yet sent. */
    boolean composing() {
        return !composition.composing().isEmpty();
    }

    /** The composing text's box, for tests; {@code null} before the first composition. */
    Canvas boxForTests() {
        return box;
    }

    private void onKey(Event e) {
        if (e.widget != widget) {
            return;
        }
        if (composition.dropKey(e.character)) {
            e.type = SWT.None; // the commit's echo: sent already, as text
            e.doit = false;
        }
        if (filtered == null && !composition.expectsEcho()) {
            removeKeyFilter(); // kept past lineOpen(false) only for the echo, which is now past
        }
    }

    /**
     * The widget repainted while a composition goes on: its caret back at the line's cursor, if
     * StyledText moved it. StyledText puts its caret at the text's caret offset whenever the text
     * is redrawn meanwhile (new highlights, {@code setStyleRanges}; a scroll; a resize), and the
     * systems would move the candidate list there; those end with a repaint, so one place catches
     * them. Example: on the {@code :} line, a timer of your config highlights words in the window
     * while Japanese is composed; the list comes back to the line's cursor. Not caught: a move of
     * the caret offset alone on Windows, whose caret moves without a repaint (GTK's queues one).
     * A caret already there is not moved (SWT ignores a move to the same place), so a real move
     * costs at most one more repaint, which finds the caret in place. The systems take StyledText's
     * move at once (GTK, Windows), so the list may hop to the text and back; macOS asks for the
     * place only when it shows the list.
     */
    private void onPaint(Event e) {
        if (composing()) {
            placeCaret();
        }
    }

    /** A click anywhere, or the widget losing the focus: a composition still going on ends, unsent. */
    private void onEnd(Event e) {
        endComposition();
    }

    /**
     * A press Neovim's mouse took ({@code NeovimMouse}), which no other display filter sees, so
     * {@link #onEnd} does not: a composition still going on ends, unsent. On the line the press
     * also closes the line, which ends it; in Normal mode in the text nothing else would, and the
     * composing text stayed at the old cursor while Neovim's moved to the click.
     */
    void endComposition() {
        if (filtered != null && composing()) {
            end();
        }
    }

    private void end() {
        boolean was = composing();
        // The Microsoft IME answers the cancel at once with an event of its own (start 0): the
        // filters must stay as they are until it has passed, or onWatch, finding nothing composed,
        // could switch them off for an insert Eclipse types and let the event replace the
        // document's first characters. Also when the end comes from a click or FocusOut.
        boolean wasSwitching = switching;
        switching = true;
        try {
            composition.end();
            showComposing();
            composingCaret.accept(false);
            if (was) {
                dropComposition();
            }
        } finally {
            switching = wasSwitching;
        }
        restoreCaret();
    }

    /**
     * Has the input method drop what it composes in the widget (the class comment, "Ending a composition").
     * Only with the filters on (or {@link CompositionLeftover}'s) and {@link #switching} set: Windows and macOS answer at once, with an event
     * that says "put nothing in place of the composing text", counted from where SWT holds it (Neovim's:
     * the document's start, or on macOS in Visual mode the selection). The filter takes it, and sends
     * nothing for it; the widget would delete the user's own characters there.
     */
    private void dropComposition() {
        if (PlatformUtil.isMac()) {
            discardMarkedText(widget);
        } else if (PlatformUtil.isWindows()) {
            cancelComposition(widget);
        } else {
            resetInputMethod(widget);
        }
    }

    /** Moves the editor's caret to the line's cursor, where the systems open the candidate list. */
    private void placeCaret() {
        Caret caret = widget.getCaret();
        Rectangle cell = cursorCell.get();
        if (caret == null || cell == null) {
            return;
        }
        // Where StyledText last put it, whenever it is not where this method put it last: StyledText
        // may move it during the line (a scroll, an incremental search moving the cursor), and the
        // place to go back to is its latest. A caret still at the last cell (a second composition,
        // the cursor moved on along the line) was not placed by StyledText: its place stays.
        if (caretMoved != caret || !caret.getLocation().equals(caretPlaced)) {
            caretBefore = caret.getLocation();
            caretMoved = caret;
        }
        caretPlaced = new Point(cell.x, cell.y);
        caret.setLocation(caretPlaced);
    }

    /**
     * Puts the editor's caret back where StyledText last placed it, decided from where the caret is
     * now: only the caret moved, and only while it is still where {@link #placeCaret} put it (if
     * StyledText placed it since, a scroll after the commit, its place is the current one). After a
     * composition in a float, the stand-in has made way for Eclipse's caret, which StyledText
     * places itself.
     */
    private void restoreCaret() {
        Caret caret = widget.getCaret();
        if (caretBefore != null && caret != null && caret == caretMoved && !caret.isDisposed()
                && caret.getLocation().equals(caretPlaced)) {
            caret.setLocation(caretBefore);
        }
        caretBefore = null;
        caretMoved = null;
        caretPlaced = null;
    }

    /** Draws the composing text in a box over the line's cursor, or hides the box when there is none. */
    private void showComposing() {
        String text = composition.composing();
        Rectangle cell = cursorCell.get();
        if (text.isEmpty() || cell == null) {
            if (box != null && !box.isDisposed()) {
                box.setVisible(false);
            }
            return;
        }
        if (box == null || box.isDisposed()) {
            box = new Canvas(widget, SWT.NO_FOCUS | SWT.NO_BACKGROUND);
            box.addListener(SWT.Paint, this::paintBox);
        }
        GC gc = new GC(widget);
        Point size;
        try {
            gc.setFont(widget.getFont());
            size = gc.textExtent(text);
        } finally {
            gc.dispose();
        }
        box.setBounds(cell.x, cell.y, size.x + 2, Math.max(size.y, cell.height));
        box.moveAbove(null);
        box.setVisible(true);
        box.redraw();
    }

    /**
     * Puts the composing text back over Neovim's windows, after they were stacked
     * ({@code FloatingWindows}). Why: under Wayland, SWT raises a control asked to lie above one
     * sibling over all of them, so a window drawn while the user composes would cover the text.
     * Elsewhere it is on top already.
     */
    void raise() {
        if (box != null && !box.isDisposed() && box.getVisible()) {
            box.moveAbove(null);
        }
    }

    /** The composing text, in the editor's colors and font, underlined as input methods mark it. */
    private void paintBox(Event e) {
        Rectangle area = box.getClientArea();
        e.gc.setBackground(widget.getBackground());
        e.gc.fillRectangle(area);
        e.gc.setForeground(widget.getForeground());
        e.gc.setFont(widget.getFont());
        String text = composition.composing();
        e.gc.drawString(text, 1, 0, true);
        int baseline = area.height - 1;
        e.gc.drawLine(1, baseline, area.width - 1, baseline);
    }

    /**
     * Linux: ends the input method's composition on {@code control} through GTK's
     * {@code gtk_im_context_reset}, as SWT itself does for a click in the text, by reflection on
     * SWT's internals (see the class comment). Does nothing, and logs at FINE, when they are not there.
     *
     * @return whether the calls were found and made
     */
    static boolean resetInputMethod(Control control) {
        try {
            java.lang.reflect.Method imHandle = Composite.class.getDeclaredMethod("imHandle");
            imHandle.setAccessible(true);
            long handle = (long) imHandle.invoke(control);
            if (handle != 0) {
                Class.forName("org.eclipse.swt.internal.gtk.GTK").getMethod("gtk_im_context_reset", long.class).invoke(null, handle);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOG.log(Level.FINE, "the input method's composition could not be ended (GTK's gtk_im_context_reset)", e);
            return false;
        }
    }

    /**
     * macOS: ends the input method's composition on {@code widget} through Cocoa's
     * {@code [[view inputContext] discardMarkedText]}, then SWT's own with an empty composing text,
     * {@code [view setMarkedText:@"" selectedRange:{0, 0}]} (the class comment says why), by
     * reflection on SWT's internal classes. SWT's {@code IME} ends its composition on an empty
     * text, after an {@code ImeComposition} event ({@code COMPOSITION_CHANGED}) that a filter must
     * take ({@link #dropComposition}); the view answers the call itself, so it sends no
     * key event and goes up no responder chain (an {@code insertText:} would, when another view has
     * the keyboard). Every class, method and selector is looked up before the first call: does
     * nothing, and logs at FINE, when one is not there, so that a later SWT never ends the input
     * method's composition and leaves SWT's.
     *
     * <p>The empty text is set only while SWT still holds the composition. Had an input method emptied it
     * as it was told to drop it, SWT would take one more empty text for a new composition: it asks where
     * that stands, the widget may answer with the user's selection, and the selected text would go.
     */
    static void discardMarkedText(StyledText widget) {
        try {
            Object view = Control.class.getField("view").get(widget);
            long id = view.getClass().getField("id").getLong(view);
            Class<?> os = Class.forName("org.eclipse.swt.internal.cocoa.OS");
            java.lang.reflect.Method selector = os.getMethod("sel_registerName", String.class);
            long inputContext = (long) selector.invoke(null, "inputContext");
            long discard = (long) selector.invoke(null, "discardMarkedText");
            long setMarked = (long) selector.invoke(null, "setMarkedText:selectedRange:");
            Class<?> nsString = Class.forName("org.eclipse.swt.internal.cocoa.NSString");
            Class<?> nsRange = Class.forName("org.eclipse.swt.internal.cocoa.NSRange");
            java.lang.reflect.Method send = os.getMethod("objc_msgSend", long.class, long.class);
            java.lang.reflect.Method sendText =
                    os.getMethod("objc_msgSend", long.class, long.class, long.class, nsRange);
            Object empty = nsString.getMethod("stringWith", String.class).invoke(null, "");
            long emptyId = nsString.getField("id").getLong(empty);
            Object atStart = nsRange.getConstructor().newInstance(); // {0, 0}
            long context = (long) send.invoke(null, id, inputContext);
            if (context != 0) {
                send.invoke(null, context, discard);
            }
            if (CompositionLeftover.placeHeld(widget)) {
                sendText.invoke(null, id, setMarked, emptyId, atStart);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOG.log(Level.FINE, "the input method's composition could not be ended (Cocoa's discardMarkedText)", e);
        }
    }

    /**
     * Win32's {@code CPS_CANCEL}, which SWT's {@code OS} does not define: {@code ImmNotifyIME} with
     * it throws the composition away, where {@code CPS_COMPLETE} would commit it.
     */
    private static final int CPS_CANCEL = 0x4;

    /**
     * Windows: throws away the input method's composition on {@code control}, through
     * {@code ImmNotifyIME(ImmGetContext(hwnd), NI_COMPOSITIONSTR, CPS_CANCEL, 0)}, by reflection on
     * SWT's internal {@code org.eclipse.swt.internal.win32.OS} (see the class comment). Cancel, not
     * complete: nothing composed may reach the line or the document. Answers whether SWT's calls
     * were found ({@code true} also when the window has no input context, and nothing was
     * cancelled); does nothing, logs at FINE and answers {@code false} when they are not there.
     */
    static boolean cancelComposition(Control control) {
        try {
            long hwnd = Control.class.getField("handle").getLong(control);
            Class<?> os = Class.forName("org.eclipse.swt.internal.win32.OS");
            int compositionString = os.getField("NI_COMPOSITIONSTR").getInt(null);
            java.lang.reflect.Method notify = os.getMethod("ImmNotifyIME", long.class, int.class, int.class, int.class);
            java.lang.reflect.Method release = os.getMethod("ImmReleaseContext", long.class, long.class);
            long context = (long) os.getMethod("ImmGetContext", long.class).invoke(null, hwnd);
            if (context != 0) {
                try {
                    notify.invoke(null, context, compositionString, CPS_CANCEL, 0);
                } finally {
                    release.invoke(null, hwnd, context);
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOG.log(Level.FINE, "the input method's composition could not be cancelled (Win32's ImmNotifyIME)", e);
            return false;
        }
    }
}
