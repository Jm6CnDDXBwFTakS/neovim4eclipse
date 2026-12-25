// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** {@link HeldChanges}: a macro's line events as one change. */
class HeldChangesTest {

    /** The example in the class comment. */
    @Test
    void theRangeCoversEveryChange() {
        HeldChanges held = new HeldChanges();
        held.add(4, 5, List.of()); // dd on "e"
        held.add(2, 3, List.of("c!")); // A! on "c"
        assertEquals(new BufferChange(2, 5, List.of("c!", "d")),
                held.change(List.of("a", "b", "c!", "d", "f", "g", "h", "i", "j")));
    }

    /** Any events: the one change turns the lines from before them into the lines after them. */
    @Test
    void theOneChangeDoesWhatAllOfThemDid() {
        Random random = new Random(1); // the same edits in every run
        for (int round = 0; round < 2000; round++) {
            List<String> before = new ArrayList<>(List.of("a", "b", "c", "d", "e", "f", "g", "h"));
            List<String> now = new ArrayList<>(before);
            HeldChanges held = new HeldChanges();
            for (int event = 0; event < 1 + round % 6; event++) {
                int first = random.nextInt(now.size() + 1);
                int last = first + random.nextInt(now.size() - first + 1);
                List<String> lines = new ArrayList<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    lines.add(round + "." + event + "." + i);
                }
                now.subList(first, last).clear();
                now.addAll(first, lines);
                held.add(first, last, lines);
            }
            BufferChange all = held.change(now);
            before.subList(all.firstLine(), all.lastLine()).clear();
            before.addAll(all.firstLine(), all.newLines());
            assertEquals(now, before, "round " + round);
        }
    }

    @Test
    void nothingChanged() {
        assertNull(new HeldChanges().change(List.of("a")));
    }

    /** A whole text, and lines that do not fit the events: what changed is not known. */
    @Test
    void whatTheRangeDoesNotCoverMayBeAnywhere() {
        HeldChanges held = new HeldChanges();
        held.add(0, 1, List.of("a"));
        assertEquals(BufferChange.ANYWHERE, held.change(List.of()));
        held.add(0, -1, List.of("a"));
        assertEquals(BufferChange.ANYWHERE, held.change(List.of("a")));
    }
}
