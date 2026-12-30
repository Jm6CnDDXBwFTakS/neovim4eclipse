// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;

/**
 * Key routing without SWT or Neovim: a fake session records what the router queued, so each test
 * reads as "in this state, typing these keys sends these keys".
 */
class KeyRouterTest {

    /** A session that only holds state and records the calls made on it. */
    private static final class FakeNeovim implements KeyRouter.Neovim {
        boolean typing;
        boolean neovimDriven;
        boolean eclipseTypingReady = true;
        /** Neovim's report of an insert arrives right after the router has asked for the mode. */
        boolean insertReportedOnceAsked;
        final List<String> sent = new ArrayList<>();
        final List<InsertReplay.SyncPoint> leftInsert = new ArrayList<>();
        /** The key each leave of insert mode sent, beside its sync point in {@link #leftInsert}. */
        final List<String> leaveKeys = new ArrayList<>();
        /** Each sync point, as {@code key} after {@code sync}. */
        final List<String> synced = new ArrayList<>();
        final List<InsertReplay.SyncPoint> syncPoints = new ArrayList<>();
        /** Whether Ctrl-N and its like are Neovim's completion; false for Eclipse's Word Completion, the switch removed in 0.3.0. */
        boolean completesInNeovim;
        /** The keys of each completion started in Neovim. */
        final List<String> completed = new ArrayList<>();

        @Override
        public boolean isTypingMode() {
            boolean asked = typing;
            if (insertReportedOnceAsked) {
                insertReportedOnceAsked = false;
                typing = true;
            }
            return asked;
        }

        @Override
        public boolean isNeovimDrivenInsert() {
            return neovimDriven && typing;
        }

        @Override
        public boolean isEclipseTypingReady() {
            return eclipseTypingReady && typing;
        }

        @Override
        public void driveInsertFromNeovim() {
            neovimDriven = true;
        }

        @Override
        public void inputAsync(String keys) {
            sent.add(keys);
        }

        @Override
        public void leaveInsertModeAsync(InsertReplay.SyncPoint sync, String key) {
            eclipseTypingReady = false; // as the session does: keys until the mode change go to Neovim
            leftInsert.add(sync);
            leaveKeys.add(key);
        }

        @Override
        public void syncInsertThenInputAsync(InsertReplay.SyncPoint sync, String key) {
            eclipseTypingReady = false; // as the session does: the next key goes to Neovim
            syncPoints.add(sync);
            synced.add(key);
        }

        @Override
        public boolean completesInNeovim() {
            return completesInNeovim;
        }

        @Override
        public void completeInNeovimAsync(InsertReplay.SyncPoint sync, String keys) {
            eclipseTypingReady = false; // a sync point: the next key goes to Neovim
            neovimDriven = true; // and Neovim types until the completion ends
            syncPoints.add(sync);
            completed.add(keys);
        }

        /** Whether Neovim completes in an insert it gives back; set by the tests that need it. */
        boolean completing;
        /** How often a completion was ended for something to follow. */
        int ended;

        @Override
        public boolean isCompleting() {
            return completing;
        }

        @Override
        public void endCompletionThenAsync(Runnable after) {
            ended++;
            completing = false;
            after.run();
        }
    }

    private final FakeNeovim neovim = new FakeNeovim();
    private final KeyRouter router = new KeyRouter(neovim);

    /** Routes each key and returns, per key, whether the router consumed it. */
    private List<Boolean> type(String... keys) {
        List<Boolean> consumed = new ArrayList<>();
        for (String key : keys) {
            consumed.add(router.route(key));
        }
        return consumed;
    }

    /** Neovim completes after Ctrl-N, in an insert it gives back. */
    private void neovimCompletes() {
        neovim.typing = true;
        neovim.neovimDriven = true;
        neovim.completesInNeovim = true;
        neovim.completing = true;
    }

    /** Ctrl-X Ctrl-O while Neovim completes: the completion is ended, then Eclipse's content assist; Neovim gets neither key. */
    @Test
    void ctrlXCtrlOWhileNeovimCompletesEndsItAndRunsContentAssist() {
        neovimCompletes();
        List<KeyRouter.Completion> run = new ArrayList<>();
        router.setCompletion(run::add);
        assertEquals(List.of(true, true), type("<C-x>", "<C-o>"));
        assertEquals(List.of(), neovim.sent, "no key for Neovim's omni completion");
        assertEquals(1, neovim.ended);
        assertEquals(List.of(KeyRouter.Completion.CONTENT_ASSIST), run);
        assertFalse(router.isCtrlXPending());
    }

