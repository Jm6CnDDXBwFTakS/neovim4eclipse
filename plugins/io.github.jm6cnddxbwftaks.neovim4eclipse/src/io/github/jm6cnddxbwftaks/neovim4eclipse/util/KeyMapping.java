// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * Translates SWT key events into Neovim key notation for {@code nvim_input}
 * (for example {@code <C-w>}, {@code <Esc>}, {@code <lt>}).
 *
 * <p>This class is the <strong>single source of truth</strong> for key translation. It takes
 * plain integers so it can be unit tested without SWT; the numeric constants below mirror
 * {@code org.eclipse.swt.SWT.*}. SWT constants are compile-time public API and never change,
 * and {@code KeyInterceptor} logs a warning at class-load time if any of them ever diverge.
 */
public final class KeyMapping {

    // ---- Mirrors of SWT constants (see class comment) ----
    public static final int SWT_ALT = 1 << 16;
    public static final int SWT_SHIFT = 1 << 17;
    public static final int SWT_CTRL = 1 << 18;
    public static final int SWT_COMMAND = 1 << 22;

    public static final int SWT_BS = 8;
    public static final int SWT_TAB = 9;
    public static final int SWT_LF = 10;
    public static final int SWT_CR = 13;
    public static final int SWT_ESC = 27;
    public static final int SWT_DEL = 0x7F;

    /** SWT's marker bit for non-character key codes. */
    private static final int KEYCODE_BIT = 1 << 24;
    public static final int SWT_ARROW_UP = KEYCODE_BIT + 1;
    public static final int SWT_ARROW_DOWN = KEYCODE_BIT + 2;
    public static final int SWT_ARROW_LEFT = KEYCODE_BIT + 3;
    public static final int SWT_ARROW_RIGHT = KEYCODE_BIT + 4;
    public static final int SWT_PAGE_UP = KEYCODE_BIT + 5;
    public static final int SWT_PAGE_DOWN = KEYCODE_BIT + 6;
    public static final int SWT_HOME = KEYCODE_BIT + 7;
    public static final int SWT_END = KEYCODE_BIT + 8;
    public static final int SWT_INSERT = KEYCODE_BIT + 9;
    /** {@code F1} is {@code SWT_F1}; {@code F12} is {@code SWT_F1 + 11}. */
    public static final int SWT_F1 = KEYCODE_BIT + 10;
    public static final int SWT_F12 = SWT_F1 + 11;
    public static final int SWT_KEYPAD_CR = KEYCODE_BIT + 80;

    /**
     * The punctuation of Vim's other Ctrl keys: {@code <C-@>}, {@code <C-\>}, {@code <C-]>},
     * {@code <C-^>} and {@code <C-_>}. In ASCII, Ctrl with one of these gives the control code 0x40
     * lower: {@code ^} is 0x5E, so Ctrl-^ is 0x1E. Systems report such a key either way, as that
     * control code (often for a key with Shift, such as Ctrl+Shift+6 for Ctrl-^ on a US keyboard) or
     * as the punctuation with Ctrl held; {@link #ctrlPunctuation} reads both. {@code [} is not here:
     * Ctrl-[ is code 27, Esc, handled as Esc. Example: Ctrl-^ edits the alternate file, Ctrl-] goes
     * to the definition ({@code LuaScripts.SETUP} hands it to Eclipse, as {@code gd}).
     *
     * <p>To add one: Vim names only these five; the rest of 0x00-0x1F are Ctrl+letter, read above.
     */
    private static final String CTRL_PUNCTUATION = "@\\]^_";

    /**
     * Keys Vim also takes for one of {@link #CTRL_PUNCTUATION}, as its GUIs do, keyed by the key
     * pressed with Ctrl: Ctrl+6 is Ctrl-^ (on many layouts {@code ^} is not Shift+6; on a German
     * keyboard it is a dead key). Not Vim's Ctrl+2 for Ctrl-@ or Ctrl+- for Ctrl-_: Eclipse binds
     * those (Quick Assist, Zoom Out), and in normal mode Vim does nothing with either.
     */
    private static final String CTRL_ALIAS_KEYS = "6";
    private static final String CTRL_ALIAS_TARGETS = "^";

    private KeyMapping() {
    }

    /**
     * @param keyCode   SWT {@code keyCode}
     * @param stateMask SWT {@code stateMask} (modifier bits)
     * @param character SWT {@code character} ({@code 0} if none)
     * @return Neovim key string, or {@code null} if the event should be ignored (left to Eclipse)
     */
    public static String toNeovimKey(int keyCode, int stateMask, char character) {
        return toNeovimKey(keyCode, stateMask, character, PlatformUtil.isMac());
    }

