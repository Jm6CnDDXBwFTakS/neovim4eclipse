// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntFunction;

/**
 * What Vim's fold-making and fold-deleting commands do in an editor whose folds Eclipse defines
 * (docs/design/FOLDING.md, 3.5): {@code zf}, {@code zF} and {@code :fold} make a fold "by hand",
 * which Eclipse keeps beside its own; {@code zd}, {@code zD} and {@code zE} delete such folds only.
 * A fold Eclipse made (a method, a class, a {@code // region}) stays: Eclipse's next reconcile would
 * bring it back anyway, so deleting it would only be undone. Pure: no Eclipse, no Neovim,
 * unit-tested in {@code HandFoldsTest}; {@code editor/FoldMirror} applies the decision.
 *
 * <p><b>The concept.</b> In Vim a manual fold is a range of lines. Here every fold is an Eclipse
 * annotation, and Neovim's folds are copies of them; so Neovim names the lines of a command
 * ({@code LuaScripts.FOLDS}, "Folds by hand") and Eclipse decides, from what it holds. Lines are
 * 1-based, as Neovim's.
 *
 * <p>Example: folds {@code [Fold(1, 20, open, Eclipse's), Fold(3, 8, open, Eclipse's)]}, then
 * {@code zfj} on line 10: a hand fold on lines 10-11, collapsed. {@code zd} on line 10 deletes it;
 * {@code zd} on line 5 deletes nothing and says the fold is Eclipse's.
 */
public final class HandFolds {

    /** Where a fold-deleting command finds no fold at all: Vim's own error. */
    public static final String NO_FOLD = "E490: No fold found";
    /** After a command's name: a fold-deleting command that found only folds Eclipse made. */
    public static final String ECLIPSE_FOLD = "this fold is Eclipse's; only folds made with zf can be deleted";
    /**
     * After a command's name, as a note: it deleted hand folds and left some of Eclipse's
     * ({@code zE}, or {@code zd}/{@code zD} over both).
     */
    public static final String ECLIPSE_FOLDS_STAY = "Eclipse's folds kept";
    /** After {@code zf:}, as a note: the lines were one, and Eclipse cannot collapse a fold of one line. */
    public static final String ONE_LINE = "Eclipse cannot fold one line";
    /**
     * After a command's name: the lines Neovim named are not those Eclipse has there now (Eclipse
     * changed the text after Neovim read them), so nothing was done.
     */
    public static final String TEXT_CHANGED = "the lines changed in Eclipse meanwhile; nothing done";

    private HandFolds() {
    }

    /** The commands, by the word Neovim sends ({@code LuaScripts.FOLDS}, "Folds by hand"). */
    public enum Kind {
        /** {@code zf}, {@code zF}, {@code {Visual}zf}, {@code :fold}: a fold on these lines. */
        CREATE("zf"),
        /** {@code zd}: the fold at the cursor (the closed one there, else the innermost). */
        DELETE("zd"),
        /** {@code zD}: the fold at the cursor and every fold inside it. */
        DELETE_NESTED("zD"),
        /** {@code zE}: every fold. */
        DELETE_ALL("zE"),
        /** {@code {Visual}zd}: the fold at each selected line, as Vim walks them. */
        DELETE_SELECTED("vzd"),
        /** {@code {Visual}zD}: the fold at each selected line and every fold inside it. */
        DELETE_SELECTED_NESTED("vzD");

        private final String word;

        Kind(String word) {
            this.word = word;
        }

        /** The kind Neovim names with {@code word}, if any. */
        public static Optional<Kind> of(String word) {
            for (Kind kind : values()) {
                if (kind.word.equals(word)) {
                    return Optional.of(kind);
                }
            }
            return Optional.empty();
        }

        /** The command as typed, for a message: {@code zd} for both {@code zd} and {@code {Visual}zd}. */
        public String typed() {
            return word.startsWith("v") ? word.substring(1) : word;
        }
    }

    /**
     * A command from Neovim: its kind and lines, in buffer {@code bufnr} (the session routes it to
     * that buffer's editor), and the text Neovim had on its first and last line when it read them
     * ({@link #stale}; {@code null}: not checked, for tests that build a command by hand).
     */
    public record Command(int bufnr, Kind kind, int first, int last, String firstText, String lastText) {

        /** A command whose lines are not checked against Eclipse's text (tests). */
        public Command(int bufnr, Kind kind, int first, int last) {
            this(bufnr, kind, first, last, null, null);
        }
    }

