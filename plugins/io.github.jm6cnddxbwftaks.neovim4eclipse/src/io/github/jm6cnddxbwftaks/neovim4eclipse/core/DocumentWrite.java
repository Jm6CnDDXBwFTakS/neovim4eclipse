// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;

/**
 * A write of a document buffer, asked by Neovim ({@code :w}, {@code :update}, {@code :bufdo update},
 * {@code :w other.txt}; the {@code eclipse_write} request of {@link LuaScripts#DOCUMENT_BUFFER_MODULE}), and
 * Eclipse's answer.
 *
 * <p>The request ({@link Request}) says what to write where: the document to its own file (a save),
 * a copy of it or some of its lines to another file ({@code :w other.txt}, which leaves the editor on
 * its own file, as in Vim), or the document as another file that the editor then shows
 * ({@code :saveas new.txt}). It carries {@code v:cmdarg}, the {@code ++opt} arguments of the write ({@code " ++p"} for
 * {@code :w ++p}), of which {@code ++p} and {@code ++ff} count here. The answer is either an error, which fails the write as a real failed write does,
 * or the message Neovim shows, as Vim's own after a write: {@code "a.txt" 12L, 140B written}. An
 * empty message shows nothing (a new file's editor shows its own {@code [New]} message).
 */
public final class DocumentWrite {

    private static final String FORMAT_OPTION = "++ff=";

    private DocumentWrite() {
    }

    /** What a write does; the Lua decides it (see {@link LuaScripts#DOCUMENT_BUFFER_MODULE}). */
    public enum Kind {
        /** The document to its own file: Eclipse saves the editor ({@code :w}, {@code :update}). */
        OWN,
        /**
         * The whole document to another file; the editor stays as it is ({@code :w other.txt}).
         * Eclipse makes it a {@link #SAVE_AS} for an editor without a file (an untitled one), as Vim
         * names a buffer without a file after the file it writes ({@code :help cpo-F}), and an
         * {@link #OWN} when the name leads to the editor's own file, as one of Eclipse's links does.
         */
        COPY,
        /** Some lines to another file ({@code :5,10w part.txt}), which they replace. */
        LINES,
        /** Lines added at the end of another file ({@code :w >> log.txt}, {@code :5,10w >> log.txt}). */
        APPEND,
        /** The document saved as another file, which the editor then shows ({@code :saveas new.txt}). */
        SAVE_AS;

        /** The kind named {@code name} in the request ({@code "copy"}); anything else is {@link #OWN}. */
        static Kind named(String name) {
            return switch (name == null ? "" : name) {
                case "copy" -> COPY;
                case "lines" -> LINES;
                case "append" -> APPEND;
                case "saveas" -> SAVE_AS;
                default -> OWN;
            };
        }
    }

    /**
     * One write Neovim asks for.
     *
     * @param kind          what to write where
     * @param target        the file written, a full path in the system's own form
     *                      ({@code /ws/p/other.txt}; on Windows {@code C:\ws\p\other.txt}); "" for
     *                      {@link Kind#OWN}. Neovim on Windows names it with forward slashes
     *                      ({@code C:/ws/p/other.txt}); {@link #of} turns that into the system's form, so
     *                      that it compares equal with the paths Eclipse has
     * @param first         for {@link Kind#LINES} and {@link Kind#APPEND}: the first line written, 1-based
     * @param last          the last line written, 1-based; 0 with {@code first} for the whole document
     * @param force         the write had {@code !}: {@code :w! >> log.txt} creates a missing file
     * @param createFolders {@code ++p}: a new file's missing folders may be created
     * @param format        {@code ++ff=dos}: how the written lines end; empty: as the document's do
     */
    public record Request(Kind kind, String target, int first, int last, boolean force, boolean createFolders,
            Optional<LineEndings.Format> format) {
        public Request {
            target = target == null ? "" : target;
        }

        /** A save of the document to its own file, as {@code :w} (with {@code ++p} when asked). */
        public static Request own(boolean createFolders) {
            return new Request(Kind.OWN, "", 0, 0, false, createFolders, Optional.empty());
        }

        /**
         * The request from {@code eclipse_write}'s arguments after the buffer number:
         * {@code [cmdarg, kind, target, first, last, bang]}, a plain save sending only the first.
         * Examples: {@code [" ++p", "copy", "/ws/p/other.txt"]},
         * {@code ["", "append", "/ws/p/log.txt", 5, 10, true]}.
         */
        static Request of(String cmdarg, String kind, String target, int first, int last, boolean bang) {
            return new Request(Kind.named(kind), systemForm(target), first, last, bang, createsFolders(cmdarg),
                    formatIn(cmdarg));
        }

        /** {@code target} with the system's separators ({@code Path.of} reads either slash on Windows). */
        private static String systemForm(String target) {
            if (target == null || target.isEmpty()) {
                return "";
            }
            try {
                return Path.of(target).toString();
            } catch (InvalidPathException e) {
                return target; // Eclipse then reports it as a file it cannot write
            }
        }
    }

