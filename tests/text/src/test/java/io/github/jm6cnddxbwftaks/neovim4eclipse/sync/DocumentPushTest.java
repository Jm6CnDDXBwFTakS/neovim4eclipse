// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.LateAnswerException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Indentation;

/**
 * The attach push without Neovim or an editor: one fake records the calls of both sides in order,
 * so each test reads as "the push does these steps, in this order". Queued work is held until the
 * test runs it, as the session's input thread would run it later.
 */
class DocumentPushTest {

    private static final Indentation INDENT = new Indentation(false, 4, true);

    /** Both sides of the push, recording into one list. */
    private static class Fake implements DocumentPush.Neovim, DocumentPush.Mirror, DocumentPush.Caret {
        final List<String> calls = new ArrayList<>();
        final List<Runnable> queued = new ArrayList<>();
        /** The name of a step that throws. */
        String failing = "";
        /** The step that shows the document waits for this call, held up by a plug-in's handler. */
        CompletableFuture<Object> late;
        /** Whether the buffer was kept from a closed editor, with a last position to go to. */
        boolean reopened;
        /** The caret after each change of Neovim's that came meanwhile; none left: no change. */
        final Deque<CursorPos> movedCarets = new ArrayDeque<>();

        private void step(String name) throws Exception {
            calls.add(name);
            if (name.startsWith(failing) && !failing.isEmpty()) {
                throw new Exception(name + " failed (expected by the test)");
            }
        }

        @Override
        public void queue(Runnable work) {
            calls.add("queue");
            if (failing.equals("queue")) {
                throw new IllegalStateException("session closed");
            }
            queued.add(work);
        }

        @Override
        public void showDocumentBuffer(boolean jumped) throws Exception {
            step("showBuffer");
            if (late != null) {
                throw new LateAnswerException(late);
            }
        }

        /** Neovim's text of a file it changed before any editor showed it. */
        List<String> changedText;

        @Override
        public List<String> takeChangedText() {
            return changedText;
        }

        @Override
        public void takeNeovimText(List<String> lines) {
            calls.add("take " + lines);
        }

        @Override
        public void setIndentation(int tabWidth, Indentation indentation) throws Exception {
            step("indent " + tabWidth);
        }

        @Override
        public void fitScreen() throws Exception {
            step("fit screen");
        }

        @Override
        public void setCursor(int line1, int col0) throws Exception {
            step("cursor " + line1 + ":" + col0);
        }

        @Override
        public void takeCursorFromNeovim() {
            calls.add("take Neovim's cursor");
        }

        @Override
        public boolean goToLastPosition() throws Exception {
            if (!reopened) {
                return false;
            }
            step("last position");
            return true;
        }

        @Override
        public void pushDocumentToNeovim() {
            calls.add("push");
            if (failing.equals("push")) {
                throw new IllegalStateException("push failed (expected by the test)");
            }
        }

        @Override
        public void checkDocumentAgainstNeovim() {
            calls.add("compare");
        }

        @Override
        public void startRemoteListening() {
            calls.add("start listening");
        }

        @Override
        public void pushNotMade() {
            calls.add("not pushed");
        }

        @Override
        public void ignoreNeovimCursor() {
            calls.add("ignore cursor reports");
        }

        @Override
        public void followNeovimCursor() {
            calls.add("follow cursor reports");
        }

        @Override
        public CursorPos afterNeovimChange() {
            return movedCarets.poll();
        }

        /** The input thread gets to the queued work. */
        void runQueued() {
            List<Runnable> work = List.copyOf(queued);
            queued.clear();
            work.forEach(Runnable::run);
        }
    }

    private final Fake fake = new Fake();
    private final DocumentPush push = push(fake);

    /** A push that, held up by a plug-in, would be started again: recorded, not done. */
    private static DocumentPush push(Fake fake) {
        return new DocumentPush(fake, fake, fake, take -> fake.calls.add("again, take the cursor: " + take));
    }

