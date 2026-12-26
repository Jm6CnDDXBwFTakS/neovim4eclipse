// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HeadedMessage.Point;

/**
 * The changed files only Neovim holds, and what the user is told of them before Neovim ends.
 *
 * <p>Neovim can change a file no editor shows: {@code :cfdo %s/foo/BAR/} goes over every file of the
 * quickfix list. Until {@code :wa} writes them, their new text is in Neovim's buffers only. Eclipse shows
 * no unsaved editor, so neither its own question at exit nor anything on the screen says so, and
 * <em>Restart Neovim</em> or closing Eclipse would lose them.
 *
 * <p>No answer is not the answer "none": a Neovim that is stuck, or waits for the second key of a
 * command, may hold such files, so the user is told that it could not be checked.
 *
 * @param files    their full names, empty when there are none or Neovim did not say
 * @param answered whether Neovim said
 */
public record ChangedWithoutEditor(List<String> files, boolean answered) {

    /** Neovim holds none, or no Neovim runs. */
    public static final ChangedWithoutEditor NONE = new ChangedWithoutEditor(List.of(), true);

    /** Neovim did not answer. */
    public static final ChangedWithoutEditor NOT_KNOWN = new ChangedWithoutEditor(List.of(), false);

    /** How many files are named; of more, only how many. A {@code :cfdo} can go over hundreds. */
    static final int NAMED = 8;

    /**
     * The longest name shown whole, in characters; of a longer one the middle is left out. Eight names of
     * the length a system allows (4,096) would push the buttons off the screen; most paths are far shorter.
     */
    static final int NAME_LENGTH = 160;
    /** How much of a longer name's start is shown: the project's place. The end, with the file's name, gets the rest. */
    private static final int NAME_START = 50;

    public ChangedWithoutEditor {
        files = List.copyOf(files);
    }

    /** Whether Neovim can end without a word about them. */
    public boolean isNone() {
        return answered && files.isEmpty();
    }

    /**
     * {@code question} with a point about these files in front of its others; the question itself for
     * {@link #isNone}. Example: {@code Not saved   Neovim changed these files, and no editor shows them.
     * ... /ws/app/a.txt}.
     */
    public HeadedMessage in(HeadedMessage question) {
        if (isNone()) {
            return question;
        }
        List<Point> points = new ArrayList<>();
        points.add(point());
        points.addAll(question.points());
        return new HeadedMessage(question.intro(), points, question.footer());
    }

    private Point point() {
        if (!answered) {
            return new Point("Not known", "Neovim does not answer. If it changed files that no editor shows (:cfdo does), "
                    + "those changes are lost. To save them first, choose Cancel, press Esc in an editor and type :wa.");
        }
        String names = files.stream().limit(NAMED).map(ChangedWithoutEditor::shown).collect(Collectors.joining("\n"));
        int more = files.size() - NAMED;
        return new Point("Not saved", "Neovim changed these files, and no editor shows them. Their changes are lost. "
                + "To save them first, choose Cancel and type :wa in an editor.\n" + names
                + (more > 0 ? "\nand " + more + " more" : ""));
    }

    /**
     * A name on one line, as it reads, and not too long: a cloned repository's file may have a line break in
     * its name, a character that turns the text after it around, or hundreds of spaces, and look like another
     * file or like the dialog's words. Several spaces are shown as one, and a long name without its middle:
     * {@code /ws/app/src/main/java/com/...long/way/down/Name.java} (with a real ellipsis).
     */
    private static String shown(String name) {
        String line = name.replaceAll("[\\p{Cc}\\p{Cf}\\x{2028}\\x{2029}]", "?").replaceAll("\\p{Z}{2,}", " ");
        int length = line.codePointCount(0, line.length()); // code points: a cut never halves a character
        if (length <= NAME_LENGTH) {
            return line;
        }
        int end = NAME_LENGTH - NAME_START - 1; // 1: the ellipsis
        return line.substring(0, line.offsetByCodePoints(0, NAME_START)) + '\u2026'
                + line.substring(line.offsetByCodePoints(0, length - end));
    }
}