    /** Ctrl-X and another Ctrl letter while Neovim completes go to Neovim together; Ctrl-V and Ctrl-Q never. */
    @Test
    void ctrlXAndALetterWhileNeovimCompletesGoTogetherButNotCtrlV() {
        neovimCompletes();
        assertEquals(List.of(true, true), type("<C-x>", "<C-l>"));
        assertEquals(List.of("<C-x><C-l>"), neovim.sent);
        assertEquals(List.of(true, true, true, true), type("<C-x>", "<C-v>", "<C-x>", "<C-q>"));
        assertEquals(List.of("<C-x><C-l>"), neovim.sent, "command-line completion is not started");
        assertEquals(List.of(true, true, true, true), type("<C-x>", "s", "<C-x>", "<C-]>"));
        assertEquals(List.of("<C-x><C-l>", "<C-x>s", "<C-x><C-]>"), neovim.sent, "spelling and tags: no Ctrl letters, completions all the same");
        assertEquals(List.of(true, true), type("<C-x>", "<C-c>"));
        assertEquals("<C-c>", neovim.sent.get(neovim.sent.size() - 1), "Ctrl-C alone: it ends the insert");
    }

    /**
     * {@code ifirst} typed at once: Neovim reports the insert while the {@code s} is routed. Eclipse must
     * not type that letter, since it has no text of Neovim's for the insert yet: the others were lost.
     */
    @Test
    void anInsertReportedWhileAKeyIsRoutedLeavesTheKeyToNeovim() {
        neovim.eclipseTypingReady = false;
        assertEquals(List.of(true, true), type("i", "f"));
        neovim.insertReportedOnceAsked = true;
        assertEquals(List.of(true, true), type("s", "t"));
        assertEquals(List.of("i", "f", "s", "t"), neovim.sent);
    }

    /** In an insert Neovim types to its end (a recorded one) the keys go to Neovim as they are. */
    @Test
    void inAnInsertNeovimOwnsCtrlXGoesStraightToNeovim() {
        neovim.typing = true;
        neovim.neovimDriven = true;
        neovim.completesInNeovim = true;
        assertEquals(List.of(true, true), type("<C-x>", "<C-o>"));
        assertEquals(List.of("<C-x>", "<C-o>"), neovim.sent);
        assertEquals(0, neovim.ended);
    }

    @Test
    void normalModeKeysGoToNeovimAndAreConsumed() {
        assertEquals(List.of(true, true, true), type("d", "w", "<C-r>"));
        assertEquals(List.of("d", "w", "<C-r>"), neovim.sent);
    }

    @Test
    void insertModeLetsEclipseTypePrintableKeys() {
        neovim.typing = true;
        assertEquals(List.of(false, false), type("a", "<CR>"));
        assertEquals(List.of(), neovim.sent);
    }

    @Test
    void escInInsertModeLeavesWithTheSyncPoint() {
        neovim.typing = true;
        InsertReplay.SyncPoint sync = new InsertReplay.SyncPoint(null, 1, 3);
        router.setSyncPointSupplier(() -> sync);
        assertEquals(List.of(true), type("<Esc>"));
        assertEquals(1, neovim.leftInsert.size());
        assertSame(sync, neovim.leftInsert.get(0));
        assertEquals(List.of("<Esc>"), neovim.leaveKeys);
        assertEquals(List.of(), neovim.sent);
    }

    @Test
    void escWithoutASyncPointSupplierLeavesWithNone() {
        neovim.typing = true;
        type("<Esc>");
        assertEquals(1, neovim.leftInsert.size());
        assertEquals(null, neovim.leftInsert.get(0));
    }

    /**
     * {@code <Esc>:w<CR>} typed fast: Neovim reports Normal mode only once it handled the Esc, so the
     * keys after it arrive while the mode is still insert. They must go to Neovim, behind the Esc,
     * not be typed into the document by Eclipse.
     */
    @Test
    void keysAfterEscBeforeTheModeChangesGoToNeovim() {
        neovim.typing = true;
        assertEquals(List.of(true, true, true, true), type("<Esc>", ":", "w", "<CR>"));
        assertEquals(1, neovim.leftInsert.size());
        assertEquals(List.of(":", "w", "<CR>"), neovim.sent);
    }