    /**
     * A plug-in's handler waits while the document is shown: nothing is pushed into the buffer Neovim is
     * in, another file's, and once the handler is over the whole push is started again.
     */
    @Test
    void aShowHeldUpByAPluginIsDoneAgainOnceThatIsOver() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.late = new CompletableFuture<>();
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();
            assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "not pushed",
                    "follow cursor reports"), fake.calls);
            log.assertLogged(Level.WARNING, "A Neovim plug-in waits while the document is shown");

            fake.calls.clear();
            fake.late.complete(1001L);
            assertEquals(List.of("again, take the cursor: false"), fake.calls);
        }
    }

    /** Neovim's own change of a file no editor showed goes into the document before the push. */
    @Test
    void aTextNeovimChangedBeforeTheEditorIsTakenFirst() {
        fake.changedText = List.of("BAR");
        push.start(4, INDENT, 1, 0, true);
        fake.runQueued();
        int taken = fake.calls.indexOf("take [BAR]");
        assertEquals(taken + 1, fake.calls.indexOf("push"), fake.calls.toString());
    }

    /** The editor was left before its queued push ran: Neovim does not visit its buffer. */
    @Test
    void anEditorLeftBeforeItsPushRanIsNotShown() {
        Fake fake = new Fake() {
            @Override
            public boolean isClosed() {
                return true;
            }
        };
        push(fake).start(4, null, 1, 0, false);
        fake.calls.clear();
        fake.runQueued();
        assertEquals(List.of("follow"), fake.calls.stream().filter(c -> !c.equals("queue")).map(c -> c.startsWith("follow") ? "follow" : c).toList());
    }

    /** Until the last one asked for has ended, whether it ran or not: a text typed meanwhile may be in it. */
    @Test
    void aPushIsUnderWayUntilTheLastOneHasEnded() {
        assertFalse(push.isUnderWay());
        push.start(4, INDENT, 1, 0, false);
        push.start(4, INDENT, 1, 0, true);
        List<Runnable> work = List.copyOf(fake.queued);
        fake.queued.clear();
        work.get(0).run();
        assertTrue(push.isUnderWay(), "the second waits");
        work.get(1).run();
        assertFalse(push.isUnderWay());
    }

    @Test
    void theCaretStaysPutAtOnceAndTheRestWaitsForTheInputThread() {
        push.start(4, INDENT, 2, 3, false);

        assertEquals(List.of("ignore cursor reports", "queue"), fake.calls,
                "nothing reaches Neovim from the UI thread");
    }

    /**
     * Cursor reports are ignored until the cursor is placed: a new buffer reports line 1 when it is
     * shown, and the caret would go there and back, scrolling the editor (DocumentPush's comment).
     */
    @Test
    void theStepsRunInOrderAndTheCaretBecomesNeovimsCursor() {
        push.start(4, INDENT, 2, 3, false);
        fake.runQueued();

        assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                "start listening", "cursor 2:3", "follow cursor reports"), fake.calls);
    }

    /** A plug-in put a line above the text as the file opened: the caret moved along, and is read again. */
    @Test
    void neovimsCursorGoesWhereTheCaretIsAfterAChangeOfNeovims() {
        push.start(4, INDENT, 2, 3, false);
        fake.movedCarets.add(new CursorPos(3, 3));
        fake.runQueued();
        assertEquals(List.of("cursor 3:3"), cursorCalls());
    }

    /** One more such line after the caret was read, before the cursor was placed: it is placed again. */
    @Test
    void neovimsCursorIsPlacedAgainAfterAChangeOfNeovimsMeanwhile() {
        push.start(4, INDENT, 2, 3, false);
        fake.movedCarets.addAll(List.of(new CursorPos(3, 3), new CursorPos(4, 3)));
        fake.runQueued();
        assertEquals(List.of("cursor 3:3", "cursor 4:3"), cursorCalls());
    }

    /** A plug-in that answers each placing with a change does not keep the keys waiting. */
    @Test
    void neovimsCursorIsNotPlacedForEver() {
        push.start(4, INDENT, 2, 3, false);
        for (int line = 3; line < 20; line++) {
            fake.movedCarets.add(new CursorPos(line, 3));
        }
        fake.runQueued();
        assertEquals(DocumentPush.CURSOR_PLACINGS, cursorCalls().size());
    }

    private List<String> cursorCalls() {
        return fake.calls.stream().filter(c -> c.startsWith("cursor ")).toList();
    }

    /**
     * A file opened again, its buffer kept from its closed editor: Neovim's cursor goes where it was
     * left ({@code '"}), and the caret follows it instead of placing Neovim's cursor at the caret.
     */
    @Test
    void aReopenedFilesCaretGoesWhereItWasLeft() {
        fake.reopened = true;
        push.start(4, INDENT, 1, 0, false);
        fake.runQueued();

        assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                "start listening", "last position", "follow cursor reports", "take Neovim's cursor",
                "follow cursor reports"), fake.calls);
    }

    /** If that fails, the caret's own place is used, as for any other file. */
    @Test
    void aReopenedFileWhoseLastPositionFailsKeepsTheCaret() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.reopened = true;
            fake.failing = "last position";
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();

            assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                    "start listening", "last position", "cursor 2:3", "follow cursor reports"), fake.calls);
            log.assertLogged(Level.WARNING, "Could not put Neovim's cursor where the reopened file was left");
        }
    }

    /**
     * Neither side changed since the editor was detached: no push of what changed, but a comparison,
     * which writes only a drift no change explains (and reports it); the rest as always.
     */
    @Test
    void aDocumentInSyncWithItsBufferIsComparedNotPushedAgain() {
        Fake unchanged = new Fake() {
            @Override
            public long documentStamp() {
                return 42;
            }

            @Override
            public boolean bufferInSyncAt(long stamp) {
                return stamp == 42;
            }
        };
        push(unchanged).start(4, INDENT, 2, 3, false);
        unchanged.runQueued();

        assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen",
                "compare", "start listening", "cursor 2:3", "follow cursor reports"), unchanged.calls);
    }

    /**
     * The stamp is read when the push runs, not when it was queued: an Eclipse change made while the
     * push waited for the input thread is pushed.
     */
    @Test
    void aChangeWhileThePushWaitsInTheQueueIsPushed() {
        long[] stamp = { 42 };
        Fake changing = new Fake() {
            @Override
            public long documentStamp() {
                return stamp[0];
            }

            @Override
            public boolean bufferInSyncAt(long at) {
                return at == 42;
            }
        };
        push(changing).start(4, INDENT, 2, 3, false);
        stamp[0] = 43; // Eclipse changed the document meanwhile
        changing.runQueued();

        assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                "start listening", "cursor 2:3", "follow cursor reports"), changing.calls);
    }

    @Test
    void whenNeovimJumpedIntoTheFileTheCaretFollowsNeovimInstead() {
        push.start(4, INDENT, 2, 3, true);
        fake.runQueued();

        assertEquals(List.of("queue", "showBuffer", "indent 4", "fit screen", "push", "start listening",
                "take Neovim's cursor"), fake.calls);
    }

    @Test
    void aFailedBufferSwitchPushesNothingButListensAgain() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.failing = "showBuffer";
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();

            // No push: it would overwrite the buffer Neovim is in, another file's.
            assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "not pushed",
                    "follow cursor reports"), fake.calls);
            log.assertLogged(Level.SEVERE, "Could not switch Neovim to the document's buffer");
        }
    }

    @Test
    void aFailedIndentSettingDoesNotStopThePush() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.failing = "indent";
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();

            assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                    "start listening", "cursor 2:3", "follow cursor reports"), fake.calls);
            log.assertLogged(Level.WARNING, "Could not set Neovim's tab and indent options");
        }
    }

    /**
     * The screen is sized for the editor before the cursor is placed (see {@code DocumentPush},
     * step 3), and a failure there is only logged: the push and the cursor still go out.
     */
    @Test
    void aFailedScreenSizingDoesNotStopThePush() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.failing = "fit screen";
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();

            assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                    "start listening", "cursor 2:3", "follow cursor reports"), fake.calls);
            log.assertLogged(Level.WARNING, "Could not size Neovim's screen for the editor");
        }
    }

    @Test
    void aFailedPushStillListensAgain() {
        fake.failing = "push";
        push.start(4, INDENT, 2, 3, false);

        assertThrows(IllegalStateException.class, fake::runQueued); // the input thread logs it
        assertEquals(List.of("ignore cursor reports", "queue", "showBuffer", "indent 4", "fit screen", "push",
                "start listening", "follow cursor reports"), fake.calls, "the caret follows Neovim again");
    }

    @Test
    void aFailedCursorMoveIsOnlyLogged() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.failing = "cursor";
            push.start(4, INDENT, 2, 3, false);
            fake.runQueued();

            assertEquals(List.of("cursor 2:3", "follow cursor reports"),
                    fake.calls.subList(fake.calls.size() - 2, fake.calls.size()));
            log.assertLogged(Level.WARNING, "Failed to set Neovim cursor after push");
        }
    }

    @Test
    void whenThePushCannotBeQueuedListeningResumesAtOnce() {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            fake.failing = "queue";
            push.start(4, INDENT, 2, 3, false);

            assertEquals(List.of("ignore cursor reports", "queue", "not pushed",
                    "follow cursor reports"), fake.calls);
            log.assertLogged(Level.WARNING, "Document push could not be scheduled");
        }
    }
}
