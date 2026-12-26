// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;

/**
 * Eclipse and Neovim changing one background file at once ({@link UnattachedDocumentSync}), in thousands of
 * random orders. The real race is one of a few milliseconds between three threads; here one thread plays all
 * of them, step by step, so that a wrong order comes back with its seed.
 *
 * <p>Every line has a name of its own, and each side notes the names it takes out. A change applied to a
 * wrong line takes out a name that neither side did. So in the end: the two texts are the same, no name is
 * there twice, and every name is there that neither side took out.
 */
class BackgroundRaceTest {

    private static final int SEEDS = 4_000;

    @Test
    void noLineIsLostThatNeitherSideTookOut() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            int kept = 0;
            int made = 0;
            for (int seed = 0; seed < SEEDS; seed++) {
                Race race = new Race(seed);
                race.run();
                kept += race.neovimNamesKept();
                made += race.neovimNames.size();
            }
            assertTrue(kept > made / 2, "most of Neovim's changes are kept too: " + kept + " of " + made);
            log.assertLogged(Level.WARNING, "Could not push"); // the pushes that are not answered in time
        }
    }

    /** One seed: Neovim, its connection and Eclipse's UI thread. */
    private static final class Race implements DocumentBufferPort, UiExecutor {
        private final String seed;
        private final Random random;
        private final DocumentBuffer buffer = new DocumentBuffer("/ws/a.txt");
        /** Neovim's text. */
        private List<String> neovim = new ArrayList<>();
        private IDocument document;
        private UnattachedDocumentSync sync;
        /** The UI thread's queue, and the input thread's. */
        private final Deque<Runnable> ui = new ArrayDeque<>();
        private final Deque<Runnable> input = new ArrayDeque<>();
        private Consumer<BufferChange> listener;
        /** The writes that were not answered in time, in order: a busy Neovim carries them out later. */
        private final Deque<Runnable> lateWrites = new ArrayDeque<>();
        private boolean calm;
        /** Neovim refused the last push. */
        private boolean refused;
        private int lines;
        final Set<String> neovimNames = new HashSet<>();
        private final Set<String> takenOut = new HashSet<>();
        private final Set<String> all = new HashSet<>();

        Race(int seed) {
            this.seed = "seed " + seed;
            random = new Random(seed);
            neovim.addAll(names("line", 8));
            document = new Document(text(neovim));
            sync = new UnattachedDocumentSync(document, buffer, this, this);
            sync.start();
        }

        @Override
        public void openDocumentBuffer(DocumentBuffer opened) {
            throw new UnsupportedOperationException("the buffer is there from the start");
        }

        void run() throws Exception {
            for (int i = 0; i < 25; i++) {
                step();
                if (random.nextInt(4) == 0 && !input.isEmpty()) {
                    input.poll().run();
                }
                if (random.nextInt(25) == 0) {
                    rename();
                }
                if (random.nextInt(25) == 0) {
                    comeBackAndLeave();
                }
            }
            calm = true;
            writeAllLate();
            if (refused) {
                eclipseEdits(); // none follows by itself a push that Neovim refused
            }
            while (!ui.isEmpty() || !input.isEmpty()) {
                (ui.isEmpty() ? input : ui).poll().run();
            }
            sync.close();
            assertEquals(text(neovim), document.get(), seed);
            assertEquals(neovim.size(), new HashSet<>(neovim).size(), () -> seed + ", a line twice: " + neovim);
            Set<String> missing = new HashSet<>(all);
            missing.removeAll(neovim);
            missing.removeAll(takenOut);
            missing.removeAll(neovimNames); // Neovim's change was dropped: Eclipse's text stays
            assertEquals(Set.of(), missing, () -> seed + ", lost from " + neovim);
        }

        int neovimNamesKept() {
            return (int) neovimNames.stream().filter(name -> neovim.contains(name) || takenOut.contains(name)).count();
        }

        /** Something happens on one of the threads that do not wait. */
        private void step() {
            switch (random.nextInt(5)) {
                case 0 -> eclipseEdits();
                case 1, 2 -> neovimEdits();
                case 3 -> writeLate();
                default -> {
                    if (!ui.isEmpty()) {
                        ui.poll().run();
                    }
                }
            }
        }

        private void neovimEdits() {
            int first = random.nextInt(neovim.size() + 1);
            int last = lastOf(first, neovim.size());
            List<String> names = names("n", random.nextInt(3));
            neovimNames.addAll(names);
            List<String> range = neovim.subList(first, last);
            takenOut.addAll(range);
            range.clear();
            neovim.addAll(first, names);
            listener.accept(new BufferChange(first, last, names));
        }

        private void eclipseEdits() {
            List<String> now = document.get().lines().toList();
            int first = random.nextInt(now.size() + 1);
            int last = lastOf(first, now.size());
            List<String> names = names("e", 1 + random.nextInt(2));
            takenOut.addAll(now.subList(first, last));
            List<String> then = new ArrayList<>(now.subList(0, first));
            then.addAll(names);
            then.addAll(now.subList(last, now.size()));
            try {
                if (random.nextInt(4) == 0) {
                    document.set(text(then)); // the whole text again, as a refactoring may
                } else {
                    int offset = document.getLineOffset(first);
                    document.replace(offset, document.getLineOffset(last) - offset, text(names));
                }
            } catch (BadLocationException e) {
                throw new IllegalStateException(seed, e);
            }
        }

        /** Takes out up to two lines, and leaves enough to go on with. */
        private int lastOf(int first, int size) {
            return size < 5 ? first : Math.min(size, first + random.nextInt(3));
        }

        /**
         * The user comes back to the editor and leaves again before its attach has run, which waits behind the
         * push: it never follows Neovim. Or the attach is not answered in time, and what Neovim has is not known.
         */
        private void comeBackAndLeave() {
            sync.attach();
            for (int i = random.nextInt(4); i > 0; i--) {
                step();
            }
            sync.detach(random.nextBoolean() ? UnattachedDocumentSync.NeovimText.NOT_FOLLOWED
                    : UnattachedDocumentSync.NeovimText.BEHIND);
        }

        /**
         * The unsaved file gets another name: its new document is an older text, then gets this one. What comes
         * before the plug-in knows of the new document is kept back.
         */
        private void rename() {
            if (random.nextBoolean()) {
                sync.hold();
                for (int i = random.nextInt(4); i > 0; i--) {
                    step();
                }
                if (random.nextBoolean()) {
                    sync.resume(); // the buffer stays with this document after all
                    return;
                }
            }
            IDocument fresh = new Document(text(List.of("line0", "saved", "line7")));
            sync = sync.moveTo(fresh);
            fresh.set(document.get());
            document = fresh;
        }

        private List<String> names(String prefix, int count) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                names.add(prefix + lines++);
            }
            all.addAll(names);
            return names;
        }

        private static String text(List<String> lines) {
            return String.join("\n", lines) + "\n";
        }

        private void writeLate() {
            if (!lateWrites.isEmpty()) {
                lateWrites.poll().run();
            }
        }

        private void writeAllLate() {
            while (!lateWrites.isEmpty()) {
                writeLate();
            }
        }

        // ---- Neovim's side of the connection ----

        @Override
        public boolean setDocumentBufferLines(DocumentBuffer target, List<String> lines, Runnable written)
                throws TimeoutException {
            for (int i = random.nextInt(4); i > 0 && !calm; i--) {
                step(); // before the write arrives
            }
            Runnable write = () -> {
                neovim = new ArrayList<>(lines);
                written.run();
            };
            refused = !calm && random.nextInt(10) == 0;
            if (refused) {
                throw new IllegalStateException("refused"); // a buffer a plug-in has locked, say
            }
            if (!calm && random.nextInt(4) == 0) {
                lateWrites.add(write);
                if (random.nextInt(4) == 0) {
                    writeAllLate(); // just as the push gives up
                }
                throw new TimeoutException();
            }
            writeAllLate(); // in the order they were sent
            write.run();
            for (int i = random.nextInt(4); i > 0 && !calm; i--) {
                step(); // after it, before the input thread goes on
            }
            return true;
        }

        @Override
        public void runAsync(String what, Runnable work) {
            input.add(work);
        }

        @Override
        public void addUnattachedChangeListener(DocumentBuffer target, Consumer<BufferChange> changes) {
            listener = changes;
        }

        @Override
        public void removeUnattachedChangeListener(DocumentBuffer target, Consumer<BufferChange> changes) {
            // the renamed document's took its place
        }

        // ---- the UI thread ----

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public boolean isUiThread() {
            return false;
        }

        @Override
        public void asyncExec(Runnable work) {
            ui.add(work);
        }

        /** Waits its turn, as SWT's does. */
        @Override
        public void syncExec(Runnable work) {
            while (!ui.isEmpty()) {
                ui.poll().run();
            }
            work.run();
        }
    }
}
