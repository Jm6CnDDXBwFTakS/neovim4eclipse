// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Works out what must be re-typed into Neovim when Eclipse hands an insert it typed to Neovim, at
 * Esc or at a {@code Ctrl} key Neovim handles (a <em>sync point</em>), so that Neovim's own insert
 * knows the text that was typed: {@code .} and {@code ".p} repeat it, and a count repeats it
 * ({@code 3ihi<Esc>} gives {@code hihihi}).
 *
 * <p><b>Why:</b> in insert mode Eclipse types (so content assist and IME keep working) and Neovim
 * only learns the result afterward. Neovim's redo buffer would then hold just {@code A} with no
 * text, and {@code .} would repeat an empty insert. So if the typing amounts to one plain insertion
 * at the place of the first change, that text is typed into Neovim's insert mode (which is still in
 * the state it was in when the insert began) before the key.
 *
 * <p>Anything that is not such an insertion (text deleted before the insertion point, edits in two
 * places, very large pastes) yields no {@link Plan}, and the caller only pushes the document, which
 * keeps the text correct but leaves {@code .} and the count without the typed text.
 *
 * <p>Pure Java so it is unit tested without Eclipse or Neovim.
 */
public final class InsertReplay {

    /** Longer insertions (big pastes) are not replayed. */
    public static final int MAX_REPLAY_CHARS = 1000;

    /**
     * Characters per {@code nvim_feedkeys} call. Small, so that each piece is processed before the
     * next is sent (the replay waits after each), as when {@code nvim_input} was used, whose input
     * buffer is limited.
     */
    static final int CHUNK_CHARS = 80;

    /**
     * How a typed line break is re-typed: Enter, then {@code 0 Ctrl-D} ({@code :help i_0_CTRL-D}),
     * which deletes all the indent Neovim gave the new line. The indent Eclipse typed follows as
     * part of the text. Raw characters for {@code nvim_feedkeys}: {@code \r} is Enter,
     * {@code \\u0004} is {@code Ctrl-D}.
     *
     * <p><b>Why:</b> Neovim records the re-typed keys for a count and {@code .}, and each copy
     * types them again with Neovim's own indent options. An Enter alone kept Neovim's
     * {@code 'autoindent'} (or {@code 'cindent'}, {@code 'indentexpr'}), and Eclipse's indent, typed
     * after it, came on top: each copy was indented further. Example: {@code 3A}, Enter (Eclipse
     * indents 4) and {@code bar} after {@code "    foo"} gave copies at 8 and then 12 columns.
     * With {@code 0 Ctrl-D} every copy has exactly the indent Eclipse typed: three lines
     * {@code "    bar"}. The first insert's lines are the document's in any case (the push).
     */
    public static final String ENTER = "\r0\u0004";

    /**
     * What to re-type.
     *
     * @param textChunks     the typed text as raw characters for {@code nvim_feedkeys}, in pieces
     *                       to send one by one
     * @param baseLine1Based where the insertion started in Neovim's buffer: 1-based line
     * @param baseCol0Based  ... and 0-based UTF-8 byte column
     * @param backOver       the typed text after the caret, on the caret's line, which Neovim's
     *                       cursor moves back over, inside the insert, once the text is re-typed;
     *                       {@code ""} for none ({@link InsertReplay#backOver} says when and why)
     */
    public record Plan(List<String> textChunks, int baseLine1Based, int baseCol0Based, String backOver) {

        /**
         * The text in one piece, for an insert that is over ({@code core/lua/dot_repeat.lua}). {@code ""} with text to
         * move {@link #backOver}: the cursor would be in the middle of the text, which {@code .} cannot
         * repeat.
         */
        public String keys() {
            return backOver.isEmpty() ? String.join("", textChunks) : "";
        }

        /** A plan whose cursor stays at the end of the re-typed text. */
        public Plan(List<String> textChunks, int baseLine1Based, int baseCol0Based) {
            this(textChunks, baseLine1Based, baseCol0Based, "");
        }