    @Test
    void aKeyBeforeEclipseMayTypeHandsTheInsertToNeovim() {
        neovim.typing = true;
        neovim.eclipseTypingReady = false;
        assertEquals(List.of(true, true), type("a", "b"));
        assertTrue(neovim.neovimDriven);
        assertEquals(List.of("a", "b"), neovim.sent);
    }

    @Test
    void aNeovimDrivenInsertForwardsEveryKeyIncludingEsc() {
        neovim.typing = true;
        neovim.neovimDriven = true;
        assertEquals(List.of(true, true, true), type("x", ":", "<Esc>"));
        assertEquals(List.of("x", ":", "<Esc>"), neovim.sent);
        assertEquals(List.of(), neovim.leftInsert);
    }

    /**
     * Keys that once had rules of their own ({@code :} and {@code /} opened the box, {@code q} was
     * tracked as a recording, {@code Z} was held back for {@code ZZ}) now simply go to Neovim, in
     * order: Neovim decides what they mean, and the box opens when Neovim opens its command line.
     */
    @Test
    void promptRecordingAndZKeysGoToNeovimInOrder() {
        assertEquals(List.of(true, true, true, true, true, true, true),
                type(":", "/", "?", "q", "a", "Z", "Z"));
        assertEquals(List.of(":", "/", "?", "q", "a", "Z", "Z"), neovim.sent);
    }

    /** {@code f:} typed fast: both keys go to Neovim, which takes the {@code :} as the argument of {@code f}. */
    @Test
    void anArgumentKeyGoesToNeovimLikeAnyOther() {
        type("f", ":");
        assertEquals(List.of("f", ":"), neovim.sent);
    }

    @Test
    void ctrlLettersGivenToEclipseAreLeftAlone() {
        router.setCtrlKeyFilter(letter -> letter != 'w');
        assertEquals(List.of(false, true), type("<C-w>", "<C-o>"));
        assertEquals(List.of("<C-o>"), neovim.sent);
    }

    /** In an insert Neovim drives, every key is text for it, even a Ctrl key given to Eclipse. */
    @Test
    void aNeovimDrivenInsertForwardsCtrlLettersGivenToEclipse() {
        router.setCtrlKeyFilter(letter -> letter != 'w');
        neovim.typing = true;
        neovim.neovimDriven = true;
        assertEquals(List.of(true), type("<C-w>"));
        assertEquals(List.of("<C-w>"), neovim.sent);
    }

    // ---- sync points: a Ctrl key Neovim handles while Eclipse types (INSERT_CTRL_KEYS.md, section 2) ----

    @Test
    void aCtrlLetterGivenToNeovimForInsertIsASyncPoint() {
        neovim.typing = true;
        InsertReplay.SyncPoint sync = new InsertReplay.SyncPoint(null, 1, 7);
        router.setSyncPointSupplier(() -> sync);
        router.setInsertCtrlKeyFilter(letter -> letter == 'w');
        assertEquals(List.of(true), type("<C-w>"));
        assertEquals(List.of("<C-w>"), neovim.synced);
        assertSame(sync, neovim.syncPoints.get(0));
        assertEquals(List.of(), neovim.sent, "not a plain key: the typed text goes first");
    }

    @Test
    void insertCtrlLettersLeftToEclipseAreLeftAlone() {
        neovim.typing = true;
        router.setInsertCtrlKeyFilter(letter -> letter == 'w');
        assertEquals(List.of(false), type("<C-v>"));
        assertEquals(List.of(), neovim.synced);
        assertEquals(List.of(), neovim.sent);
    }

    /** No letter goes to Neovim in insert mode until the editor chooses them. */
    @Test
    void byDefaultNoInsertCtrlLetterIsASyncPoint() {
        neovim.typing = true;
        assertEquals(List.of(false), type("<C-w>"));
        assertEquals(List.of(), neovim.synced);
    }