    /**
     * Whether Eclipse's text at the command's lines is no longer what Neovim read there, so that its
     * lines would name other lines here: Eclipse changed the text after Neovim read them (a format on
     * save, a refactoring) and before Neovim had the change. Checked where the command is applied,
     * against the text there ({@code lineText}: a 1-based line's text without its line break, or
     * {@code null} past the end). {@code zE} names no lines. Example: {@code zfj} on lines 3-4, while
     * Eclipse inserts a line above them: Eclipse's line 3 is the inserted one, and the command is
     * dropped instead of folding the wrong lines.
     */
    public static boolean stale(Command command, IntFunction<String> lineText) {
        if (command.kind() == Kind.DELETE_ALL || command.firstText() == null || command.lastText() == null) {
            return false;
        }
        return !command.firstText().equals(lineText.apply(command.first()))
                || !command.lastText().equals(lineText.apply(command.last()));
    }

    /** What a stale command does: nothing, and says why ({@link #stale}). */
    public static Decision staleDecision(Command command) {
        return Decision.delete(List.of(), command.kind().typed() + ": " + TEXT_CHANGED, true);
    }

    /** One fold the editor holds: its lines, whether it is collapsed, and whether it was made by hand. */
    public record Fold(int first, int last, boolean collapsed, boolean hand) {

        boolean contains(int line) {
            return first <= line && line <= last;
        }

        boolean inside(Fold other) {
            return other.first <= first && last <= other.last;
        }

        boolean sameLines(Fold other) {
            return first == other.first && last == other.last;
        }
    }

    /**
     * What to do: a fold to make on lines {@code createFirst}-{@code createLast} (both 0 for none),
     * the indexes (into the list given) of the folds to delete, and a message to show, if any, as an
     * error or not.
     */
    public record Decision(int createFirst, int createLast, List<Integer> delete, String message, boolean error) {

        static final Decision NOTHING = new Decision(0, 0, List.of(), null, false);

        public boolean creates() {
            return createFirst > 0;
        }

        static Decision create(int first, int last) {
            return new Decision(first, last, List.of(), null, false);
        }

        static Decision delete(List<Integer> indexes, String message, boolean error) {
            return new Decision(0, 0, List.copyOf(indexes), message, error);
        }
    }

    /**
     * Decides {@code command} over {@code folds} (every fold the editor holds, in any order) in a
     * document of {@code lineCount} lines.
     */
    public static Decision decide(List<Fold> folds, Command command, int lineCount) {
        return switch (command.kind()) {
            case CREATE -> create(folds, command.first(), command.last(), lineCount);
            case DELETE, DELETE_NESTED, DELETE_SELECTED, DELETE_SELECTED_NESTED -> deleteOnLines(folds, command, lineCount);
            case DELETE_ALL -> deleteAll(folds);
        };
    }

    /**
     * A fold on {@code first}-{@code last}, grown as Vim grows one so that it crosses no fold: a fold
     * that starts inside and ends outside (or the other way round) is taken in whole, until none is
     * left. Example: {@code zf2j} on line 6 with a fold on 3-7 makes 3-8, as in Vim. A fold of one
     * line is not made: Eclipse cannot collapse one (its caption line would be all of it), which a
     * note says.
     */
    static Decision create(List<Fold> folds, int first, int last, int lineCount) {
        int from = Math.max(1, Math.min(first, last));
        int to = Math.min(lineCount, Math.max(first, last));
        boolean grown = true;
        while (grown) {
            grown = false;
            for (Fold fold : folds) {
                boolean startsBefore = fold.first() < from && fold.last() >= from && fold.last() < to;
                boolean endsAfter = fold.first() > from && fold.first() <= to && fold.last() > to;
                if (startsBefore || endsAfter) {
                    from = Math.min(from, fold.first());
                    to = Math.max(to, fold.last());
                    grown = true;
                }
            }
        }
        return to > from ? Decision.create(from, to)
                : Decision.delete(List.of(), Kind.CREATE.typed() + ": " + ONE_LINE, false);
    }

