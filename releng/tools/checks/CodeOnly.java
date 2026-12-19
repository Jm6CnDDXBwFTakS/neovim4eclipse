// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import java.util.Locale;
import java.util.Optional;

/**
 * A Java or Lua source file's code without its comments, so that {@code ManualChecks due} can tell
 * a change of behavior from a change of words: a file whose code is the same at the release tag
 * and now changed only in its comments (or its indentation, or how its lines are wrapped), and no
 * manual check can find anything new in it.
 * <p>
 * Example: these two Java texts have the same code, {@code int x = 1;}:
 * <pre>
 *   // The count.            |   /** The count, from one. *&#47;
 *   int x = 1;               |   int   x = 1;
 * </pre>
 * <p>
 * <b>How.</b> A small lexer walks the text once and copies everything but comments. It knows the
 * places where a comment marker is not a comment, so that {@code "a // b"} stays whole: Java's
 * strings, character literals and text blocks ({@code """}), and Lua's quoted strings and long
 * brackets ({@code [[ ... ]]}, {@code [==[ ... ]==]}, the same form as Lua's long comments
 * {@code --[[ ... ]]}). Each run of white space outside a string becomes one space, and white
 * space at either end goes: Java and Lua give it no meaning there (Lua ends a statement at a
 * token, not at a line break). White space inside a string or a text block is kept as written.
 * <p>
 * Why not compare a {@code git diff}'s lines: a line inside a block comment does not say it is one
 * ({@code * text} could be a product), so only a walk from the file's start can tell. The walk is
 * the one place this is decided (AGENTS.md, "Offer the option that is easy to prove"); its cases are
 * in {@code CodeOnlyTest}.
 * <p>
 * Two escapes change where a comment or a string ends, so a file that holds either anywhere is
 * not read at all (empty: its every change counts), rather than walked by a second set of rules:
 * a Java unicode escape (a backslash, {@code u} and four hex digits), which javac turns into its
 * character before it finds comments and strings: in a line comment, the escape of a line break
 * ({@code 000a}) ends the comment and what follows it is code, and the escapes of {@code *} and
 * {@code /} end a block comment. And Lua's {@code \z}, which lets a quoted string go on past a line
 * break. A comment changed in such a file makes its cards due, which errs on the side of a card
 * being due, never of one being missed. (This comment spells no such escape: javac would read it.)
 */
final class CodeOnly {

    private CodeOnly() {
    }

    /**
     * {@code text}'s code without comments and with white space folded, for a file whose name ends
     * in {@code .java} or {@code .lua}; empty for any other file, whose every change counts.
     */
    static Optional<String> code(String fileName, String text) {
        String name = fileName.toLowerCase(Locale.ROOT);
        // A checkout on Windows may hold CRLF line breaks where the commit holds LF (Git's
        // core.autocrlf); both languages read either as one line break, text blocks included,
        // and a lone CR too (it ends a // or -- comment as LF does).
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        if (name.endsWith(".java")) {
            return text.contains("\\u") ? Optional.empty() : Optional.of(java(text));
        }
        if (name.endsWith(".lua")) {
            return text.contains("\\z") ? Optional.empty() : Optional.of(lua(text));
        }
        return Optional.empty();
    }

    /** Whether {@code fileName} is a file {@link #code} reads. */
    static boolean reads(String fileName) {
        return code(fileName, "").isPresent();
    }

    /**
     * Whether {@code before} and {@code now}, two texts of {@code fileName}, hold the same code: a
     * Java or Lua file that changed only in its comments or white space. False for any other file.
     */
    static boolean sameCode(String fileName, String before, String now) {
        Optional<String> a = code(fileName, before);
        return a.isPresent() && a.equals(code(fileName, now));
    }

