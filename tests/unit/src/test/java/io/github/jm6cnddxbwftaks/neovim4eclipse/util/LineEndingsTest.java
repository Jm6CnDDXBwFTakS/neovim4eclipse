// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings.Format;

class LineEndingsTest {

    @Test
    void eachLineEndCountsOnceAsItsKind() {
        assertEquals(new LineEndings(0, 0, 0), LineEndings.of(""));
        assertEquals(new LineEndings(0, 0, 0), LineEndings.of("one line"));
        assertEquals(new LineEndings(2, 1, 0), LineEndings.of("a\r\nb\nc\r\nd"));
        assertEquals(new LineEndings(1, 1, 2), LineEndings.of("\r\r\r\n\n"), "a \\r before a \\r\\n is a line end of its own");
        assertEquals(new LineEndings(0, 0, 1), LineEndings.of("a\r"), "at the very end");
    }

    @Test
    void onlyMoreThanOneKindIsMixed() {
        assertFalse(LineEndings.of("").mixed());
        assertFalse(LineEndings.of("a\nb\n").mixed());
        assertFalse(LineEndings.of("a\r\nb\r\n").mixed());
        assertTrue(LineEndings.of("a\r\nb\n").mixed());
        assertTrue(LineEndings.of("a\rb\n").mixed());
    }

    @Test
    void theMessageCountsTheKindsThereAreAndSaysHowToMakeThemOne() {
        assertEquals("\"a.txt\" has mixed line endings (3 CRLF, 120 LF). :set ff=unix makes them all LF, :set ff=dos all CRLF.",
                new LineEndings(3, 120, 0).mixedMessage("a.txt"));
        assertEquals("\"a.txt\" has mixed line endings (2 LF, 1 CR). :set ff=unix makes them all LF, :set ff=dos all CRLF.",
                new LineEndings(0, 2, 1).mixedMessage("a.txt"));
    }

    @Test
    void aTextIsConvertedLineEndByLineEnd() {
        assertEquals("a\n\nb\n\nc", Format.UNIX.convert("a\r\n\nb\r\r\nc"));
        assertEquals("a\r\n\r\nb\r\n\r\nc", Format.DOS.convert("a\r\n\nb\r\r\nc"));
        assertEquals("a\rb", Format.MAC.convert("a\nb"));
        assertEquals("", Format.DOS.convert(""));
    }

    @Test
    void aFormatIsVimsNameForADelimiter() {
        for (Format format : Format.values()) {
            assertEquals(Optional.of(format), Format.named(format.vimName()));
            assertEquals(format, Format.of(format.delimiter()));
        }
        assertEquals(Optional.empty(), Format.named("DOS"));
        assertEquals(Optional.empty(), Format.named(null));
        assertEquals(Format.UNIX, Format.of("\u2028"), "no name in Vim");
    }
}
