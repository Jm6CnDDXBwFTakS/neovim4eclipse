// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.List;

/**
 * What an input method's composition does while it is Neovim's (on its command line, in Normal
 * mode, in an insert Neovim types; {@link #composesInNeovim}), as plain decisions:
 * {@code editor/LineInputMethod} feeds it SWT's events and acts on the answers. The name is from
 * the command line, where it began.
 *
 * <h2>The concept</h2>
 * An input method (Japanese, Chinese, Korean) lets a person compose a character from several keys:
 * {@code k}, {@code a} shows {@code か}, Space offers {@code 可}, Enter commits it. Until the commit
 * the text is the input method's, "composing"; it is shown where it will go (here: at Neovim's
 * cursor, on the line Neovim draws itself, ui2, or in the text), but goes nowhere yet. At the
 * commit it becomes text: here, sent to Neovim (pasted into its line, or typed as keys).
 *
 * <p>SWT reports a composition as {@code ImeComposition} events of the kind
 * {@code COMPOSITION_CHANGED}: the input method's whole text ({@code IME.getText()}) and how many of
 * its characters are committed ({@code IME.getCommitCount()}). After a commit, every system also
 * delivers the committed text as key presses: one per character, its {@code character} the
 * committed one (and on macOS its key code that of Enter, 13, measured with Kotoeri). The editor
 * would send those keys to Neovim too, and on macOS as Enter, running the line. So the committed
 * text is sent once, as text ({@link #changed}), and the key presses that repeat it are dropped
 * ({@link #dropKey}).
 *
 * <pre>
 *   changed("k", 0)     composing "k"        send nothing
 *   changed("か", 0)    composing "か"
 *   changed("可", 0)    composing "可"
 *   changed("可", 1)    composing ""         send "可"
 *   key '可'                                  dropped: already sent
 *   key 'x'                                   kept: an ordinary key
 * </pre>
 *
 * <p>Not thread-safe: the UI thread only.
 */
public final class LineComposition {

    /**
     * Whether a composition is Neovim's now, rather than the text widget's: everywhere but in an
     * insert Eclipse types. The text widget composes into the document, so only where Eclipse types
     * the text may it compose there. Everywhere else the keys are Neovim's, and so is the commit:
     * on an open command line; in Normal, Visual or Operator-pending mode, in the text as in a
     * plug-in's float; while Neovim waits for a command's character ({@code r}, {@code f},
     * {@code m}), which Neovim reports as Replace mode after {@code r}, and a commit is that
     * character; in an
     * insert Neovim types (Replace mode, a macro being recorded, a float's prompt); and in an insert
     * where Eclipse may not type yet, Neovim's text for its beginning or for a {@code Ctrl-W} still on
     * its way: a letter typed then goes to Neovim, and that text would replace a composed one. Composed into
     * the document there, the text would be Eclipse's alone: in Normal mode Neovim's buffer and undo
     * history took each composing step, and {@code u} brought them back as text. Not during an
     * insert Eclipse types, even with Neovim's cursor in a float (a mapping entered one on the same
     * buffer): Eclipse's text is ahead of Neovim's until Esc, so text sent to Neovim then could be
     * lost at that sync.
     *
     * @param lineOpen     a command line is open
     * @param waiting      Neovim waits for the character of a command ({@code r}, {@code f})
     * @param typing       Neovim is in Insert or Replace mode
     * @param eclipseTypes Eclipse types that insert, and may do so now
     */
    public static boolean composesInNeovim(boolean lineOpen, boolean waiting, boolean typing, boolean eclipseTypes) {
        return lineOpen || waiting || !typing || !eclipseTypes;
    }

    /**
     * Where Neovim's cursor is, and so where a composition of Neovim's is drawn and its commit goes:
     * on the open command line, in a plug-in's float, or in the text.
     *
     * @param line        on the command line
     * @param floatWindow the ID of the float it is in, -1 for none (always -1 on the line)
     * @param insert      in Insert or Replace mode there, so that a commit is text (never on the line)
     */
    public record Place(boolean line, int floatWindow, boolean insert) {

        /** In the text itself, in Normal mode. */
        public static final Place TEXT = new Place(false, -1, false);

        /** The command line if one is open (it takes the keys of a float it was opened from), else the float, else the text. */
        public static Place of(boolean lineOpen, int focusedFloat, boolean typing) {
            return lineOpen ? new Place(true, -1, false) : new Place(false, focusedFloat, typing);
        }

        /** Whether it is in the text itself, in any mode. */
        public boolean inText() {
            return !line && floatWindow == -1;
        }

        /**
         * Whether a composition for this place ends, unsent, now that Neovim's cursor is at {@code now}:
         * when this line or float is gone, or this insert is over. What was composed for it would otherwise be
         * a command in Normal mode, since a commit goes out as keys there. Example: {@code :abc}, か composed, and
         * {@code Ctrl-C} closes the line: か goes with it. And {@code R}, か composed, and a plug-in ends the
         * insert ({@code stopinsert} in a timer): Return must not commit か any more.
         *
         * <p>Not when a line, a float or an insert opens: the first keys after {@code :} are often composed before
         * Neovim has reported its line, and they are meant for it.
         */
        public boolean goneAt(Place now) {
            if (now.line) {
                return false;
            }
            boolean moved = line || floatWindow != now.floatWindow;
            return !inText() && moved || insert && !now.insert;
        }
    }

