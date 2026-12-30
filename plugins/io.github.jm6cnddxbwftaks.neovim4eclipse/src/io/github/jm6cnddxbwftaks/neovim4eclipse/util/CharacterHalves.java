// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * Joins a character that arrives as two key presses into the one key Neovim must get.
 *
 * <p><b>Why two.</b> Java, and so SWT, writes text in UTF-16, where a character above {@code U+FFFF} is two
 * {@code char}s, a high and a low <em>surrogate</em>: the emoji 😀 ({@code U+1F600}) is {@code D83D DE00}, and so
 * are some Chinese and Japanese characters (𠮷, {@code U+20BB7}). A key event has room for one {@code char}, so
 * SWT sends such a character as two key presses. Neovim's text is UTF-8, which has no form for half a character:
 * each half sent alone became a {@code ?}. After {@code r} the first {@code ?} replaced the character under the
 * cursor, and the second opened a search.
 *
 * <p><b>How.</b> The first half is held until the second comes, and both go as one key. What is held never reaches
 * Neovim alone: any other key given here drops it ({@link #whole}, {@link #forget}), and a new first half replaces
 * it. So a change of the focus in between needs nothing of its own: the next character starts with its own first half.
 * A key sent past this class (Tab, a bound {@code Ctrl} key) leaves it waiting, which harms nothing: SWT sends the two
 * halves one right after the other.
 *
 * <p>One object per place keys come in: {@code core/KeyRouter} (the editor), {@code editor/NeovimWindowPanel}
 * ({@code q:}) and {@code editor/WindowPane} (a page). Pure and not thread-safe: the UI thread only.
 */
public final class CharacterHalves {

    /** The key whose second half is still to come, with what goes before it ({@code <C-x>}), or "". */
    private String first = "";

    /** Whether {@code key} ends with the first half of a character. Example: {@code "\uD83D"}, of 😀; {@code "<C-x>\uD83D"} too. */
    public static boolean isFirstHalf(String key) {
        return !key.isEmpty() && Character.isHighSurrogate(key.charAt(key.length() - 1));
    }

    /** Whether {@code key} is the second half of a character. Example: {@code "\uDE00"}, of 😀. */
    public static boolean isSecondHalf(String key) {
        return key.length() == 1 && Character.isLowSurrogate(key.charAt(0));
    }

    /** Whether a first half waits for its second. */
    public boolean isHolding() {
        return !first.isEmpty();
    }

    /** Drops a first half that waits: another key came, and its character never will. */
    public void forget() {
        first = "";
    }

    /**
     * The key to send for a key press in a canvas of Neovim's ({@code q:}, a page), where every key is Neovim's
     * ({@link KeyMapping#toNeovimKey(int, int, char)}, {@link #whole}); {@code null} for none. None for Tab, which
     * the canvas sends itself, as it also comes as a traversal; but half a character that comes with Tab's key code
     * is text: on macOS the first key press of an input method's text has the code of the key that chose it.
     * A key press that is no key for Neovim (Shift alone) leaves a first half waiting.
     */
    public String canvasKey(int keyCode, int stateMask, char character) {
        if (keyCode == KeyMapping.SWT_TAB && !Character.isSurrogate(character)) {
            forget();
            return null;
        }
        String key = KeyMapping.toNeovimKey(keyCode, stateMask, character);
        return key == null ? null : whole(key);
    }

    /**
     * The key to send now that {@code key} (Neovim notation) was pressed, or {@code null} for none: {@code key} is a
     * first half, which waits, or a second half without its first, which is no character. Example: {@code "\uD83D"}
     * gives {@code null}, then {@code "\uDE00"} gives {@code "😀"}; {@code "x"} gives {@code "x"}.
     */
    public String whole(String key) {
        String before = first;
        first = "";
        if (isSecondHalf(key)) {
            return before.isEmpty() ? null : before + key;
        }
        if (isFirstHalf(key)) {
            first = key;
            return null;
        }
        return key;
    }
}