    /**
     * What Eclipse answers Neovim.
     *
     * @param savedAs the file the editor now shows when the document was saved as another file
     *                ({@code :saveas new.txt}, or {@code :w new.txt} in an editor without a file of
     *                its own, such as an untitled one); Neovim then names the buffer after it. ""
     *                otherwise.
     */
    public record Result(String error, String message, String savedAs) {
        public Result {
            error = error == null ? "" : error;
            message = message == null ? "" : message;
            savedAs = savedAs == null ? "" : savedAs;
        }

        /** Saved; {@code message} is shown, as Vim shows {@code "a.txt" 3L, 12B written}. */
        public static Result saved(String message) {
            return new Result("", message, "");
        }

        /** Saved as {@code file}, which the editor now shows; {@code message} as for {@link #saved}. */
        public static Result savedAs(String message, String file) {
            return new Result("", message, file);
        }

        /** Not saved; Neovim fails the write with {@code error}. */
        public static Result failed(String error) {
            return new Result(error, "", "");
        }

        public boolean ok() {
            return error.isEmpty();
        }

        /** As sent to Neovim: {@code [error, message, savedAs]}, each "" when there is none. */
        List<String> toRpc() {
            return List.of(error, message, savedAs);
        }
    }

    /** Saves the document of a buffer Neovim writes. Called on the RPC thread while Neovim waits. */
    @FunctionalInterface
    public interface Handler {
        /**
         * @param buffer  the document's buffer
         * @param request what to write where
         */
        Result save(DocumentBuffer buffer, Request request);
    }

    /**
     * Whether a write's {@code v:cmdarg} has {@code ++p} ({@code :help ++p}). Example:
     * {@code " ++p"} yes, {@code " ++enc=latin1"} no.
     */
    static boolean createsFolders(String cmdarg) {
        if (cmdarg == null) {
            return false;
        }
        for (String word : cmdarg.strip().split("\\s+")) {
            if (word.equals("++p")) {
                return true;
            }
        }
        return false;
    }

    /**
     * The {@code 'fileformat'} a write's {@code v:cmdarg} asks for: {@code " ++ff=dos ++p"}. Neovim has read the
     * options by then and writes them out anew: always {@code ++ff} (also for {@code ++fileformat=dos}), once,
     * and only with a value there is ({@code :w ++ff=x} is E474 before Eclipse is asked).
     */
    static Optional<LineEndings.Format> formatIn(String cmdarg) {
        if (cmdarg == null) {
            return Optional.empty();
        }
        for (String word : cmdarg.strip().split("\\s+")) {
            if (word.startsWith(FORMAT_OPTION)) {
                return LineEndings.Format.named(word.substring(FORMAT_OPTION.length()));
            }
        }
        return Optional.empty();
    }
}