    /** {@code Ctrl-W} then {@code x} typed at once: the x goes to Neovim after the Ctrl-W, never before it. */
    @Test
    void aKeyRightAfterASyncPointGoesToNeovimInOrder() {
        neovim.typing = true;
        router.setInsertCtrlKeyFilter(letter -> letter == 'w');
        assertEquals(List.of(true, true), type("<C-w>", "x"));
        assertEquals(List.of("<C-w>"), neovim.synced);
        assertEquals(List.of("x"), neovim.sent);
        assertTrue(neovim.neovimDriven);
    }

    @Test
    void aBoundKeyInAnInsertEclipseTypesIsASyncPoint() {
        neovim.typing = true;
        router.setInsertCtrlKeyFilter(letter -> letter == 'u');
        router.routeBound("<C-u>");
        assertEquals(List.of("<C-u>"), neovim.synced);
    }

    /**
     * Ctrl+W ticked for Normal only, i then Ctrl+W typed fast: the normal-mode binding was still on.
     * The letter is Eclipse's in insert mode, so Eclipse's own command for it runs, not a sync point.
     */
    @Test
    void aBoundKeyEclipseOwnsInInsertModeRunsEclipsesCommand() {
        List<String> eclipse = new ArrayList<>();
        router.setEclipseBinding(eclipse::add);
        neovim.typing = true;
        router.routeBound("<C-w>");
        assertEquals(List.of("<C-w>"), eclipse);
        assertEquals(List.of(), neovim.synced);
        assertEquals(List.of(), neovim.sent);
    }

    @Test
    void aBoundKeyOutsideAnInsertEclipseTypesIsAPlainKey() {
        router.setCtrlKeyFilter(letter -> false);
        router.routeBound("<C-f>");
        neovim.typing = true;
        neovim.neovimDriven = true;
        router.routeBound("<C-o>");
        assertEquals(List.of("<C-f>", "<C-o>"), neovim.sent);
        assertEquals(List.of(), neovim.synced);
    }

    // ---- special keys: Eclipse's completions, Ctrl-C (INSERT_CTRL_KEYS.md, section 6) ----

    private final List<KeyRouter.Completion> completions = new ArrayList<>();

    private void eclipseTypes(String insertLetters) {
        neovim.typing = true;
        router.setInsertCtrlKeyFilter(letter -> insertLetters.indexOf(letter) >= 0);
        router.setCompletion(completions::add);
    }

    /**
     * Ctrl-N starts Neovim's completion through a sync point, so Neovim has the typed text to
     * complete; the keys after it are Neovim's, the Ctrl-P too, until the completion ends.
     */
    @Test
    void ctrlNStartsNeovimsCompletionAndTheKeysAfterItGoToNeovim() {
        eclipseTypes("np");
        neovim.completesInNeovim = true;
        InsertReplay.SyncPoint sync = new InsertReplay.SyncPoint(null, 1, 2, 1);
        router.setSyncPointSupplier(() -> sync);
        assertEquals(List.of(true, true, true, true), type("<C-n>", "<C-p>", "<C-y>", "("));
        assertEquals(List.of("<C-n>"), neovim.completed);
        assertEquals(List.of(sync), neovim.syncPoints);
        assertEquals(List.of("<C-p>", "<C-y>", "("), neovim.sent);
        assertEquals(List.of(), completions, "not Eclipse's Word Completion");
    }

    /** Ctrl-X and the key that names the kind reach Neovim together: it then does what Vim does. */
    @Test
    void ctrlXWithItsKeyStartsNeovimsCompletion() {
        eclipseTypes("x");
        neovim.completesInNeovim = true;
        assertFalse(router.isCtrlXPending());
        assertEquals(List.of(true), type("<C-x>"));
        assertTrue(router.isCtrlXPending(), "the editor gives Neovim every Ctrl letter now");
        assertEquals(List.of(true), type("<C-l>"));
        assertFalse(router.isCtrlXPending());
        assertEquals(List.of("<C-x><C-l>"), neovim.completed);
        assertEquals(List.of(), neovim.sent);
    }

    /** Ctrl-X Ctrl-N is Vim's completion from this file: Neovim's too, with its Ctrl-X. */
    @Test
    void ctrlXCtrlNIsNeovimsWithItsCompletion() {
        eclipseTypes("x");
        neovim.completesInNeovim = true;
        type("<C-x>", "<C-n>");
        assertEquals(List.of("<C-x><C-n>"), neovim.completed);
        assertEquals(List.of(), completions);
    }