        /**
         * The same plan, its lines moved down by {@code lines}: for a plan made from a window of the
         * document that starts at 0-based line {@code lines} ({@code editor/InsertTracker}). Columns
         * stay, since such a window starts at a line start.
         */
        public Plan withLineOffset(int lines) {
            return new Plan(textChunks, baseLine1Based + lines, baseCol0Based, backOver);
        }

        /**
         * The same text, typed as a new line after the end of line {@code line1Based} (at byte
         * column {@code byteCol0Based}, that line's end): an {@link InsertReplay#ENTER} first, then
         * the text, as Vim's {@code A}, Enter and the text.
         *
         * <p>Why: for text typed on the empty line Eclipse shows after a file's final newline,
         * which Neovim does not have ({@code sync/FinalNewlines.neovimLineCount}). Neovim has no
         * place to type it at, so the replay failed: {@code .} missed the text, and the cursor
         * stayed off it. Example: {@code z} typed on that line of {@code "alpha\nbeta\n"} is
         * replayed as Enter and {@code z} after the {@code a} of {@code beta}.
         *
         * <p>A line break the text ends with is left out: it takes the place of the final newline
         * the text was typed after, which Neovim keeps as {@code 'eol'}, not as a line. Example:
         * {@code z} and Enter typed there make {@code "alpha\nbeta\nz\n"}, Neovim's lines
         * {@code alpha}, {@code beta}, {@code z}; Enter, {@code z} and Enter would add an empty
         * fourth line, which {@code .} would then repeat too. {@link #backOver} stays: it is text
         * after the caret on the caret's line, which comes after any line break the text has.
         */
        public Plan typedOnANewLineAfter(int line1Based, int byteCol0Based) {
            List<String> chunks = new ArrayList<>(textChunks.size() + 1);
            chunks.add(ENTER); // as toTextChunks writes a line break
            chunks.addAll(textChunks);
            String last = chunks.get(chunks.size() - 1);
            if (chunks.size() > 1 && last.endsWith(ENTER)) {
                String rest = last.substring(0, last.length() - ENTER.length());
                if (rest.isEmpty()) {
                    chunks.remove(chunks.size() - 1);
                } else {
                    chunks.set(chunks.size() - 1, rest);
                }
            }
            return new Plan(List.copyOf(chunks), line1Based, byteCol0Based, backOver);
        }
    }

    /**
     * What a <em>sync point</em> hands to Neovim: Esc, or a {@code Ctrl} key Neovim handles in the
     * middle of an insert Eclipse types (docs/design/INSERT_CTRL_KEYS.md, section 2). The typed text
     * is re-typed, Neovim's cursor goes to the caret, and then the key is Neovim's to handle.
     *
     * <p>Example: Eclipse typed {@code foo bar} and the user presses {@code Ctrl+W}. {@code typed}
     * re-types {@code foo bar} into Neovim's still-open insert, the cursor goes after {@code bar},
     * and then Neovim's own {@code <C-w>} deletes {@code bar} exactly as Vim does. With Esc after
     * {@code 3ihi}, Neovim's own Esc then inserts the two more {@code hi} the count asks for, and
     * puts its cursor one character left, as Vim does.
     *
     * @param typed           what to re-type, or {@code null} when nothing was typed since the insert
     *                        began (or since the last sync point), or it is not one plain insertion:
     *                        then only the document is pushed
     * @param caretLine1Based the caret: 1-based line
     * @param caretCol0Based  ... and 0-based UTF-8 byte column
     * @param documentLines   the document's number of lines, which decides how Eclipse takes the
     *                        typing back after the key ({@link ChangedLines#comparesWhole}); 0 when
     *                        not known (then as for a short document)
     */
    public record SyncPoint(Plan typed, int caretLine1Based, int caretCol0Based, int documentLines) {

