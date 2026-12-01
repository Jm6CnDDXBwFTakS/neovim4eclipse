// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_16;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.Charset;
import java.util.List;

import org.junit.jupiter.api.Test;

/** {@link TextEncoding}: the bytes {@code getBytes} gives, or an error where that writes {@code ?}. */
class TextEncodingTest {

    private static String error(String text, Charset charset, int firstLine) {
        TextEncoding.Encoded encoded = TextEncoding.encode(text, charset, firstLine);
        assertFalse(encoded.ok(), text);
        assertNull(encoded.bytes());
        return encoded.error();
    }

    private static String cannot(String what, int line, Charset charset) {
        return "E513: Write error: " + what + " in line " + line + " cannot be written in " + charset.name()
                + "; nothing was written";
    }

    /** The long ones make the buffer grow; UTF-16 writes a byte order mark, ISO-2022-JP ends with an escape. */
    @Test
    void textThatFitsGivesTheSameBytesAsGetBytes() {
        for (String text : List.of("", "a", "café\r\nb\n", "é".repeat(5000))) {
            for (Charset charset : List.of(ISO_8859_1, UTF_8, UTF_16)) {
                assertArrayEquals(text.getBytes(charset), TextEncoding.encode(text, charset, 1).bytes(), charset + text);
            }
        }
        String wide = "😀日".repeat(3000);
        assertArrayEquals(wide.getBytes(UTF_8), TextEncoding.encode(wide, UTF_8, 1).bytes());
        if (Charset.isSupported("ISO-2022-JP")) {
            Charset japanese = Charset.forName("ISO-2022-JP");
            assertArrayEquals("日".getBytes(japanese), TextEncoding.encode("日", japanese, 1).bytes());
        }
    }

    @Test
    void theFirstCharacterThatDoesNotFitIsNamedWithItsLine() {
        assertEquals(cannot("\"€\"", 1, ISO_8859_1), error("€日", ISO_8859_1, 1));
        assertEquals(cannot("\"€\"", 3, ISO_8859_1), error("a\nb\nc€", ISO_8859_1, 1));
        assertEquals(cannot("\"€\"", 4, ISO_8859_1), error("a\r\nb\rc\n€", ISO_8859_1, 1), "each line end is one");
        assertEquals(cannot("\"€\"", 12, ISO_8859_1), error("a\nb\n€", ISO_8859_1, 10), ":10,12w part.txt");
        assertEquals(cannot("\"é\"", 1, US_ASCII), error("x".repeat(9000) + "é", US_ASCII, 1), "late in the text");
    }

    @Test
    void aCharacterOfTwoCharsIsNamedWhole() {
        assertEquals(cannot("\"😀\"", 1, ISO_8859_1), error("a😀", ISO_8859_1, 1));
    }

    @Test
    void aCharacterWithNothingToSeeIsNamedByItsCode() {
        assertEquals(cannot("U+0085", 1, US_ASCII), error("\u0085", US_ASCII, 1));
        assertEquals(cannot("U+202E", 1, ISO_8859_1), error("‮", ISO_8859_1, 1), "right-to-left override");
        assertEquals(cannot("U+2003", 1, ISO_8859_1), error(" ", ISO_8859_1, 1), "an em space");
        assertEquals(cannot("U+D83D", 1, UTF_8), error("a\uD83Db", UTF_8, 1), "half a character, in any encoding");
        assertEquals(cannot("U+D83D", 1, UTF_8), error("a\uD83D", UTF_8, 1), "at the end");
    }

    @Test
    void anEncodingThatOnlyReadsIsRefused() {
        if (Charset.isSupported("ISO-2022-CN")) {
            assertEquals("E513: Write error: nothing can be written in ISO-2022-CN",
                    error("a", Charset.forName("ISO-2022-CN"), 1));
        }
    }
}
