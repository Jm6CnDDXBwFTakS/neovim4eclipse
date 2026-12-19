// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * {@link CodeOnly}: which changes to a Java or Lua file are only comments or white space, so that
 * {@code ManualChecks due} counts them for no card. Each case that keeps text a comment marker sits
 * in (a string, a text block, a long bracket) is here, since a mistake there would hide a change of
 * code; a mistake the other way only makes a card due.
 */
class CodeOnlyTest {

    private static boolean same(String file, String before, String now) {
        return CodeOnly.sameCode(file, before, now);
    }

    @Test
    void javaCommentsAndWhiteSpaceAreNotCode() {
        String before = """
                /** The count. */
                int x = 1; // one
                """;
        String now = """
                /**
                 * The count, from one: a reworded javadoc.
                 */
                int   x = 1;   /* still one */
                """;
        assertTrue(same("A.java", before, now));
        assertFalse(same("A.java", before, "int x = 2; // one\n"), "a changed value");
        assertFalse(same("A.java", before, "int x = 1; y();\n"), "a call added after the comment's place");
        assertEquals("int x = 1;", CodeOnly.java(before));
    }

    @Test
    void javaCommentMarkersInsideStringsStayCode() {
        String code = "String url = \"https://example.org\"; // a link";
        assertEquals("String url = \"https://example.org\";", CodeOnly.java(code));
        assertFalse(same("A.java", "s = \"a /* b */ c\";", "s = \"a  c\";"), "a string's text changed");
        assertFalse(same("A.java", "s = \"a // b\";", "s = \"a\";"));
        assertEquals("c = '\"'; d = '\\'';", CodeOnly.java("c = '\"'; // a quote\nd = '\\'';"),
                "a character literal of a quote, and an escaped one, open no string");
        assertEquals("s = \"say \\\"hi\\\" // here\";", CodeOnly.java("s = \"say \\\"hi\\\" // here\";"),
                "escaped quotes keep the string open");
    }

    @Test
    void javaTextBlocksKeepTheirWhiteSpaceAndMarkers() {
        String before = "s = \"\"\"\n    a   b // c\n    \"\"\";";
        assertEquals(before, CodeOnly.java(before), "kept whole");
        assertFalse(same("A.java", before, "s = \"\"\"\n    a b // c\n    \"\"\";"),
                "white space inside a text block is the string's text");
    }

    @Test
    void windowsLineBreaksAreLineBreaks() {
        String lf = "s = \"\"\"\n    a\n    \"\"\"; // x\nint y;\n";
        assertTrue(same("A.java", lf, lf.replace("\n", "\r\n")), "a checkout with CRLF has the same code");
    }

    @Test
    void luaLineAndLongComments() {
        String before = """
                -- The count.
                local x = 1
                """;
        String now = """
                --[[ The count,
                     from one. ]]
                local x = 1 --[==[ an ]] inside ]==]
                """;
        assertTrue(same("a.lua", before, now));
        assertFalse(same("a.lua", before, "local x = 2\n"));
        assertEquals("local y = 1", CodeOnly.lua("---[[ a line comment, not a long one\nlocal y = 1"),
                "three dashes then [[ start a line comment");
    }

    @Test
    void luaCommentMarkersInsideStringsStayCode() {
        assertEquals("s = 'a -- b'", CodeOnly.lua("s = 'a -- b' -- c"));
        assertEquals("s = \"it's -- here\"", CodeOnly.lua("s = \"it's -- here\""));
        assertEquals("s = [[ -- kept\n  as   is ]]", CodeOnly.lua("s = [[ -- kept\n  as   is ]] -- gone"),
                "a long string keeps its text and white space");
        assertEquals("s = [=[ a ]] b ]=]", CodeOnly.lua("s = [=[ a ]] b ]=]"), "closed only by its own level");
        assertEquals("t[1] = t[2]", CodeOnly.lua("t[1] = t[2] -- an index is no long bracket"));
        assertFalse(same("a.lua", "s = [[a  b]]", "s = [[a b]]"));
    }

    @Test
    void otherFilesAlwaysCount() {
        assertEquals(Optional.empty(), CodeOnly.code("README.md", "text"));
        assertFalse(CodeOnly.reads("a.properties"));
        assertTrue(CodeOnly.reads("Some.JAVA"), "the extension in any case");
        assertFalse(same("README.md", "a", "a"), "not read, so never the same code");
    }

    /**
     * javac turns a unicode escape into its character before it finds comments: after
     * {@code // n}, the escape of a line break ends the comment, and what follows is code. In this
     * file each escape is written with two backslashes ({@code "\\u000a"} in the source), which
     * javac leaves alone, so the strings hold a backslash, {@code u} and the digits, as a source
     * file under test would.
     */
    @Test
    void javaUnicodeEscapesMakeTheFileCountAsChanged() {
        String before = "int a; // n \\u000a a = 1;";
        String now = "int a; // n \\u000a a = 2;";
        assertEquals(Optional.empty(), CodeOnly.code("A.java", before), "not read");
        assertFalse(same("A.java", before, now), "the assignment is code to javac");
        assertFalse(same("A.java", "/* x *\\u002f evil(); /* */", "/* x *\\u002f good(); /* */"),
                "an escaped slash ends the block comment");
        assertFalse(same("A.java", "s = \"a\\u005c\" // b\";", "s = \"a\\u005c\" // c\";"),
                "an escaped backslash escapes the quote after it");
        assertFalse(same("A.java", "s = \"\\\\u\"; // one", "s = \"\\\\u\"; // two"),
                "any backslash before a u, even one javac would not read as an escape: one check, no second lexer");
    }

    /** A lone CR ends a line comment in both languages, as LF does: what follows it is code. */
    @Test
    void aLoneCarriageReturnEndsALineComment() {
        assertFalse(same("A.java", "int a; // n\ra = 1;", "int a; // n\ra = 2;"));
        assertFalse(same("a.lua", "local a -- n\ra = 1", "local a -- n\ra = 2"));
    }

    /** Lua's {@code \z} lets a quoted string go on past a line break, past what looks like a comment. */
    @Test
    void luaBackslashZMakesTheFileCountAsChanged() {
        String before = "s = \"abc\\z\n  def -- one\"";
        assertEquals(Optional.empty(), CodeOnly.code("a.lua", before), "not read");
        assertFalse(same("a.lua", before, "s = \"abc\\z\n  def -- two\""), "the text after -- is the string's");
    }

    @Test
    void unclosedTextEndsTheWalkWithoutLosingWhatCame() {
        assertEquals("int x;", CodeOnly.java("int x; /* never closed"));
        assertEquals("s = \"open", CodeOnly.java("s = \"open"));
        assertEquals("x = 1", CodeOnly.lua("x = 1 --[[ never closed"));
    }
}