    /**
     * Whether a commit is the composition's end, sent nowhere: one Windows makes as the focus
     * leaves. SWT commits a composition then ({@code CPS_COMPLETE} in its Win32
     * {@code IME.WM_KILLFOCUS}, before the widget's {@code FocusOut}), when Windows has already
     * moved the focus; macOS ends it without a commit, and so does Linux, unless the input method is
     * set to commit then (its user's choice, so that text is sent). Sent, it was Neovim's input like
     * any other: {@code r}, composing {@code か}, then Alt+Tab replaced the character, and on the line
     * {@code :abc} became {@code :abcか}. Dropped, leaving Eclipse ends a composition unsent, as a
     * click does.
     *
     * @param committed how many characters the input method committed (0: none, still composing)
     * @param windows   running on Windows
     * @param focused   the text widget still has the focus
     */
    public static boolean commitIsAnEnd(int committed, boolean windows, boolean focused) {
        return committed > 0 && windows && !focused;
    }

    /**
     * Committed text as the keys that type it into Neovim one by one: {@code <} is escaped, so that text can never
     * be read as key notation. For the text in Normal mode, where it is commands, and for {@code q:} and the pages on
     * macOS, in an insert too. (An insert in the text gets a word in one piece, so that it cannot end inside the word:
     * {@code NeovimEditorController.commitComposition}.) Example:
     * {@code "a<Esc>"} is {@code ["a", "<lt>", "E", "s", "c", ">"]}.
     */
    public static List<String> asKeys(String text) {
        return text.codePoints().mapToObj(c -> NvimKeys.escapeLiteral(Character.toString(c))).toList();
    }

    private String composing = "";
    /** Committed text whose key presses have not all come yet; they are dropped as they do. */
    private String unechoed = "";
    /** What was composed for a place that is gone, while the input method may still commit it ({@link #abandon}). */
    private String abandoned = "";

    /**
     * A change of the composition: the input method's {@code text}, of which the first
     * {@code committed} characters are committed now (0 while still composing).
     *
     * @return the text to send to Neovim now, {@code ""} for none: nothing committed, or only
     *         {@link #isLateCommit late}
     */
    public String changed(String text, int committed) {
        String all = text == null ? "" : text;
        boolean late = isLateCommit(all, committed);
        int count = Math.max(0, Math.min(committed, all.length()));
        String sent = all.substring(0, count);
        composing = all.substring(count);
        unechoed = sent; // a new commit replaces the echo still expected of an earlier one
        if (!all.isEmpty()) {
            abandoned = ""; // it came, or the user composes something new
        }
        return late ? "" : sent;
    }

    /**
     * The line, float or insert that {@code word} is composed for is gone, and the input method has been told to
     * drop it. Some commit it instead, as Korean ones do, so that nothing typed is lost. On Linux that
     * comes later, since the input method runs in a process of its own: the word would go to whatever has the
     * keys by then, and in Normal mode it is commands. Example: {@code dd} composed in an insert (an input
     * method for Latin letters), and a plug-in ends the insert: {@code dd} deleted a line.
     *
     * <p>Not for a click or the focus leaving: an input method set to commit then does what its user chose.
     */
    public void abandon(String word) {
        abandoned = word == null ? "" : word;
    }

    /**
     * Whether a change is only the late commit of the {@link #abandon abandoned} word: that whole word, at once,
     * with nothing composed since. The user's own commit always has a composing step before it, but for a
     * plain letter: that one is taken for it once, if just this letter had been composed.
     */
    public boolean isLateCommit(String text, int committed) {
        return !abandoned.isEmpty() && abandoned.equals(text) && committed >= text.length();
    }

    /**
     * A key press while a commit's echo may still come: whether to drop it, because it repeats a committed
     * character already sent. Any other key ends the expectation: the echo, if it was to come, is
     * past. Example: after {@code "可"} was sent, {@code '可'} is dropped, then {@code 'x'} is kept.
     */
    public boolean dropKey(char character) {
        if (!unechoed.isEmpty() && unechoed.charAt(0) == character) {
            unechoed = unechoed.substring(1);
            return true;
        }
        unechoed = "";
        return false;
    }

    /** The text being composed now, not committed: drawn at the line's cursor; {@code ""} for none. */
    public String composing() {
        return composing;
    }

    /**
     * Whether key presses that repeat a commit are still to come ({@link #dropKey}). Example: after
     * {@code "i"} was committed in Normal mode, Neovim's insert can begin before the press of
     * {@code i} arrives; it must still be dropped, or Eclipse would type a second {@code i}.
     */
    public boolean expectsEcho() {
        return !unechoed.isEmpty();
    }

    /** No key press repeats the last commit any more: the next one is the user's own, whatever it is. */
    public void forgetEcho() {
        unechoed = "";
    }

    /**
     * The composition is over without a commit (the line closed, a click, the focus left): nothing
     * is sent. The echo of a commit already sent is not part of it: its key presses still come, and
     * are still dropped.
     */
    public void end() {
        composing = "";
    }
}