    /** Java without {@code //} and {@code /* *&#47;} comments (javadoc too). */
    static String java(String text) {
        Out out = new Out();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) {
                i = lineEnd(text, i);
                out.space();
            } else if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.space();
            } else if (text.startsWith("\"\"\"", i)) {
                int end = textBlockEnd(text, i + 3);
                out.verbatim(text, i, end);
                i = end;
            } else if (c == '"' || c == '\'') {
                int end = quotedEnd(text, i, c);
                out.verbatim(text, i, end);
                i = end;
            } else {
                out.code(c);
                i++;
            }
        }
        return out.toString();
    }

    /** Lua without {@code --} comments, line or long ({@code --[[ ]]}, {@code --[==[ ]==]}). */
    static String lua(String text) {
        Out out = new Out();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (text.startsWith("--", i)) {
                int level = longBracketLevel(text, i + 2);
                i = level >= 0 ? longBracketEnd(text, i + 2, level) : lineEnd(text, i);
                out.space();
            } else if (c == '[' && longBracketLevel(text, i) >= 0) {
                int end = longBracketEnd(text, i, longBracketLevel(text, i));
                out.verbatim(text, i, end);
                i = end;
            } else if (c == '"' || c == '\'') {
                int end = quotedEnd(text, i, c);
                out.verbatim(text, i, end);
                i = end;
            } else {
                out.code(c);
                i++;
            }
        }
        return out.toString();
    }

    /** The index of the line break that ends the line holding {@code i}, or the text's end. */
    private static int lineEnd(String text, int i) {
        int end = text.indexOf('\n', i);
        return end < 0 ? text.length() : end;
    }

    /**
     * The index just past the string or character literal that opens with {@code quote} at
     * {@code start}: past its closing quote, a backslash escaping the next character. An unclosed
     * one ends at its line's end (neither language lets a quoted string span lines, but for a Lua
     * backslash before the line break, which the escape rule covers, and Lua's {@code \z}, whose
     * files {@link #code} does not read).
     */
    private static int quotedEnd(String text, int start, char quote) {
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else if (c == '\n') {
                return i;
            } else {
                i++;
            }
        }
        return text.length();
    }

    /** The index just past the {@code """} that closes a Java text block whose body starts at {@code i}. */
    private static int textBlockEnd(String text, int i) {
        while (i < text.length()) {
            if (text.charAt(i) == '\\') {
                i += 2;
            } else if (text.startsWith("\"\"\"", i)) {
                return i + 3;
            } else {
                i++;
            }
        }
        return text.length();
    }

    /**
     * The level of the Lua long bracket that opens at {@code i} ({@code [[} is 0, {@code [==[} is
     * 2), or -1 when no long bracket opens there ({@code [} alone is an index, as in {@code t[1]}).
     */
    private static int longBracketLevel(String text, int i) {
        if (i >= text.length() || text.charAt(i) != '[') {
            return -1;
        }
        int j = i + 1;
        while (j < text.length() && text.charAt(j) == '=') {
            j++;
        }
        return j < text.length() && text.charAt(j) == '[' ? j - i - 1 : -1;
    }

    /** The index just past the {@code ]=*]} of {@code level} that closes the long bracket at {@code i}. */
    private static int longBracketEnd(String text, int i, int level) {
        String close = "]" + "=".repeat(level) + "]";
        int end = text.indexOf(close, i + level + 2);
        return end < 0 ? text.length() : end + close.length();
    }

    /** The code being copied: white space outside strings folded into one space, none at the ends. */
    private static final class Out {
        private final StringBuilder text = new StringBuilder();
        private boolean pendingSpace;

        void space() {
            pendingSpace = true;
        }

        void code(char c) {
            if (Character.isWhitespace(c)) {
                pendingSpace = true;
                return;
            }
            flush();
            text.append(c);
        }

        void verbatim(String source, int from, int to) {
            flush();
            text.append(source, from, to);
        }

        private void flush() {
            if (pendingSpace && !text.isEmpty()) {
                text.append(' ');
            }
            pendingSpace = false;
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }
}