    /**
     * The fold {@code zd} names at {@code line}: the outermost collapsed fold holding the line
     * (Neovim shows that one, and Vim's {@code zd} takes a closed fold whole), else the innermost
     * fold holding it; {@code null} where no fold holds it.
     */
    private static Fold foldAt(List<Fold> folds, int line) {
        Fold target = null;
        for (Fold fold : folds) {
            if (fold.contains(line) && fold.collapsed() && (target == null || target.inside(fold))) {
                target = fold;
            }
        }
        if (target == null) {
            for (Fold fold : folds) {
                if (fold.contains(line) && (target == null || fold.inside(target))) {
                    target = fold;
                }
            }
        }
        return target;
    }

    /**
     * Adds to {@code delete} the hand folds {@code zd} ({@code nested} false) or {@code zD} deletes
     * for {@code target}: for {@code zd} a hand fold on the very lines of the target (Neovim shows
     * one fold there), for {@code zD} the hand folds among it and inside it. Returns whether one of
     * Eclipse's folds among them stays, so that the caller can say so: {@code zD} on a hand fold
     * around a method deletes the hand fold and keeps the method's.
     */
    private static boolean deleteFor(List<Fold> folds, Fold target, boolean nested, List<Integer> delete) {
        boolean eclipsesKept = false;
        for (int i = 0; i < folds.size(); i++) {
            Fold fold = folds.get(i);
            if (nested ? fold.inside(target) : fold.sameLines(target)) {
                if (!fold.hand()) {
                    eclipsesKept = true;
                } else if (!delete.contains(i)) {
                    delete.add(i);
                }
            }
        }
        return eclipsesKept;
    }

    /**
     * {@code zd} and {@code zD} on the cursor's line, and in visual mode on the selected lines, as
     * Vim walks them: from the first line, the fold there ({@link #foldAt}) is taken, and the walk
     * goes on after its last line; a line in no fold is passed. Of each fold taken, {@code zd}
     * deletes it when it was made by hand, {@code zD} the hand folds among it and inside it.
     * Example: an outer hand fold 1-20 with an inner one 3-7, both open: {@code V} on lines 4-5 and
     * {@code zd} deletes the inner one; on lines 4-11, both.
     */
    private static Decision deleteOnLines(List<Fold> folds, Command command, int lineCount) {
        // Within the document, as for zf: the lines come from Neovim, and a walk to a line far past
        // the end (Integer.MAX_VALUE) would never end.
        int from = Math.max(1, Math.min(command.first(), command.last()));
        int to = Math.min(lineCount, Math.max(command.first(), command.last()));
        boolean nested = command.kind() == Kind.DELETE_NESTED || command.kind() == Kind.DELETE_SELECTED_NESTED;
        boolean found = false;
        boolean eclipsesKept = false;
        List<Integer> delete = new ArrayList<>();
        for (int line = from; line <= to; line++) {
            Fold target = foldAt(folds, line);
            if (target != null) {
                found = true;
                eclipsesKept |= deleteFor(folds, target, nested, delete);
                line = target.last();
            } else {
                // No fold here: on to the next fold's first line, not line by line (VGzd over a long
                // file runs on the UI thread). Example: folds on 10-20 and 500-600, zd over 1-1000
                // looks at lines 1, 10, 21 and 500.
                int next = Integer.MAX_VALUE;
                for (Fold fold : folds) {
                    if (fold.first() > line && fold.first() < next) {
                        next = fold.first();
                    }
                }
                if (next == Integer.MAX_VALUE) {
                    break;
                }
                line = next - 1;
            }
        }
        if (!found) {
            return Decision.delete(List.of(), NO_FOLD, true);
        }
        if (delete.isEmpty()) {
            return refused(command);
        }
        // Some deleted, some of Eclipse's kept (V over a hand fold and a method, then zd): a note,
        // not an error, as for zE.
        return Decision.delete(delete, eclipsesKept ? command.kind().typed() + ": " + ECLIPSE_FOLDS_STAY : null, false);
    }

    /** {@code zE}: every hand fold; where Eclipse made folds too, a word that they stay. */
    private static Decision deleteAll(List<Fold> folds) {
        List<Integer> delete = new ArrayList<>();
        boolean eclipses = false;
        for (int i = 0; i < folds.size(); i++) {
            if (folds.get(i).hand()) {
                delete.add(i);
            } else {
                eclipses = true;
            }
        }
        return Decision.delete(delete, eclipses ? Kind.DELETE_ALL.typed() + ": " + ECLIPSE_FOLDS_STAY : null, false);
    }

    private static Decision refused(Command command) {
        return Decision.delete(List.of(), command.kind().typed() + ": " + ECLIPSE_FOLD, true);
    }
}
