// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.jface.text.IDocument;

/**
 * Whether each line of a document keeps its own line break when Neovim's lines go in
 * ({@code util/LineRangeEdit}), as in a file with both CRLF and LF. It does, until one of Neovim's
 * lines holds a carriage return; from then on every line Neovim sends gets the document's own delimiter.
 *
 * <p>Why the exception: Eclipse takes any {@code \r} for (half of) a line break, Neovim one inside a
 * line for text. Example: {@code Ctrl-V Ctrl-M} at the end of a line of an LF file. Its {@code \r} and the
 * {@code \n} behind it look like one CRLF there; kept as "the line's own", they stayed that way, and the next
 * {@code dd} went to another line than Neovim's. With one delimiter for all lines the texts agree again at
 * Neovim's next whole text (after {@code p}, {@code u} or a {@code :} command), as in a file with one kind.
 *
 * <p>Cost: in a file with both kinds, once a {@code ^M} went into it, that whole text gives every line the
 * file's own kind ({@link LineDelimiters}), until Eclipse converts the file or the document is closed. Weak
 * keys: an entry goes when its document is no longer used.
 */
final class OwnLineBreaks {

    private static final Set<IDocument> HAD_CARRIAGE_RETURNS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private OwnLineBreaks() {
    }

    /** Whether Neovim ever put a carriage return into {@code document}: one there is no sign of the file's line ends. */
    static boolean hadCarriageReturns(IDocument document) {
        return HAD_CARRIAGE_RETURNS.contains(document);
    }

    /** Eclipse gave {@code document} other line ends ({@link LineDelimiters#editedByEclipse}): what Neovim put in before is no matter. */
    static void forget(IDocument document) {
        HAD_CARRIAGE_RETURNS.remove(document);
    }

    /** Whether the lines of {@code document} keep their own line breaks as {@code neovimLines} go in. */
    static boolean kept(IDocument document, List<String> neovimLines) {
        if (HAD_CARRIAGE_RETURNS.contains(document)) {
            return false;
        }
        if (neovimLines.stream().anyMatch(line -> line.indexOf('\r') >= 0)) {
            HAD_CARRIAGE_RETURNS.add(document);
            return false;
        }
        return true;
    }
}