        /** A sync point in a document of unknown length. */
        public SyncPoint(Plan typed, int caretLine1Based, int caretCol0Based) {
            this(typed, caretLine1Based, caretCol0Based, 0);
        }
    }

    private InsertReplay() {
    }

    /**
     * Whether a document change right now is the user typing in a plain Eclipse-driven insert, the
     * only kind whose text is re-typed into Neovim at a sync point ({@link #syncPoint}). Excluded,
     * and why:
     * <ul>
     *   <li>the editor is closed, or in Eclipse mode ({@code editorActive} false): no Vim insert;</li>
     *   <li>the change is Neovim's own, being applied to the document ({@code applyingNeovimChange}):
     *       Neovim already has it;</li>
     *   <li>any mode but insert ({@code "i"}, {@code "ic"}, {@code "ix"}). Replace mode
     *       ({@code "R"}) too: Neovim types it, so it has the text;</li>
     *   <li>a Neovim-driven insert (after a block selection, while recording): Neovim already sees
     *       every key, a replay would type the text twice.</li>
     * </ul>
     *
     * @param mode Neovim's current mode; {@code null} if not known yet
     */
    public static boolean tracksChange(boolean editorActive, boolean applyingNeovimChange, String mode,
            boolean neovimDrivenInsert) {
        return editorActive && !applyingNeovimChange && mode != null && mode.startsWith("i") && !neovimDrivenInsert;
    }

    /**
     * The sync point for Esc or a {@code Ctrl} key Neovim handles while Eclipse types (see
     * {@link SyncPoint}).
     *
     * @param before     document text when the first change since the insert began (or since the last
     *                   sync point) happened; {@code null} if nothing changed since
     * @param after      document text now
     * @param baseOffset offset of that first change in {@code before}
     * @param caretAfter caret offset in {@code after}
     */
    public static SyncPoint syncPoint(String before, String after, int baseOffset, int caretAfter) {
        Plan typed = before == null ? null : plan(before, after, baseOffset, caretAfter);
        int[] caret = lineAndByteCol(after, caretAfter);
        return new SyncPoint(typed, caret[0], caret[1]);
    }

    /** What to re-type, or {@code null} if the edit is not one plain insertion that can be typed. */
    private static Plan plan(String before, String after, int baseOffset, int caretAfter) {
        String typed = insertedText(before, after, baseOffset);
        if (typed == null || typed.length() > MAX_REPLAY_CHARS) {
            return null;
        }
        List<String> chunks = toTextChunks(typed);
        if (chunks.isEmpty()) {
            return null;
        }
        int[] base = lineAndByteCol(before, baseOffset);
        return new Plan(chunks, base[0], base[1], backOver(after, baseOffset, baseOffset + typed.length(), caretAfter));
    }

    /**
     * The typed text after the caret that Neovim's cursor moves back over, inside the insert, once
     * the text is re-typed (with {@code <C-g>U<Left>}, {@code :help i_CTRL-G_U}); {@code ""} when the
     * caret is not inside the typed text's last line.
     *
     * <p><b>Why, and why this way:</b> to match mini.pairs (mini.nvim's {@code mini.pairs}) as
     * closely as is reasonable. Eclipse closes a bracket as mini.pairs does: typing {@code (} gives
     * {@code ()}, the caret between them. mini.pairs moves Neovim's cursor back over the {@code )}
     * with {@code <C-g>U<Left>}, a move that stays inside the insert: so Neovim's insert holds
     * {@code hi()} and the move, a count repeats both, and {@code .} repeats them again. Re-typing
     * Eclipse's text and then the same move gives Neovim the same insert. Example: {@code 3i}, then
     * {@code hi(} typed in Eclipse (which adds the {@code )}), then Esc: {@code hi(hi(hi()))}, the
     * cursor on the last {@code (}, as with mini.pairs in a terminal Neovim.
     *
     * <p>Where it stops matching: a caret on another line than the typed text's end (Java's
     * <code>{</code>, Enter, and the <code>}</code> Eclipse put on the line after) gets no move:
     * Neovim's cursor is put on the caret, and a count's copies go there. mini.pairs leaves the
     * insert there ({@code <C-o>O}), which drops the count. Arrow keys that moved the caret back
     * inside the typed text's last line become this move too: Neovim never sees Eclipse's arrows,
     * while Vim's own {@code <Left>} would start a new insert and drop the count. A caret moved out
     * of the typed text on its own line (Home, End, a click) gets no move either: the copies go at
     * the caret, where Vim would drop the count. Example: {@code 3i}, {@code hi}, Home, Esc puts
     * {@code hihi} at the start of the line.
     *
     * @param after     document text now
     * @param typedFrom offset in {@code after} where the typed text starts
     * @param typedTo   offset in {@code after} where it ends
     * @param caret     caret offset in {@code after}
     */
    static String backOver(String after, int typedFrom, int typedTo, int caret) {
        if (caret < typedFrom || caret >= typedTo) {
            return "";
        }
        String over = after.substring(caret, typedTo);
        return over.indexOf('\n') >= 0 || over.indexOf('\r') >= 0 ? "" : over;
    }