    /** Content assist stays Eclipse's: Ctrl-X Ctrl-O does not reach Neovim, whose omni completion knows no Java. */
    @Test
    void ctrlXCtrlOStaysContentAssistWithNeovimsCompletion() {
        eclipseTypes("xo");
        neovim.completesInNeovim = true;
        type("<C-x>", "<C-o>");
        assertEquals(List.of(KeyRouter.Completion.CONTENT_ASSIST), completions);
        assertEquals(List.of(), neovim.completed);
    }

    /** Ctrl-X then a plain key: the key is typed as usual, and Neovim never hears of the Ctrl-X. */
    @Test
    void ctrlXThenAPlainKeyIsThatKeyWithNeovimsCompletionToo() {
        eclipseTypes("x");
        neovim.completesInNeovim = true;
        assertEquals(List.of(true, false), type("<C-x>", "a"));
        assertEquals(List.of(), neovim.completed);
        assertEquals(List.of(), neovim.sent);
    }

    /**
     * Ctrl-X pressed by mistake, then Ctrl-C: it ends the insert by the route Esc takes (Eclipse's
     * text handed over first), and Neovim gets its own Ctrl-C, not a Ctrl-X then Ctrl-C.
     */
    @Test
    void ctrlXThenCtrlCEndsTheInsertByEscsRouteWithItsOwnKey() {
        eclipseTypes("xc");
        neovim.completesInNeovim = true;
        type("<C-x>", "<C-c>");
        assertEquals(1, neovim.leftInsert.size());
        assertEquals(List.of("<C-c>"), neovim.leaveKeys);
        assertEquals(List.of(), neovim.completed);
    }

    /** With Neovim's list turned off, Ctrl-N and Ctrl-P run Eclipse's Word Completion instead. */
    @Test
    void ctrlNAndCtrlPRunWordCompletion() {
        eclipseTypes("np");
        assertEquals(List.of(true, true), type("<C-n>", "<C-p>"));
        assertEquals(List.of(KeyRouter.Completion.WORD, KeyRouter.Completion.WORD), completions);
        assertEquals(List.of(), neovim.synced);
        assertEquals(List.of(), neovim.sent);
    }

    @Test
    void ctrlXCtrlORunsContentAssist() {
        eclipseTypes("xo");
        assertEquals(List.of(true, true), type("<C-x>", "<C-o>"));
        assertEquals(List.of(KeyRouter.Completion.CONTENT_ASSIST), completions);
        assertEquals(List.of(), neovim.synced, "not Ctrl-O's one normal command");
    }

    /** Ctrl-X then Ctrl-N, as Vim's keyword completion: Word Completion too. */
    @Test
    void ctrlXCtrlNRunsWordCompletion() {
        eclipseTypes("x");
        assertEquals(List.of(true, true), type("<C-x>", "<C-n>"));
        assertEquals(List.of(KeyRouter.Completion.WORD), completions);
    }

    /** Only the very next key: Ctrl-X then a letter is typed as usual, and a later Ctrl-O is Ctrl-O again. */
    @Test
    void ctrlXChoosesOnlyTheNextKey() {
        eclipseTypes("xo");
        assertEquals(List.of(true, false, true), type("<C-x>", "a", "<C-o>"));
        assertEquals(List.of(), completions);
        assertEquals(List.of("<C-o>"), neovim.synced);
    }

    /** Ctrl-X Ctrl-O works also when the Ctrl-O came through its key binding. */
    @Test
    void ctrlXThenABoundCtrlORunsContentAssist() {
        eclipseTypes("x");
        type("<C-x>");
        router.routeBound("<C-o>");
        assertEquals(List.of(KeyRouter.Completion.CONTENT_ASSIST), completions);
    }

    /** Ctrl-X, then a key Eclipse's binding took (Ctrl-N's Word Completion): a later Ctrl-O is Ctrl-O again. */
    @Test
    void aCommandEclipseRanEndsAPendingCtrlX() {
        eclipseTypes("xo");
        type("<C-x>");
        router.cancelCtrlX(); // the editor: another command ran
        type("<C-o>");
        assertEquals(List.of(), completions);
        assertEquals(List.of("<C-o>"), neovim.synced);
    }