    /**
     * Whether the editor must drop a key that reached it, so that it neither goes to Neovim
     * ({@link #toNeovimKey} gives none) nor is typed: a Super key chord outside macOS, such as
     * Super+U that the desktop does not take.
     *
     * <p>Why: SWT reports Super as {@code SWT.COMMAND} on Linux, and outside macOS
     * {@code StyledText} does not take a {@code COMMAND} chord for a shortcut. Left to it, Super+U
     * typed "u" into the document, which then reached Neovim as an edit. On macOS {@code StyledText}
     * itself ignores Cmd chords, so an unbound one is left to Eclipse and does nothing.
     *
     * <p>Not sent as Neovim's {@code <D-u>} (its notation for Cmd and Super) instead: unmapped,
     * Neovim's insert mode types it as the text {@code <D-u>}, and its normal mode reads it as a
     * plain {@code u} and undoes a change (Neovim 0.12), the very thing to avoid.
     */
    public static boolean dropsKey(int stateMask) {
        return dropsKey(stateMask, PlatformUtil.isMac());
    }

    /** {@link #dropsKey(int)} for a given platform (tests). */
    static boolean dropsKey(int stateMask, boolean mac) {
        return !mac && (stateMask & SWT_COMMAND) != 0;
    }

    /**
     * {@link #toNeovimKey(int, int, char)} for a given platform (tests).
     *
     * @param optionTypes whether Alt types characters, as Option does on macOS (see {@link #altTypes})
     */
    static String toNeovimKey(int keyCode, int stateMask, char character, boolean optionTypes) {
        if ((stateMask & SWT_COMMAND) != 0) {
            // SWT_COMMAND is Cmd on macOS and the Super (Windows logo) key on Linux. Neither is
            // Neovim's: they are Eclipse's, the system's and the desktop's shortcuts. One that has
            // no binding still reaches the editor's key listener, with the letter as its character:
            // read without the modifier, Cmd+U went to Neovim as "u" and undid a change, Cmd+P as
            // "p" and put a register. On macOS the text widget leaves a Cmd key alone, so it does
            // nothing; elsewhere it would type the letter, so the caller drops the key (dropsKey).
            return null;
        }
        if (Character.isSurrogate(character)) {
            // Half an emoji (CharacterHalves): text, whatever key and modifiers come with it, or its other half
            // would be left alone. Example: on macOS an emoji an input method commits with Enter comes as two
            // key presses, and the first has Enter's key code.
            return String.valueOf(character);
        }
        boolean ctrl = (stateMask & SWT_CTRL) != 0;
        boolean alt = (stateMask & SWT_ALT) != 0;
        boolean shift = (stateMask & SWT_SHIFT) != 0;

        String special = specialKeyName(keyCode);
        if (special != null) {
            return wrapModifiers(special, ctrl, alt, shift);
        }
        if (keyCode == SWT_ESC || character == SWT_ESC) {
            return "<Esc>"; // modifiers on Esc are not meaningful to Neovim here
        }
        // Ctrl+I, Ctrl+M and Ctrl+H arrive as the Tab, CR and BS characters (that is what they are in
        // ASCII), with the letter in keyCode. Checked first so they reach Neovim as <C-i> (jump forward),
        // <C-m> and <C-h>, not as <C-Tab>, <C-CR> and <C-BS>.
        int lowerKey = Character.toLowerCase(keyCode);
        if (ctrl && !alt && keyCode < 128 && lowerKey >= 'a' && lowerKey <= 'z') {
            return "<C-" + (char) lowerKey + ">";
        }
        char punctuation = ctrlPunctuation(keyCode, ctrl, alt, character);
        if (punctuation != 0) {
            return "<C-" + punctuation + ">";
        }
        if (keyCode == SWT_CR || keyCode == SWT_KEYPAD_CR || character == SWT_CR || character == SWT_LF) {
            return wrapModifiers("CR", ctrl, alt, shift);
        }
        if (keyCode == SWT_TAB || character == SWT_TAB) {
            return wrapModifiers("Tab", ctrl, alt, shift);
        }
        if (keyCode == SWT_BS || character == SWT_BS) {
            return wrapModifiers("BS", ctrl, alt, shift);
        }
        if (keyCode == SWT_DEL) {
            return wrapModifiers("Del", ctrl, alt, shift);
        }

        if (character != 0 && !Character.isISOControl(character)) {
            return printableKey(keyCode, character, ctrl, alt, optionTypes);
        }

        return null;
    }

    /**
     * The punctuation of a Ctrl key in {@link #CTRL_PUNCTUATION} (the {@code ^} of Ctrl-^), or 0.
     * Read from the control code when the system sends one, else from the character or the key with
     * Ctrl held, else from an alias key ({@link #CTRL_ALIAS_KEYS}). Not with Alt: Ctrl+Alt is AltGr
     * on Windows, which types characters such as {@code \} and {@code ]} on many layouts.
     */
    private static char ctrlPunctuation(int keyCode, boolean ctrl, boolean alt, char character) {
        if (alt) {
            return 0;
        }
        if (character >= 0x1C && character <= 0x1F) { // 0x00 (Ctrl-@) is SWT's "no character"
            return (char) (character | 0x40);
        }
        if (!ctrl) {
            return 0;
        }
        for (char c : new char[] { character, keyCode < 128 ? (char) keyCode : 0 }) {
            if (c != 0 && CTRL_PUNCTUATION.indexOf(c) >= 0) {
                return c;
            }
            int alias = c == 0 ? -1 : CTRL_ALIAS_KEYS.indexOf(c);
            if (alias >= 0) {
                return CTRL_ALIAS_TARGETS.charAt(alias);
            }
        }
        return 0;
    }

