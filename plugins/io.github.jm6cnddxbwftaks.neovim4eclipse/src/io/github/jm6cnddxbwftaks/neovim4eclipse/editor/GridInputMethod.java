// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Caret;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.IME;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * An input method (Japanese, Chinese, Korean) in a window of Neovim's that has the keyboard itself, a
 * {@link GridCanvas}: the command-line window and the page editors ({@code :help}, {@code :messages}).
 * What it commits is typed into Neovim. On macOS what is still composed is shown at Neovim's cursor.
 *
 * <h2>Why macOS needs this</h2>
 * On Linux and Windows the system keeps the keys of a composition from the program. On macOS SWT does, and
 * only for a canvas with an {@link IME} object: without one, SWT 3.128 sends each key as well, once the
 * input method is done with it ({@code Composite.keyDown}, {@code Canvas.imeInComposition}). Example:
 * {@code q:}, {@code i}, Japanese, {@code ka} and Enter to keep か ran the line. The object is made on macOS
 * alone: on Windows it would turn off the small window in which the system shows the composing text.
 *
 * <p>The commit is taken from that object, and the key presses that repeat it are dropped, as on the
 * {@code :} line ({@link LineComposition}). They cannot stand for it: SWT gives the first one the key that
 * ended the composition, so か kept with Enter has Enter's key code, and {@code KeyMapping} reads
 * {@code <CR>}. Text an input method inserts without composing it (Chinese {@code ……} for one key) does come
 * as key presses alone, one a character, and SWT sends no more of them after one that is refused:
 * {@link #handled}.
 *
 * <h2>What is composed</h2>
 * Drawn over Neovim's cursor ({@link ComposingBox}), as in a text editor: Neovim has none of it yet. macOS
 * opens the list of candidates under the canvas's {@link Caret} (SWT's {@code IME.firstRectForCharacterRange}),
 * and in the screen's corner without one. So the canvas has a caret, never visible, since Neovim's own cursor
 * is drawn with the cells; it is put at that cursor while something is composed. Both follow the cursor at
 * each step of the composition, each repaint, and each time Neovim's floats are drawn (which need not
 * repaint what lies under them). Example: Korean 한글 on a page's {@code :} line. The key that begins ㄱ
 * also commits 한, before Neovim has moved its cursor behind it.
 *
 * <h2>Ending a composition</h2>
 * While SWT holds a composition it keeps every key from the canvas that types no text, Esc and Enter among
 * them, and on macOS neither a click nor the focus leaving ends one. So both do here, a click anywhere in
 * Eclipse (a float over the canvas takes it without the focus), and nothing is sent, as on the {@code :} line ({@link LineInputMethod}, "Ending a composition").
 * So does Neovim closing the line, float or insert it is composed for ({@link LineComposition.Place#goneAt}):
 * the text would be commands in Normal mode. Example: {@code q:}, {@code i}, Pinyin {@code dd}, and a plug-in's timer
 * ends the insert: Enter then deleted a line. Neovim's reports end it, and a commit that comes before them is
 * dropped, since where Neovim is now is asked again for each.
 *
 * <p>UI thread only.
 */
final class GridInputMethod {

    private final Canvas canvas;
    private final Canvas host;
    private final Supplier<Rectangle> cursorCell;
    private final Supplier<LineComposition.Place> now;
    private final IME ime;
    private final Caret caret;
    private final ComposingBox box;
    private final Consumer<String> type;
    private final LineComposition composition = new LineComposition();
    /** The first half of a character SWT presses as two keys, until the second comes; 0 for none. */
    private char firstHalf;
    /** Where what is composed belongs: Neovim's cursor as it began, then as Neovim opened a line or an insert for it. */
    private LineComposition.Place place = LineComposition.Place.TEXT;

    private GridInputMethod(Canvas canvas, Canvas host, Supplier<Rectangle> cursorCell, Supplier<LineComposition.Place> now,
            Consumer<String> type) {
        this.canvas = canvas;
        this.host = host;
        this.cursorCell = cursorCell;
        this.now = now;
        this.type = type;
        this.box = new ComposingBox(host);
        this.caret = new Caret(canvas, SWT.NONE);
        caret.setVisible(false);
        canvas.setCaret(caret); // the canvas's from now on, as the IME below: it disposes them with itself
        this.ime = new IME(canvas, SWT.NONE); // the canvas keeps it, and disposes it with itself
        ime.addListener(SWT.ImeComposition, this::onIme);
        canvas.addListener(SWT.KeyDown, this::onKey);
        canvas.addListener(SWT.FocusOut, e -> end());
        Display display = canvas.getDisplay();
        Listener click = e -> end();
        display.addFilter(SWT.MouseDown, click);
        Listener paint = e -> toTheCursor();
        host.addListener(SWT.Paint, paint); // it scrolled, was resized, or Neovim's windows on it moved
        if (canvas != host) {
            canvas.addListener(SWT.Paint, paint); // Neovim's cursor moved in it
        }
        canvas.addListener(SWT.Dispose, e -> {
            display.removeFilter(SWT.MouseDown, click);
            if (!host.isDisposed()) {
                host.removeListener(SWT.Paint, paint);
            }
            end(); // the input method is told, too, while the canvas is still there
            box.dispose();
        });
    }

    /**
     * Gives {@code canvas}, which takes the keyboard, what its system needs for an input method. Called before
     * the owner adds its own key listener: a key press dropped here must not reach that one.
     *
     * @param host       what Neovim's windows are drawn over: the page's canvas itself, or the editor or page the
     *                   command-line window lies on; the composing text is drawn over all of it
     * @param cursorCell the cell of Neovim's cursor, in the host's coordinates; {@code null} while not known
     * @param now        where Neovim's cursor is, and whether in an insert, as last reported; read at each check
     * @param type types one key into Neovim (Neovim notation), as the owner does for a key press
     * @return to run at each report of Neovim's that may have moved its cursor or ended a line or an insert:
     *         its floats were drawn ({@link FloatingWindows#afterShow}), its mode changed, a line opened or closed
     */
    static Runnable install(Canvas canvas, Canvas host, Supplier<Rectangle> cursorCell, Supplier<LineComposition.Place> now,
            Consumer<String> type) {
        return PlatformUtil.isMac() ? new GridInputMethod(canvas, host, cursorCell, now, type)::follow : () -> { };
    }

    /**
     * The owner has dealt with {@code e}: nothing else is to. On macOS a character is still not refused
     * ({@code doit}): SWT hands over a text of several, {@code ……}, one key press each, and leaves out the
     * rest after a refused one ({@code Control.insertText}). Nothing else would take it there.
     */
    static void handled(KeyEvent e) {
        e.doit = PlatformUtil.isMac() && !Character.isISOControl(e.character)
                && (e.stateMask & (SWT.COMMAND | SWT.CTRL)) == 0;
    }

    /**
     * The composition changed: what is committed of it is typed. Or a question of SWT's, which macOS asks also
     * with nothing composed (<em>Look Up</em>): no text is selected, and no character is under the pointer.
     * Without an answer to the first, SWT throws.
     */
    private void onIme(Event e) {
        switch (e.detail) {
            case SWT.COMPOSITION_SELECTION -> {
                e.start = 0;
                e.end = 0;
                e.text = "";
            }
            case SWT.COMPOSITION_OFFSET -> {
                e.index = -1; // with count 0, SWT's "none"
                e.count = 0;
            }
            case SWT.COMPOSITION_CHANGED -> {
                LineComposition.Place current = now.get();
                boolean gone = !composition.composing().isEmpty() && place.goneAt(current);
                if (!gone) {
                    place = current; // of a word that goes on after its line closed, the report ends the rest
                }
                String committed = composition.changed(ime.getText(), ime.getCommitCount());
                if (!committed.isEmpty()) {
                    // Its key presses come at once, before SWT goes on, or never (a candidate picked with the
                    // mouse): a later one is the user's own.
                    canvas.getDisplay().asyncExec(() -> composition.forgetEcho());
                }
                if (!gone) {
                    LineComposition.asKeys(committed).forEach(type);
                }
                Rectangle cell = cursorCell.get();
                placeCaret(cell);
                box.show(composition.composing(), cell);
            }
            default -> {
                // another kind: nothing to say
            }
        }
    }

    private void onKey(Event e) {
        if (composition.dropKey(e.character)) {
            e.type = SWT.None; // SWT then calls no listener after this one; not refused, or the next would not come
        } else if (Character.isHighSurrogate(e.character)) {
            firstHalf = e.character; // of an emoji inserted without composing it: alone it is no character
            e.type = SWT.None;
            return;
        } else if (firstHalf != 0 && Character.isLowSurrogate(e.character)) {
            type.accept(new String(new char[] { firstHalf, e.character }));
            e.type = SWT.None;
        }
        firstHalf = 0;
    }

    private void end() {
        if (!canvas.isDisposed() && CompositionLeftover.placeHeld(canvas)) {
            LineInputMethod.discardMarkedText(canvas);
        }
        composition.end();
        box.hide();
    }

    /** Neovim's cursor may be elsewhere now: what is composed goes there, or ends if what it was for is gone. */
    private void follow() {
        if (composition.composing().isEmpty() || canvas.isDisposed()) {
            return;
        }
        LineComposition.Place current = now.get();
        if (place.goneAt(current)) {
            end();
        } else {
            place = current;
            toTheCursor();
        }
    }

    private void toTheCursor() {
        if (!composition.composing().isEmpty() && !canvas.isDisposed()) {
            Rectangle cell = cursorCell.get();
            placeCaret(cell);
            box.moveTo(cell);
        }
    }

    /** Puts the caret on {@code cell} of the host, where macOS opens the list; one already there is not moved. */
    private void placeCaret(Rectangle cell) {
        if (cell != null) {
            caret.setBounds(canvas.getDisplay().map(host, canvas, cell));
        }
    }
}
