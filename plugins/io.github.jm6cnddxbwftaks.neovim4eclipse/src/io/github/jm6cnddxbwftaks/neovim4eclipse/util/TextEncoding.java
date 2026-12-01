// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;

/**
 * Text as the bytes of an encoding, or why it has none. {@link String#getBytes(Charset)} writes
 * {@code ?} for a character the encoding has none for, and says nothing: {@code :wq! copy.txt} of a
 * text with {@code €} in an ISO-8859-1 file left {@code ?} on disk and closed the editor that had the
 * good text. Vim refuses such a write (E513), and so does Eclipse's own save; this is the check for
 * the writes the plug-in does itself ({@code editor/OtherFileWrites}).
 */
public final class TextEncoding {

    private TextEncoding() {
    }

    /**
     * The result of {@link #encode}: the bytes, or the error.
     *
     * @param bytes the encoded text; {@code null} when there is an error
     * @param error the message to show; "" when there is none
     */
    public record Encoded(byte[] bytes, String error) {
        public boolean ok() {
            return error.isEmpty();
        }
    }

    /**
     * {@code text} in {@code charset}, all of it or nothing. Example: {@code "a€\n"} in ISO-8859-1,
     * from line 1, is {@code E513: Write error: "€" in line 1 cannot be written in ISO-8859-1; nothing
     * was written}.
     *
     * @param firstLine the document's line (1-based) {@code text} begins with, for the message
     */
    public static Encoded encode(String text, Charset charset, int firstLine) {
        if (!charset.canEncode()) { // one that only reads (ISO-2022-CN)
            return new Encoded(null, "E513: Write error: nothing can be written in " + charset.name());
        }
        CharsetEncoder encoder = charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer in = CharBuffer.wrap(text);
        ByteBuffer out = ByteBuffer.allocate(text.length() + 16);
        while (true) {
            CoderResult result = encoder.encode(in, out, true);
            if (result.isUnderflow()) {
                result = encoder.flush(out);
                if (result.isUnderflow()) {
                    byte[] bytes = new byte[out.flip().remaining()];
                    out.get(bytes);
                    return new Encoded(bytes, "");
                }
            }
            if (result.isOverflow()) {
                out = ByteBuffer.allocate(out.capacity() * 2).put(out.flip());
            } else {
                return new Encoded(null, error(text, in.position(), charset, firstLine));
            }
        }
    }

    private static String error(String text, int at, Charset charset, int firstLine) {
        int line = firstLine + lineBreaksBefore(text, at);
        return "E513: Write error: " + shown(text.codePointAt(at)) + " in line " + line + " cannot be written in "
                + charset.name() + "; nothing was written";
    }

    /** {@code \n}, {@code \r\n} and a lone {@code \r} each end a line, as in an Eclipse document. */
    private static int lineBreaksBefore(String text, int end) {
        int breaks = 0;
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' && (i + 1 == text.length() || text.charAt(i + 1) != '\n')) {
                breaks++;
            }
        }
        return breaks;
    }

    /**
     * The character in quotes ({@code "€"}, also one of two {@code char}s), or its code when there is
     * nothing to see in it: {@code U+0085}, a lone surrogate, an invisible one, one that would reorder
     * the message's text.
     */
    private static String shown(int codePoint) {
        boolean visible = switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                    Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> false;
            default -> true;
        };
        return visible ? "\"" + Character.toString(codePoint) + "\"" : String.format("U+%04X", codePoint);
    }
}