    /**
     * Ctrl-C ends the insert by the route Esc takes, with the sync point, but Neovim gets its own
     * {@code <C-c>}: so {@code 3ihi} then Ctrl-C leaves one {@code hi}, as in a terminal.
     */
    @Test
    void ctrlCEndsTheInsertByEscsRouteWithItsOwnKey() {
        eclipseTypes("c");
        InsertReplay.SyncPoint sync = new InsertReplay.SyncPoint(null, 1, 3);
        router.setSyncPointSupplier(() -> sync);
        assertEquals(List.of(true), type("<C-c>"));
        assertEquals(List.of(sync), neovim.leftInsert);
        assertEquals(List.of("<C-c>"), neovim.leaveKeys);
        assertEquals(List.of(), neovim.synced);
    }

    /** In an insert Neovim drives, Neovim types: the keys are its own there, Eclipse cannot complete. */
    @Test
    void inAnInsertNeovimDrivesTheSpecialKeysGoToNeovim() {
        eclipseTypes("npxc");
        neovim.neovimDriven = true;
        type("<C-n>", "<C-x>", "<C-c>");
        assertEquals(List.of("<C-n>", "<C-x>", "<C-c>"), neovim.sent);
        assertEquals(List.of(), completions);
    }

    /** An emoji comes as two key presses, its UTF-16 halves; Neovim gets one key, not two it would read as {@code ??}. */
    @Test
    void anEmojisTwoHalvesReachNeovimAsOneKey() {
        assertEquals(List.of(true, true, true), type("r", "\uD83D", "\uDE00"));
        assertEquals(List.of("r", "😀"), neovim.sent);
    }

    /** Eclipse types: both halves are left to the widget, also when Neovim reports another mode between them. */
    @Test
    void anEmojiEclipseTypesIsLeftToItWhole() {
        neovim.typing = true;
        assertEquals(List.of(false), type("\uD83D"));
        neovim.typing = false; // a plug-in's stopinsert is reported right now
        assertEquals(List.of(false), type("\uDE00"));
        assertEquals(List.of(), neovim.sent);
    }

    /** Neovim's first half stays Neovim's when Eclipse is given the insert between the two. */
    @Test
    void anEmojiNeovimTypesStaysNeovimsWhenEclipseMayTypeMeanwhile() {
        neovim.typing = true;
        neovim.eclipseTypingReady = false;
        assertEquals(List.of(true), type("\uD83D"));
        neovim.neovimDriven = false; // the hand-back
        neovim.eclipseTypingReady = true;
        assertEquals(List.of(true), type("\uDE00"));
        assertEquals(List.of("😀"), neovim.sent);
        assertTrue(neovim.neovimDriven, "the keys behind it wait for it in Neovim");
    }

    /** A half without its other one is no character: it is dropped, and the keys around it are not harmed. */
    @Test
    void aLoneHalfNeverReachesNeovim() {
        assertEquals(List.of(true, true, true, true), type("\uD83D", "x", "\uDE00", "y"));
        assertEquals(List.of("x", "y"), neovim.sent);
        assertEquals(List.of(true, true, true), type("\uD83D", "\uD842", "\uDFB7"));
        assertEquals(List.of("x", "y", "𠮷"), neovim.sent, "a new first half takes the place of the old one");
    }

    /** A key that is not sent as it is (Esc in an insert Eclipse types) ends the wait too. */
    @Test
    void aHalfDoesNotWaitPastAnEsc() {
        assertEquals(List.of(true), type("\uD83D"));
        neovim.typing = true;
        assertEquals(List.of(true), type("<Esc>"));
        neovim.typing = false;
        assertEquals(List.of(true), type("\uDE00"));
        assertEquals(List.of(), neovim.sent);
    }

    /** Ctrl-X while Neovim completes is kept back and goes with the key behind it: with the whole emoji. */
    @Test
    void anEmojiAfterCtrlXWhileNeovimCompletesGoesWithIt() {
        neovimCompletes();
        assertEquals(List.of(true, true, true), type("<C-x>", "\uD83D", "\uDE00"));
        assertEquals(List.of("<C-x>😀"), neovim.sent);
    }
}
