// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * The buffer arguments of {@code :bd} ({@code :bd 3}, {@code :bd other.txt}) as Eclipse gets them, and
 * what to say when there is no such buffer. Vim accepts a buffer number or a name, of which a unique
 * part is enough ({@code :bd oth} for {@code other.txt}), {@code %} or {@code #}. Neovim turns each name
 * into the number when the command runs ({@code LuaScripts.HOST_COMMANDS}, {@code buffer_named}), and refuses the command (E94) when a name matches no buffer, or more than one:
 * only numbers reach Eclipse. Looked up later, on Eclipse's asking, {@code %} was the buffer Neovim had
 * gone to since: {@code :bd! %}, {@code :e a.txt} closed a.txt.
 *
 * <p>{@code HostCommand} has the command, {@code EditorAttachManager.closeBuffers} does the closing.
 */
public final class BufferRefs {

    private BufferRefs() {
    }

    /**
     * Whether {@code ref} is a buffer number ({@code 3}). Nine digits at most,
     * so that it fits in an {@code int}; a longer "number" is no buffer's.
     */
    public static boolean isNumber(String ref) {
        return !ref.isEmpty() && ref.length() <= 9 && ref.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /**
     * Vim's message when {@code :bd ref} finds no buffer to delete (Vim's {@code :bd 99}). Here "no
     * buffer" also means a buffer that no editor shows, such as a help buffer, which Eclipse cannot
     * close; its name is a number by then.
     */
    public static String notFoundMessage(String ref) {
        return "E516: No buffers were deleted: bd " + ref;
    }
}