    /**
     * A printable character, with Ctrl or Alt held or not, in Neovim's notation.
     *
     * <ul>
     *   <li><b>Ctrl</b> (without Alt): {@code <C-w>} for a letter, lowercase since Neovim reads
     *       {@code <C-W>} as the same key. Any other character keeps Ctrl too: Ctrl+&lt; is
     *       {@code <C-lt>}, Ctrl+2 {@code <C-2>}. Sent as the bare character, Ctrl+2 would start a
     *       count and Ctrl+&gt; would shift lines, which is not what was pressed.</li>
     *   <li><b>Alt</b> (without Ctrl): the character as it is, so Alt+Shift+A is {@code <A-A>},
     *       which Neovim tells from {@code <A-a>}; Alt+1 is {@code <A-1>}, Alt+! {@code <A-!>}.
     *       Except where Alt types characters, see {@link #altTypes}.</li>
     *   <li><b>Ctrl+Alt</b>: typed. On Windows that is AltGr, which types {@code @}, {@code \} and
     *       more on many layouts.</li>
     * </ul>
     * Names for the characters the notation cannot hold as they are: {@code <} is {@code lt}
     * ({@code <A-lt>}; a bare {@code <} would start a key-notation sequence for {@code nvim_input}),
     * a space is {@code Space}. Neovim's {@code keytrans()} spells Alt as {@code M-}; {@code A-} is the
     * same key ({@code :help <M-}).
     */
    private static String printableKey(int keyCode, char character, boolean ctrl, boolean alt,
            boolean optionTypes) {
        String name = character == '<' ? "lt" : character == ' ' ? "Space" : String.valueOf(character);
        if (ctrl && !alt) {
            char lower = Character.toLowerCase(character);
            return "<C-" + (lower >= 'a' && lower <= 'z' ? String.valueOf(lower) : name) + ">";
        }
        if (alt && !ctrl && !altTypes(keyCode, character, optionTypes)) {
            return "<A-" + name + ">";
        }
        return character == '<' ? "<lt>" : String.valueOf(character);
    }

    /**
     * Whether Alt typed {@code character}, instead of being a modifier for Neovim. On macOS, Option
     * (Alt) types characters: Option+A is {@code å}, Option+5 is {@code [} on a German keyboard, and
     * macOS's accents follow from it. Those are text, not {@code <A-…>}. SWT's
     * key code there is the key's character without modifiers, so Option made the character when the
     * two differ (ignoring case, which Shift gives): Option+5 is key {@code 5}, character {@code [}.
     * Elsewhere Alt never types: AltGr is a key of its own on Linux and Ctrl+Alt on Windows.
     */
    private static boolean altTypes(int keyCode, char character, boolean optionTypes) {
        return optionTypes && Character.toLowerCase(character) != Character.toLowerCase(keyCode);
    }

    private static String specialKeyName(int keyCode) {
        return switch (keyCode) {
            case SWT_ARROW_UP -> "Up";
            case SWT_ARROW_DOWN -> "Down";
            case SWT_ARROW_LEFT -> "Left";
            case SWT_ARROW_RIGHT -> "Right";
            case SWT_PAGE_UP -> "PageUp";
            case SWT_PAGE_DOWN -> "PageDown";
            case SWT_HOME -> "Home";
            case SWT_END -> "End";
            case SWT_INSERT -> "Insert";
            default -> keyCode >= SWT_F1 && keyCode <= SWT_F12 ? "F" + (keyCode - SWT_F1 + 1) : null;
        };
    }

    /**
     * Whether Neovim gets an {@code S-} prefix for this key: navigation and function keys, and Tab,
     * as a terminal sends them. {@code <S-Tab>} goes back in the {@code :} line's completion and in a
     * completion plug-in's list (a terminal sends it as {@code ESC [ Z}); unmapped, Neovim treats it
     * as {@code <Tab>} in Insert mode. CR, BS and Del stay plain, as most terminals send them.
     */
    private static boolean acceptsShift(String key) {
        return switch (key) {
            case "Up", "Down", "Left", "Right", "Home", "End", "PageUp", "PageDown", "Tab" -> true;
            default -> key.startsWith("F");
        };
    }

    private static String wrapModifiers(String key, boolean ctrl, boolean alt, boolean shift) {
        // Shift is encoded only for the keys acceptsShift names; on a printable key it is already in
        // the character (Shift+a is A).
        String name = shift && acceptsShift(key) ? "S-" + key : key;
        if (ctrl && alt) {
            return "<C-A-" + name + ">";
        }
        if (ctrl) {
            return "<C-" + name + ">";
        }
        if (alt) {
            return "<A-" + name + ">";
        }
        return "<" + name + ">";
    }
}
