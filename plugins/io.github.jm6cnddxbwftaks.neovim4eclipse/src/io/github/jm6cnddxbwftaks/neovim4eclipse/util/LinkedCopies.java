// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

/**
 * Where a column of Neovim's is on a line to which Eclipse copied Neovim's change.
 *
 * <p><b>Why.</b> In a linked rename Eclipse copies a change of the name to every other place it
 * stands, and Neovim gets the copies with a push, a moment later. Until then Neovim's column counts a
 * line without them:
 *
 * <pre>
 *   foo = foo;    diw on the second name: Neovim has "foo = ;", its cursor in column 6
 *    = ;          Eclipse has deleted the first name too: the same place is column 3
 * </pre>
 *
 * Taken as it is, column 6 is past the end of Eclipse's line, and the new name was typed after the
 * {@code ;}.
 *
 * <p><b>The idea.</b> Each line keeps the text it had before its first copy, which is Neovim's (for
 * turning Neovim's byte column into a character), and its copies in the order they were made. A
 * column behind a copy moves by what the copy added.
 *
 * <p>One key can change such a line several times, with no push in between: {@code Ctrl-W}, which
 * Neovim carries out letter by letter, or a mapping to {@code ciwbar<Esc>}. Neovim reports its whole
 * line each time, without the copies, so only what changed in it goes into the document
 * ({@link #neovimChanged}):
 *
 * <pre>
 *   " = ;"   the document after ciw on the second name; Neovim has "foo = ;"
 *            Neovim types "b" and reports "foo = b;": "b" was put in at its column 6
 *   " = b;"  the same place in the document, column 3; Eclipse then copies the "b" to the first name
 * </pre>
 *
 * <p>Line numbers are the document's, 0-based; columns are characters, except Neovim's own. Pure
 * Java. Not thread-safe: the UI thread, where the document changes.
 */
public final class LinkedCopies {

    /** {@code removed} characters at {@code column}, replaced with {@code added} characters. */
    private record Copy(int column, int removed, int added) {
    }

    /** A line's text in Neovim, and what was copied to it since, oldest first. */
    private record Line(String neovims, List<Copy> copies) {
    }

    private final TreeMap<Integer, Line> lines = new TreeMap<>();

    /** Neovim gets the document's lines as they are now. */
    public void clear() {
        lines.clear();
    }

    /** Whether no line has a copy: every line reads the same in Neovim. */
    public boolean isEmpty() {
        return lines.isEmpty();
    }

    /** Whether {@code line} has a copy already, and so its text of before the first one. */
    public boolean isCopiedTo(int line) {
        return lines.containsKey(line);
    }

    /**
     * Eclipse copied a change of Neovim's to {@code line}, inside that line.
     *
     * @param lineBefore the line's text before this copy; used for the line's first only
     *                   ({@link #isCopiedTo})
     */
    public void copied(int line, String lineBefore, int column, int removed, int added) {
        lines.computeIfAbsent(line, l -> new Line(lineBefore, new ArrayList<>()))
                .copies().add(new Copy(column, removed, added));
    }

    /**
     * Neovim changed {@code line}, which has copies, to {@code text}. The copies stay, and later
     * columns count on {@code text}.
     *
     * @return what changed, at its columns in the document's line (nothing for nothing, if Neovim sent
     *         the line it had); {@code null}, and the line's copies are forgotten, if the change
     *         reaches into text a copy replaced, where it has no place
     */
    public Edit neovimChanged(int line, String text) {
        Line known = lines.get(line);
        Edit edit = TextDiff.minimalEdit(known.neovims(), text);
        if (edit == null) {
            return new Edit(0, 0, "");
        }
        // Both ways at once: the edit's column moves past each copy before it, and each copy behind it
        // moves by what the edit added, since the copies now follow on Neovim's new text.
        int column = edit.offset();
        int added = edit.text().length() - edit.length();
        List<Copy> copies = new ArrayList<>();
        for (Copy copy : known.copies()) {
            if (column + edit.length() <= copy.column()) {
                copies.add(new Copy(copy.column() + added, copy.removed(), copy.added()));
            } else if (copy.column() + copy.removed() <= column) {
                copies.add(copy);
                column += copy.added() - copy.removed();
            } else {
                lines.remove(line);
                return null;
            }
        }
        lines.put(line, new Line(text, copies));
        return new Edit(column, edit.length(), edit.text());
    }

    /**
     * Any other change of the document: the lines {@code first .. after - 1} are new, and what is below
     * them moves by {@code addedLines}. A changed line's copies are forgotten: its columns are taken as
     * they are again.
     */
    public void edited(int first, int after, int addedLines) {
        if (lines.isEmpty()) {
            return;
        }
        Map<Integer, Line> below = new TreeMap<>(lines.tailMap(after, true));
        lines.tailMap(first, true).clear();
        below.forEach((line, text) -> lines.put(line + addedLines, text));
    }

    /**
     * The column of {@code line} at which Neovim's {@code byteColumn} stands (UTF-8 bytes, as Neovim
     * counts); empty for a line without copies, where the two texts are the same.
     */
    public OptionalInt columnOf(int line, int byteColumn) {
        Line text = lines.get(line);
        if (text == null) {
            return OptionalInt.empty();
        }
        int column = Utf8Columns.byteToCharIndex(text.neovims(), byteColumn);
        for (Copy copy : text.copies()) {
            if (copy.column() + copy.removed() <= column) {
                column += copy.added() - copy.removed();
            } else if (copy.column() < column) { // inside the replaced text
                column = copy.column() + Math.min(column - copy.column(), copy.added());
            }
        }
        return OptionalInt.of(column);
    }
}