    /**
     * The text inserted at {@code base}, if {@code after} is exactly {@code before} with one
     * non-empty insertion at that offset; otherwise {@code null}. Typing and then deleting again
     * (backspace) is fine: only the net result matters.
     */
    static String insertedText(String before, String after, int base) {
        if (before == null || after == null || base < 0 || base > before.length()) {
            return null;
        }
        int delta = after.length() - before.length();
        if (delta <= 0) {
            return null;
        }
        if (!after.startsWith(before.substring(0, base)) || !after.endsWith(before.substring(base))) {
            return null;
        }
        return after.substring(base, base + delta);
    }

    /**
     * Converts typed text to what {@code nvim_feedkeys} types, in chunks: the characters themselves,
     * since feedkeys takes raw text, not key notation ({@code <Esc>} in the text stays five
     * characters). Line breaks of any style become one {@link #ENTER}, the Enter key and then
     * {@code 0 Ctrl-D}, which deletes Neovim's own indent of the new line, so that the indent Eclipse
     * typed is the line's (and a count's copies' and {@code .}'s). Tabs stay; other control
     * characters are dropped, since typed they would be insert-mode commands ({@code \u0017} is
     * {@code Ctrl-W}). An {@link #ENTER} is never split between two chunks.
     */
    static List<String> toTextChunks(String text) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        List<String> chunks = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        int sourceChars = 0;
        int i = 0;
        while (i < normalized.length()) {
            int cp = normalized.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\n') {
                chunk.append(ENTER);
            } else if (cp == '\t') {
                chunk.append('\t');
            } else if (cp < 0x20 || cp == 0x7F) {
                continue; // other control characters cannot be typed meaningfully
            } else {
                chunk.appendCodePoint(cp);
            }
            if (++sourceChars >= CHUNK_CHARS) {
                chunks.add(chunk.toString());
                chunk.setLength(0);
                sourceChars = 0;
            }
        }
        if (chunk.length() > 0) {
            chunks.add(chunk.toString());
        }
        return chunks;
    }

    /**
     * Neovim position of an offset: 1-based line and 0-based UTF-8 byte column.
     * Accepts {@code \n}, {@code \r\n} and {@code \r} line breaks.
     */
    static int[] lineAndByteCol(String text, int offset) {
        int end = Math.max(0, Math.min(offset, text.length()));
        int line = 1;
        int lineStart = 0;
        int i = 0;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                if (i + 1 < end) {
                    line++;
                    lineStart = i + 2;
                }
                i += 2;
            } else if (c == '\n' || c == '\r') {
                line++;
                lineStart = i + 1;
                i++;
            } else {
                i++;
            }
        }
        lineStart = Math.min(lineStart, end);
        return new int[] { line, Utf8Columns.charToByteIndex(text.substring(lineStart, end), end - lineStart) };
    }
}
