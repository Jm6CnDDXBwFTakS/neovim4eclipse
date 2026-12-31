// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * How many lines of a text end in each kind of line ending, for the message about a file that has more than
 * one ({@link #mixedMessage}). Such a file is usually an accident: an editor on Windows added {@code \r\n}
 * lines to a {@code \n} file. Neither Eclipse nor Vim changes that by itself, and neither does the plug-in,
 * since every converted line is a changed line in Git. It says so once, and how to make them all one kind.
 *
 * @param crlf lines that end in {@code \r\n}
 * @param lf   lines that end in {@code \n}
 * @param cr   lines that end in {@code \r} alone, a line break to Eclipse
 */
public record LineEndings(int crlf, int lf, int cr) {

    /** One line end, as Eclipse reads them: {@code \r\n} is one, not two. */
    private static final Pattern LINE_END = Pattern.compile("\\r\\n|\\r|\\n");

    /** A value of Vim's {@code 'fileformat'}, and the delimiter it stands for. */
    public enum Format {
        UNIX("unix", "\n"),
        DOS("dos", "\r\n"),
        MAC("mac", "\r");

        private final String vimName;
        private final String delimiter;

        Format(String vimName, String delimiter) {
            this.vimName = vimName;
            this.delimiter = delimiter;
        }

        /** The option's value, such as {@code dos}. */
        public String vimName() {
            return vimName;
        }

        public String delimiter() {
            return delimiter;
        }

        /** The format Vim calls {@code name}; empty for any other text. */
        public static Optional<Format> named(String name) {
            for (Format format : values()) {
                if (format.vimName.equals(name)) {
                    return Optional.of(format);
                }
            }
            return Optional.empty();
        }

        /**
         * {@code text} with every line end in this format, whichever it had. Example: {@code "a\r\nb\n"} is
         * {@code "a\nb\n"} in {@link #UNIX}. For a text that is written somewhere ({@code :w ++ff=dos other.txt});
         * an open document is converted line by line ({@code sync/LineDelimiters}).
         */
        public String convert(String text) {
            return LINE_END.matcher(text).replaceAll(delimiter);
        }

        /** The format whose lines end in {@code delimiter}; {@link #UNIX} for one Vim has no name for. */
        public static Format of(String delimiter) {
            for (Format format : values()) {
                if (format.delimiter.equals(delimiter)) {
                    return format;
                }
            }
            return UNIX;
        }
    }

    /** Counts the line endings of {@code text}, as Eclipse reads them. */
    public static LineEndings of(String text) {
        int crlf = 0;
        int lf = 0;
        int cr = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                lf++;
            } else if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    crlf++;
                    i++;
                } else {
                    cr++;
                }
            }
        }
        return new LineEndings(crlf, lf, cr);
    }

    /** Whether there is more than one kind. */
    public boolean mixed() {
        return (crlf > 0 ? 1 : 0) + (lf > 0 ? 1 : 0) + (cr > 0 ? 1 : 0) > 1;
    }

    /**
     * What to tell the user about the file {@code name}, with the counts, which help to choose. Example:
     * {@code "a.txt" has mixed line endings (3 CRLF, 120 LF). :set ff=unix makes them all LF, :set ff=dos all CRLF.}
     */
    public String mixedMessage(String name) {
        List<String> counts = new ArrayList<>();
        addCount(counts, crlf, "CRLF");
        addCount(counts, lf, "LF");
        addCount(counts, cr, "CR");
        return "\"" + name + "\" has mixed line endings (" + String.join(", ", counts)
                + "). :set ff=unix makes them all LF, :set ff=dos all CRLF.";
    }

    private static void addCount(List<String> counts, int count, String kind) {
        if (count > 0) {
            counts.add(count + " " + kind);
        }
    }
}
