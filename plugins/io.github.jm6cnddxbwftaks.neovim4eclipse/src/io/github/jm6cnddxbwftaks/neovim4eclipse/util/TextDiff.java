// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

/**
 * Computes the smallest single replacement that turns one text into another, by trimming the
 * common prefix and suffix.
 *
 * <p>Used for full re-syncs so that Eclipse sees a small, local edit instead of
 * {@code IDocument.set()} on the whole text. A whole-document set discards annotations, folding
 * and marker positions and resets the caret; a local edit keeps them.
 */
public final class TextDiff {

    private TextDiff() {
    }

    /**
     * @return the edit to apply to {@code oldText}, or {@code null} if the texts are identical
     */
    public static Edit minimalEdit(String oldText, String newText) {
        String a = oldText == null ? "" : oldText;
        String b = newText == null ? "" : newText;
        if (a.equals(b)) {
            return null;
        }
        int max = Math.min(a.length(), b.length());
        int prefix = 0;
        while (prefix < max && a.charAt(prefix) == b.charAt(prefix)) {
            prefix++;
        }
        // Never cut between the two halves of a surrogate pair.
        if (prefix > 0 && Character.isHighSurrogate(a.charAt(prefix - 1))) {
            prefix--;
        }
        int suffix = 0;
        int maxSuffix = max - prefix;
        while (suffix < maxSuffix && a.charAt(a.length() - 1 - suffix) == b.charAt(b.length() - 1 - suffix)) {
            suffix++;
        }
        if (suffix > 0 && Character.isLowSurrogate(a.charAt(a.length() - suffix))) {
            suffix--;
        }
        return new Edit(prefix, a.length() - prefix - suffix, b.substring(prefix, b.length() - suffix));
    }

    /**
     * {@link #minimalEdit} for a JFace document that reads {@code oldText}: it never cuts a CRLF in two
     * ({@link #aroundLineBreaks}), so the document counts its lines right afterwards. {@code null} when
     * the texts are equal.
     */
    public static Edit documentEdit(String oldText, String newText) {
        Edit edit = minimalEdit(oldText, newText);
        return edit == null ? null : aroundLineBreaks(oldText, edit);
    }

    /**
     * {@code edit} of {@code oldText}, widened where it begins or ends between the two characters of a
     * CRLF, in the old text or in the new one: a JFace document counts its lines wrong after an edit that
     * adds or takes away one half of a line break.
     *
     * <p>Example: {@code "b\n"} to {@code "b\r\n"} is "insert {@code \r}", after which the document has
     * two line breaks there; widened, it is "replace {@code \n} with {@code \r\n}".
     */
    static Edit aroundLineBreaks(String oldText, Edit edit) {
        int start = edit.offset();
        int end = start + edit.length();
        String text = edit.text();
        boolean returnBefore = start > 0 && oldText.charAt(start - 1) == '\r';
        if (oldText.startsWith("\n", end) && (oldText.startsWith("\r", end - 1)
                || (text.isEmpty() ? returnBefore : text.endsWith("\r")))) {
            end++;
            text += "\n";
        }
        if (returnBefore && (oldText.startsWith("\n", start) || text.startsWith("\n"))) {
            start--;
            text = "\r" + text;
        }
        return new Edit(start, end - start, text);
    }
}
