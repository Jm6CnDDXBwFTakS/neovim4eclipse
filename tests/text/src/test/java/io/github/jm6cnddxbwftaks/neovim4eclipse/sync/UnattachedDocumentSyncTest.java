// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.LateAnswerException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.BufferSynchronizerTest.HeldUi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.UnattachedDocumentSync.NeovimText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;

/**
 * {@link UnattachedDocumentSync} against a real JFace {@link Document} and a fake
 * {@link DocumentBufferPort}: a document whose editor is in the background, and Neovim (or Eclipse)
 * changing it. Queued input-thread work runs when the test says so; Neovim's changes are delivered
 * by calling the registered listener, as the session does on its RPC thread.
 */
class UnattachedDocumentSyncTest {

    /** Records pushes and queued work; delivers Neovim's changes on demand. */
    static final class FakeDocumentBufferPort implements DocumentBufferPort {
        final List<List<String>> pushed = new ArrayList<>();
        final List<Runnable> queued = new ArrayList<>();
        boolean failing;
        boolean holding;
        /** What Neovim's {@code 'fileformat'} was set to, in order. */
        final List<LineEndings.Format> formats = new ArrayList<>();

        @Override
        public void setFileFormat(DocumentBuffer buffer, LineEndings.Format format) {
            formats.add(format);
        }

        /** Runs once, as a push is on its way: it has read the document, and Neovim has not got it yet. */
        Runnable duringPush;
        /** How many pushes are not answered in time: Neovim is busy, and gets them later. */
        int unanswered;
        /** The answers to those, for a test that lets them come. */
        final List<Runnable> lateAnswers = new ArrayList<>();
        /** The answer to one of those comes at once, just as the push has given up. */
        boolean answersAsThePushGivesUp;
        /** The buffers made for documents in the background. */
        final List<DocumentBuffer> opened = new ArrayList<>();
        /** A plug-in's handler waits as a buffer is made, until this call is over; {@code null}: none does. */
        CompletableFuture<Object> handlerWaits;

        @Override
        public void openDocumentBuffer(DocumentBuffer buffer) {
            if (handlerWaits != null && !handlerWaits.isDone()) {
                throw new LateAnswerException(handlerWaits);
            }
            opened.add(buffer);
        }

        @Override
        public boolean isHoldingDocumentWork() {
            return holding;
        }
        final Map<DocumentBuffer, Consumer<BufferChange>> listeners = new HashMap<>();

        @Override
        public boolean setDocumentBufferLines(DocumentBuffer buffer, List<String> lines, Runnable written)
                throws TimeoutException {
            if (failing) {
                throw new IllegalStateException("Neovim is busy");
            }
            if (duringPush != null) {
                Runnable during = duringPush;
                duringPush = null;
                during.run();
            }
            pushed.add(List.copyOf(lines));
            if (unanswered > 0) {
                unanswered--;
                if (answersAsThePushGivesUp) {
                    written.run();
                } else {
                    lateAnswers.add(written);
                }
                throw new TimeoutException();
            }
            written.run();
            return true;
        }

        @Override
        public void runAsync(String what, Runnable work) {
            queued.add(work);
        }

        @Override
        public void addUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener) {
            listeners.put(buffer, listener);
        }

        @Override
        public void removeUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener) {
            listeners.remove(buffer, listener);
        }

        void runQueued() {
            List<Runnable> work = new ArrayList<>(queued);
            queued.clear();
            work.forEach(Runnable::run);
        }

        void neovimChanged(DocumentBuffer buffer, BufferChange change) {
            Consumer<BufferChange> listener = listeners.get(buffer);
            if (listener != null) {
                listener.accept(change);
            }
        }
    }

    private final IDocument document = new Document("alpha\nbeta\ngamma\n");
    private final DocumentBuffer buffer = new DocumentBuffer("/ws/a.txt");
    private final FakeDocumentBufferPort neovim = new FakeDocumentBufferPort();
    private final UnattachedDocumentSync sync =
            new UnattachedDocumentSync(document, buffer, neovim, UiExecutor.IMMEDIATE);

    @AfterEach
    void close() {
        sync.close();
    }

    /** After Restart Neovim: the new one gets a background document as it is when the push runs, not as it was queued. */
    @Test
    void aDocumentOpenedInTheBackgroundGetsItsBufferThenItsText() throws Exception {
        sync.start();
        sync.open();
        assertEquals(List.of(), neovim.opened, "nothing on the UI thread");
        document.replace(0, 5, "ALPHA"); // a refactoring, before Neovim is asked
        neovim.runQueued();
        assertEquals(List.of(buffer), neovim.opened);
        assertEquals(List.of("ALPHA", "beta", "gamma"), neovim.pushed.get(0));
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // :cfdo s/beta/BETA/
        assertEquals("ALPHA\nBETA\ngamma\n", document.get(), "and its changes reach the document");
    }

    /** The editor came to the front first: its attach loads the text, amid whose insert no push of this may come. */
    @Test
    void aDocumentShownBeforeItIsOpenedInTheBackgroundIsLeftToItsEditor() {
        sync.start();
        sync.open();
        sync.attach();
        neovim.runQueued();
        assertEquals(List.of(), neovim.pushed);
    }

    @Test
    void aDocumentClosedBeforeItIsOpenedInTheBackgroundGetsNoBuffer() {
        sync.start();
        sync.open();
        sync.close();
        neovim.runQueued();
        assertEquals(List.of(), neovim.opened);
        assertEquals(List.of(), neovim.pushed);
    }

    @Test
    void aDocumentRenamedBeforeItIsOpenedInTheBackgroundIsOpenedAllTheSame() {
        sync.start();
        sync.open();
        try (UnattachedDocumentSync renamed = sync.moveTo(new Document("moved\n"))) {
            neovim.runQueued();
            assertEquals(List.of(buffer), neovim.opened);
            assertTrue(neovim.pushed.contains(List.of("moved")), neovim.pushed.toString());
        }
    }

    /** A plug-in's BufNew handler with a vim.wait: asked again once it is over, and the input thread goes on meanwhile. */
    @Test
    void aBufferAPluginHoldsUpIsOpenedOnceThatIsOver() {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            CompletableFuture<Object> call = new CompletableFuture<>();
            neovim.handlerWaits = call;
            sync.start();
            sync.open();
            neovim.runQueued();
            assertEquals(List.of(), neovim.queued, "not asked again while it waits");
            call.complete("made");
            neovim.runQueued();
            assertEquals(List.of(buffer), neovim.opened);
            assertEquals(1, neovim.pushed.size());
            log.assertLogged(Level.WARNING, "A Neovim plug-in waits");
        }
    }

    @Test
    void neovimsChangeIsAppliedToTheDocumentAndNotPushedBack() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // :bufdo s/beta/BETA/

        assertEquals("alpha\nBETA\ngamma\n", document.get());
        assertEquals(List.of(), neovim.queued, "the change came from Neovim");
    }

    /**
     * {@code :bufdo s/^/\=nr2char(13)/} on line 1: Neovim's line {@code "\rbeta"} is two lines in
     * Eclipse, so Neovim gets the split lines back and both count the same lines.
     */
    @Test
    void aCarriageReturnInsideALineIsPushedBackSplit() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("\rbeta")));
        assertEquals("alpha\n\rbeta\ngamma\n", document.get());
        assertEquals(4, FinalNewlines.neovimLineCount(document, true));

        neovim.runQueued();

        assertEquals(List.of(List.of("alpha", "", "beta", "gamma")), neovim.pushed);
    }

    /**
     * {@code :bufdo %s/^/\=nr2char(13)/} sends one change per line before the push runs; each has
     * Neovim's numbers, which the split lines above it no longer match in Eclipse.
     */
    @Test
    void changesBeforeThePushLandOnTheLinesBelowASplitOne() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("\ralpha")));
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("\rgamma"))); // Neovim's line 2
        assertEquals("\ralpha\nbeta\n\rgamma\n", document.get());

        neovim.runQueued();

        assertEquals(List.of(List.of("", "alpha", "beta", "", "gamma")), neovim.pushed);
    }

    /**
     * {@code :bufdo %s/$/\=nr2char(13)/}: a {@code \r} added at the end of Neovim's line 0, before
     * the document's {@code \n}. Whether the document then counts one line or two depends on how its
     * text got there (SplitLines.correct asks it), so the next change, Neovim's line 1, before the
     * push, still lands on "beta", not a line lower.
     */
    @Test
    void aCarriageReturnAtALinesEndIsCountedAsTheDocumentCountsIt() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("alpha\r")));
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // Neovim's line 1
        assertEquals("alpha\r\nBETA\ngamma\n", document.get());
    }

    @Test
    void aFullBufferFromNeovimIsAppliedAsTheSmallestEdit() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(0, -1, List.of("alpha", "beta", "delta")));

        assertEquals("alpha\nbeta\ndelta\n", document.get(), "the final line break is kept");
    }

    /**
     * Applied later on the UI thread, not waited for: the RPC thread goes on reading (the
     * {@code BufEnter}s of {@code :bufdo} are behind the changes), and the order is kept.
     */
    @Test
    void neovimsChangesWaitForTheUiThreadInOrder() {
        HeldUi ui = new HeldUi();
        UnattachedDocumentSync held = new UnattachedDocumentSync(document, buffer, neovim, ui);
        held.start();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("one")));
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("two")));
        assertEquals("alpha\nbeta\ngamma\n", document.get());

        ui.runHeld();

        assertEquals("two\nbeta\ngamma\n", document.get());
        held.close();
    }

    @Test
    void eclipsesChangesArePushedAsOne() throws Exception {
        sync.start();
        document.replace(0, 5, "ALPHA"); // a rename refactoring touches the file twice
        document.replace(11, 5, "GAMMA");
        assertEquals(1, neovim.queued.size(), "coalesced");

        neovim.runQueued();

        assertEquals(List.of(List.of("ALPHA", "beta", "GAMMA")), neovim.pushed);
    }

    /** {@code :bufdo set ff=dos | 2s/b/B/}: as for the attached document, {@link BufferSynchronizerTest}. */
    @Test
    void neovimsChangeRightAfterAConversionIsKept() {
        sync.start();
        sync.setFileFormat(LineEndings.Format.DOS);
        assertEquals(List.of(), neovim.queued, "nothing Neovim lacks");
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("Beta")));
        assertEquals("alpha\r\nBeta\r\ngamma\r\n", document.get());
    }

    /**
     * Eclipse's Undo of a conversion, in a file that had both kinds: {@code 'fileformat'}, and with it a new line, is
     * the first line's again, though line 2 still ends as converted.
     */
    @Test
    void theFirstLinesEndPutBackIsTheFilesAgain() throws Exception {
        document.set("alpha\nbeta\r\ngamma\n");
        sync.start();
        sync.setFileFormat(LineEndings.Format.DOS);
        document.replace(document.getLineOffset(3) - 2, 2, "\n");
        assertEquals(LineEndings.Format.DOS, neovim.formats.get(neovim.formats.size() - 1));
        document.replace(5, 2, "\n");
        assertEquals("alpha\nbeta\r\ngamma\n", document.get());
        assertEquals(LineEndings.Format.UNIX, neovim.formats.get(neovim.formats.size() - 1));
        neovim.neovimChanged(buffer, new BufferChange(1, 1, List.of("new")));
        assertEquals("alpha\nnew\nbeta\r\ngamma\n", document.get());
    }

    /** The same with a lone {@code \r} on line 1, which neither the conversion to {@code mac} nor its Undo touches. */
    @Test
    void anUndoThatLeavesTheFirstLineAloneGivesTheFormatBack() throws Exception {
        document.set("a\rb\nc\n");
        sync.start();
        sync.setFileFormat(LineEndings.Format.MAC);
        assertEquals("a\rb\rc\r", document.get());
        document.replace(5, 1, "\n");
        document.replace(3, 1, "\n");
        assertEquals("a\rb\nc\n", document.get());
        assertEquals(LineEndings.Format.UNIX, neovim.formats.get(neovim.formats.size() - 1));
    }

    /** Set while it is not known which document the buffer belongs to: the new one is converted, with what came before. */
    @Test
    void aFormatSetDuringARenameGoesToTheNewDocument() {
        sync.start();
        sync.hold();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA")));
        sync.setFileFormat(LineEndings.Format.DOS);
        assertEquals("alpha\nbeta\ngamma\n", document.get());
        IDocument fresh = new Document("alpha\nbeta\ngamma\n");
        try (UnattachedDocumentSync next = sync.moveTo(fresh)) {
            assertEquals("alpha\r\nBETA\r\ngamma\r\n", fresh.get());
        }
    }

    /**
     * Neovim changes a line while a push is on its way, which writes over it: the document has the change,
     * and gets it back to Neovim with another push. One more, not one after the other.
     */
    @Test
    void aChangeDuringAPushIsGivenBackToNeovim() throws Exception {
        sync.start();
        document.replace(0, 5, "ALPHA");
        neovim.duringPush = () -> neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));
        neovim.runQueued();
        assertEquals("ALPHA\nbeta\nGAMMA\n", document.get());

        neovim.runQueued();

        assertEquals(List.of(List.of("ALPHA", "beta", "gamma"), List.of("ALPHA", "beta", "GAMMA")), neovim.pushed);
        assertEquals(List.of(), neovim.queued, "nothing came during the second");
    }

    /** A change before the push read the document is in what it sends. */
    @Test
    void aChangeBeforeAPushNeedsNoOther() throws Exception {
        sync.start();
        document.replace(0, 5, "ALPHA");
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));

        neovim.runQueued();

        assertEquals(List.of(List.of("ALPHA", "beta", "GAMMA")), neovim.pushed);
        assertEquals(List.of(), neovim.queued);
    }

    /**
     * Neovim changes a line and is then busy for longer than a push waits. The push arrives all the same,
     * later, over that change, which the document gets meanwhile: another push follows. After five without
     * an answer none does, until the next change.
     */
    @Test
    void aPushThatIsNotAnsweredInTimeIsFollowedByAnother() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 5, "ALPHA");
            neovim.unanswered = 1;
            neovim.runQueued();
            neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));

            neovim.runQueued();

            assertEquals(List.of(List.of("ALPHA", "beta", "gamma"), List.of("ALPHA", "beta", "GAMMA")), neovim.pushed);
            assertEquals(List.of(), neovim.queued);

            neovim.pushed.clear();
            neovim.unanswered = Integer.MAX_VALUE; // it hangs
            document.replace(0, 5, "alpha");
            for (int i = 0; i < 10; i++) {
                neovim.runQueued();
            }
            assertEquals(5, neovim.pushed.size());
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * The editor comes back before the second push runs. The attach pushes the document, and the keys after
     * it may have begun an insert, whose text Neovim gets at its end: the second push would bring it early.
     */
    @Test
    void theSecondPushIsLeftToTheAttach() throws Exception {
        sync.start();
        document.replace(0, 5, "ALPHA");
        neovim.duringPush = () -> neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));
        neovim.runQueued();
        assertFalse(buffer.isInSyncAt(BufferSynchronizer.stampOf(document)), "so the attach pushes");
        sync.attach();
        document.replace(0, 5, "typed");

        neovim.runQueued();

        assertEquals(List.of(List.of("ALPHA", "beta", "gamma")), neovim.pushed);
    }

    @Test
    void whileAttachedTheSynchronizerPushesAndDetachingPushesOnce() throws Exception {
        sync.start();
        sync.attach();
        document.replace(0, 5, "typed");
        assertEquals(List.of(), neovim.queued, "BufferSynchronizer's job while attached");

        sync.detach(NeovimText.BEHIND);
        neovim.runQueued();

        assertEquals(List.of(List.of("typed", "beta", "gamma")), neovim.pushed,
                "e.g. text typed in insert mode that Neovim had not been sent");
    }

    /**
     * The detach push records the document's stamp: attached again with nothing changed, the editor
     * skips its push (DocumentPush). An Eclipse change moves the stamp.
     */
    @Test
    void theDetachPushRecordsTheStampTheBufferEquals() throws Exception {
        sync.start();
        sync.attach();
        sync.detach(NeovimText.BEHIND);
        neovim.runQueued();
        long stamp = BufferSynchronizer.stampOf(document);
        assertTrue(buffer.isInSyncAt(stamp));

        sync.attach();
        document.replace(0, 5, "typed");
        assertFalse(buffer.isInSyncAt(BufferSynchronizer.stampOf(document)), "changed while attached");
    }

    /** A macro's {@code jdd} on {@link #document}: the whole text, and the line it changed. */
    private static BufferChange macroDeletedBeta() {
        return new BufferChange(0, -1, List.of("alpha", "gamma"), null, new BufferChange(1, 2, List.of()));
    }

    /** The editor was left while a macro waited for a key; Eclipse had changed nothing Neovim lacks. */
    @Test
    void aMacroThatEndsAfterItsEditorWasLeftIsApplied() {
        sync.start();
        sync.attach();
        sync.detach(NeovimText.CURRENT);
        neovim.neovimChanged(buffer, macroDeletedBeta());
        assertEquals("alpha\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("alpha", "gamma")), neovim.pushed);
    }

    /**
     * Eclipse put a line on top before the editor was left, or after it, and Neovim has not got it: the
     * line numbers of the macro's change, and of any that follows it, are not the document's. Applied, the
     * macro would delete "alpha". Once Neovim has the text, its changes are applied again.
     */
    @Test
    void aMacroThatEndsAfterItsEditorWasLeftDeletesNoOtherLine() throws Exception {
        sync.start();
        for (boolean before : new boolean[] { true, false }) {
            document.set("alpha\nbeta\ngamma\n");
            sync.attach();
            if (before) {
                document.replace(0, 0, "top\n");
            }
            sync.detach(before ? NeovimText.BEHIND : NeovimText.CURRENT);
            if (!before) {
                document.replace(0, 0, "top\n");
            }
            neovim.neovimChanged(buffer, macroDeletedBeta());
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("GAMMA"))); // a timer's
            assertEquals("top\nalpha\nbeta\ngamma\n", document.get());
            neovim.runQueued();
            assertEquals(List.of("top", "alpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));

            neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("TOP")));
            assertEquals("TOP\nalpha\nbeta\ngamma\n", document.get());
        }
    }

    /**
     * The user comes back to the editor before the macro ends: its attach is held, so the macro's change
     * still comes here. Eclipse's line on top, put there after coming back, is not taken out by it; and
     * with no change of Eclipse's the macro's is applied, though the editor is left a second time.
     */
    @Test
    void aMacroThatEndsBeforeItsEditorFollowsNeovimAgainTakesNoTextOut() throws Exception {
        sync.start();
        for (boolean edited : new boolean[] { true, false }) {
            document.set("alpha\nbeta\ngamma\n");
            sync.attach();
            sync.detach(NeovimText.CURRENT);
            sync.attach();
            if (edited) {
                document.replace(0, 0, "top\n");
            } else {
                sync.detach(NeovimText.NOT_FOLLOWED);
            }
            neovim.neovimChanged(buffer, macroDeletedBeta());
            assertEquals(edited ? "top\nalpha\nbeta\ngamma\n" : "alpha\ngamma\n", document.get());
            neovim.runQueued();
            assertEquals(document.get(), String.join("\n", neovim.pushed.get(neovim.pushed.size() - 1)) + "\n");
        }
    }

    /**
     * Neovim answers a push right after the macro's end, and the macro's change is still on its way to a
     * busy UI thread as the push counts as done: the text it brings is from before the push all the same.
     */
    @Test
    void aMacrosChangeFromBeforeAPushIsNotAppliedAfterIt() throws Exception {
        List<Runnable> forTheUi = new ArrayList<>();
        UiExecutor busy = new UiExecutor() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean isUiThread() {
                return true;
            }

            @Override
            public void asyncExec(Runnable work) {
                forTheUi.add(work);
            }

            @Override
            public void syncExec(Runnable work) {
                work.run();
            }
        };
        try (UnattachedDocumentSync behindABusyUi = new UnattachedDocumentSync(document, buffer, neovim, busy)) {
            behindABusyUi.start();
            document.replace(0, 0, "top\n");
            neovim.neovimChanged(buffer, macroDeletedBeta());
            neovim.runQueued(); // the push succeeds
            forTheUi.forEach(Runnable::run);
            assertEquals("top\nalpha\nbeta\ngamma\n", document.get());
            neovim.runQueued();
            assertEquals(List.of("top", "alpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
        }
    }

    /**
     * A push of the editor's that comes to run after the editor closed, or while it closes, is made by
     * the document's other synchronizer in its place, so before the keys queued behind it: they were
     * typed on the text it brings. The one the detach queued would come after them.
     */
    @Test
    void aPushOfAnEditorThatClosedIsMadeInItsPlace() throws Exception {
        sync.start();
        for (String when : new String[] { "closed before", "closed while it waits for the UI", "at Esc",
                "insert ended, closed before", "insert ended" }) {
            document.set("alpha\nbeta\ngamma\n");
            neovim.runQueued();
            BufferSynchronizer[] editor = new BufferSynchronizer[1];
            boolean[] closes = new boolean[1];
            UiExecutor ui = new UiExecutor() {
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
                    work.run();
                }

                @Override
                public void syncExec(Runnable work) {
                    if (closes[0]) {
                        closes[0] = false;
                        editor[0].close(); // the UI thread did this first
                    }
                    work.run();
                }
            };
            BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
            sync.attach();
            editor[0] = new BufferSynchronizer(document, editorPort, ui);
            editor[0].pushLocalChanges(() -> when.startsWith("closed"), null); // else typed in an insert
            editor[0].startRemoteListening();
            editor[0].handOverTo(sync);
            document.replace(0, 0, "top\n");
            if (when.startsWith("insert ended")) {
                editor[0].pushTypedText(Runnable::run, () -> { }); // Neovim ended it by itself
            }
            if (when.endsWith("closed before")) {
                editor[0].close();
            } else {
                closes[0] = true;
            }
            int before = neovim.pushed.size();
            if (when.equals("at Esc")) {
                editor[0].pushChangedLinesToNeovim();
            } else {
                editorPort.queued.forEach(Runnable::run);
            }
            assertEquals(List.of(), editorPort.pushed, when);
            assertEquals(List.of(List.of("top", "alpha", "beta", "gamma")),
                    neovim.pushed.subList(before, neovim.pushed.size()), when);

            // The key behind the push, on "alpha": its line has the document's number now.
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("lpha")));
            assertEquals("top\nlpha\nbeta\ngamma\n", document.get(), when);
        }
    }

    /**
     * {@code dd}, and at once a switch to another editor: the change waits for the UI thread, or is just
     * being delivered, as the editor's synchronizer closes. The document gets it, and Neovim keeps it. Also
     * beside a line Eclipse put on top that Neovim lacks: "beta" goes, not "alpha" (a macro's line, given
     * out before the macro ended, too). Not below a line Neovim
     * has whole and Eclipse shows as two: it would take out the second half.
     */
    @Test
    void aChangeOnItsWayAsTheEditorClosesReachesTheDocument() throws Exception {
        sync.start();
        for (String when : new String[] { "waiting", "delivered", "beside Eclipse's", "beside Eclipse's, a macro's",
                "below a split line" }) {
            boolean edited = when.startsWith("beside");
            document.set("alpha\nbeta\ngamma\n");
            neovim.runQueued();
            BufferSynchronizerTest.HeldUi ui = new BufferSynchronizerTest.HeldUi();
            BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
            sync.attach();
            BufferSynchronizer editor = new BufferSynchronizer(document, editorPort, ui);
            editor.pushLocalChanges(() -> true, null); // as the controller does: it records Eclipse's changes
            editor.startRemoteListening();
            editor.handOverTo(sync);
            Consumer<BufferChange> delivery = editorPort.listeners.get(0);
            BufferChange line = new BufferChange(1, 2, List.of());
            BufferChange dd = when.endsWith("a macro's") ? new BufferChange(1, 2, List.of(), null, line) : line;
            if (edited) {
                document.replace(0, 0, "top\n");
            }
            String expected = edited ? "top\nalpha\ngamma\n" : "alpha\ngamma\n";
            if (when.startsWith("below")) {
                delivery.accept(new BufferChange(0, 1, List.of("alpha\rx")));
                ui.runHeld();
                expected = "alpha\rx\nbeta\ngamma\n";
            }
            if (!when.equals("delivered")) {
                delivery.accept(dd);
            }
            editor.close();
            if (when.equals("delivered")) {
                neovim.runQueued(); // the detach's push reads the document first
                delivery.accept(dd);
            }
            ui.runHeld();
            assertEquals(expected, document.get(), when);
            neovim.runQueued();
            assertEquals(expected.replace('\r', '\n'), String.join("\n", neovim.pushed.get(neovim.pushed.size() - 1)) + "\n", when);
        }
    }

    /**
     * Two lines typed in an insert, Esc, and at once another editor: Neovim gets the lines as keys, and the
     * push that follows them, made in the closed editor's place, is not answered in time. The editor's record
     * says that Neovim lacks the lines. Moved past them, a change of "beta" would replace "delta".
     */
    @Test
    void aPushMadeForAClosedEditorDoesNotTrustItsRecord() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            document.set("alpha\nbeta\ngamma\ndelta\n");
            sync.start();
            sync.attach();
            BufferSynchronizer editor = new BufferSynchronizer(document, new BufferSynchronizerTest.FakeBufferPort(),
                    UiExecutor.IMMEDIATE);
            editor.pushLocalChanges(() -> false, null); // typed in an insert: pushed at Esc
            editor.startRemoteListening();
            editor.handOverTo(sync);
            document.replace(6, 0, "new1\nnew2\n");
            editor.close();
            neovim.unanswered = 1;
            editor.pushChangedLinesToNeovim(); // at the Esc

            neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("BETA")));

            assertEquals("alpha\nnew1\nnew2\nbeta\ngamma\ndelta\n", document.get());
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * The editor closes while its own push is on its way: whether a change that comes now is from before the
     * write or after it is not known here, so it is dropped, and Neovim gets the text.
     */
    @Test
    void aChangeAsTheEditorClosesDuringItsPushIsDropped() throws Exception {
        sync.start();
        sync.attach();
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        BufferSynchronizer editor = new BufferSynchronizer(document, editorPort, UiExecutor.IMMEDIATE);
        editor.pushLocalChanges(() -> true, null);
        editor.startRemoteListening();
        editor.handOverTo(sync);
        document.replace(0, 0, "top\n");
        editorPort.duringPush = () -> {
            editor.close();
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // of alpha, beta, gamma
        };
        editorPort.queued.forEach(Runnable::run);

        assertEquals("top\nalpha\nbeta\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("top", "alpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * The editor's push of "BETA!" was not answered in time. The plug-in that kept Neovim busy put "top" on
     * top, and the document has it. Then Neovim carries the push out after all, which takes "top" out of its
     * text, unseen here. So once the editor has closed, none of Neovim's lines has a place: its line 3 is
     * "delta" now, and "gamma" in the document.
     */
    @Test
    void aChangeAfterTheClosedEditorsPushFailedIsDropped() throws Exception {
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        BufferSynchronizer editor = attachedEditor(editorPort);
        editor.pushDocumentToNeovim();
        document.replace(6, 4, "BETA!");
        try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            editorPort.duringPush = () -> {
                throw new IllegalStateException("Neovim did not answer in time (expected by the test)");
            };
            editor.pushDocumentToNeovim();
            log.assertLogged(Level.SEVERE, "Failed to push");
        }
        editorPort.neovimChanged(new BufferChange(0, 0, List.of("top")));
        editor.close();

        neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("DELTA")));

        assertEquals("top\nalpha\nBETA!\ngamma\ndelta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("top", "alpha", "BETA!", "gamma", "delta"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * The same for a push of only the changed lines (a long file) that fails as the editor closes: Neovim
     * lacks the "import" that the push had taken from the record.
     */
    @Test
    void aChangeAsTheEditorClosesDuringAPushOfTheChangedLinesIsDropped() throws Exception {
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        BufferSynchronizer editor = attachedEditor(editorPort);
        editor.setCompareWholeUpToLines(0);
        editor.pushDocumentToNeovim();
        document.replace(0, 0, "import\n");
        editorPort.regionsFail = true;
        editorPort.beforeFailure = editor::close;
        try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            editor.pushChangedLinesToNeovim();
            log.assertLogged(Level.SEVERE, "Failed to push the changed lines");
        }

        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA"))); // of alpha, beta, gamma, delta

        assertEquals("import\nalpha\nbeta\ngamma\ndelta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("import", "alpha", "beta", "gamma", "delta"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /** As in an editor ({@code BufferSynchronizerTest}): an emptied text keeps its own line ends. */
    @Test
    void anEmptiedTextKeepsItsLineEndsForWhatComesNext() {
        sync.start();
        for (String nl : List.of("\n", "\r\n")) { // one of them is not this computer's own
            document.set("one" + nl + "two" + nl);
            neovim.runQueued();
            neovim.neovimChanged(buffer, new BufferChange(0, 2, List.of())); // :bufdo %d
            assertEquals("", document.get());
            neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("one", "two"))); // :bufdo undo
            assertEquals("one" + nl + "two" + nl, document.get());
        }
    }

    /** As in an editor ({@code BufferSynchronizerTest}): an emptied text that comes back ends as it did. */
    @Test
    void anUndoneDeleteOfTheWholeTextBringsTheFinalNewlineBack() {
        sync.start();
        document.set("one\ntwo\n");
        neovim.runQueued();
        document.set(""); // Eclipse's Replace All, say
        neovim.runQueued();

        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("alpha", "beta"))); // :bufdo undo
        assertEquals("alpha\nbeta\n", document.get());
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA", "gamma")));
        assertEquals("alpha\nBETA\ngamma\n", document.get(), "the next change lands on its line");
        int pushes = neovim.pushed.size();
        neovim.runQueued();
        assertEquals(pushes, neovim.pushed.size(), "Neovim has the text: no line of its own is split");
    }

    /** The same for a text that Eclipse put in place of all without a last line break, undone in Neovim or in Eclipse. */
    @Test
    void anUndoneReplacementOfTheWholeTextGivesTheFinalNewlineBack() {
        sync.start();
        document.set("one\ntwo\n");
        neovim.runQueued();
        for (boolean inNeovim : new boolean[] { true, false }) {
            long stamp = ((IDocumentExtension4) document).getModificationStamp();
            document.set("x");
            neovim.runQueued();
            assertEquals(List.of("x"), neovim.pushed.get(neovim.pushed.size() - 1));
            if (inNeovim) {
                neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("one", "two")));
            } else {
                ((IDocumentExtension4) document).set("one\ntwo\n", stamp); // Ctrl+Z
                neovim.runQueued();
                assertEquals(List.of("one", "two"), neovim.pushed.get(neovim.pushed.size() - 1));
            }
            assertEquals("one\ntwo\n", document.get());
        }
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of()));
        assertEquals("one\n", document.get());
    }

    /** An editor of the document, now of four lines, that hands over to {@link #sync} as it closes. */
    private BufferSynchronizer attachedEditor(BufferSynchronizerTest.FakeBufferPort port) {
        document.set("alpha\nbeta\ngamma\ndelta\n");
        sync.start();
        sync.attach();
        BufferSynchronizer editor = new BufferSynchronizer(document, port, UiExecutor.IMMEDIATE);
        editor.pushLocalChanges(() -> false, null);
        editor.startRemoteListening();
        editor.handOverTo(sync);
        return editor;
    }

    /**
     * Neovim has a line whole that Eclipse shows as two, and the push that splits it there is on its way: a
     * change from before its write counts the line once. It would replace the second half.
     */
    @Test
    void aChangeBeforeTheWriteThatSplitsALineIsDropped() {
        sync.start();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("be\rta")));
        neovim.duringPush = () -> neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));
        neovim.runQueued();
        assertEquals("alpha\nbe\rta\ngamma\n", document.get());

        neovim.runQueued();
        neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("GAMMA")));
        assertEquals("alpha\nbe\rta\nGAMMA\n", document.get());
    }

    /** The push that first gave Neovim the text failed: its buffer is empty, and a macro's text is not the document's. */
    @Test
    void aMacroInABufferThatNeverGotTheTextChangesNothing() {
        sync.start();
        sync.attach();
        sync.detach(NeovimText.BEHIND);
        neovim.neovimChanged(buffer, new BufferChange(0, -1, List.of("x"), null, new BufferChange(0, 1, List.of("x"))));
        assertEquals("alpha\nbeta\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("alpha", "beta", "gamma")), neovim.pushed);
    }

    /** Eclipse puts a line on top, and Neovim, which has not got it yet, changes its line 3: the document's 4. */
    @Test
    void aChangeBelowALineNeovimLacksFindsItsLine() throws Exception {
        sync.start();
        document.replace(0, 0, "top\n");
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA", "delta")));
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("Gamma")));
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of()));
        assertEquals("top\nbeta\nGamma\ndelta\n", document.get());

        neovim.runQueued();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("TOP"))); // Neovim has the line now
        assertEquals("TOP\nbeta\nGamma\ndelta\n", document.get());
    }

    /**
     * Two changes around the write of a push that brings a line on top: the one before it is by the old line
     * numbers, the one after it by the new ones. Eclipse puts another line on top in between, which Neovim
     * lacks both times.
     */
    @Test
    void changesAroundThePushsWriteFindTheirLines() throws Exception {
        sync.start();
        document.replace(0, 0, "top\n");
        neovim.duringPush = () -> {
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // of alpha, beta, gamma
            try {
                document.replace(0, 0, "first\n");
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
            neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("ALPHA")));
        };
        neovim.runQueued();
        neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("GAMMA"))); // of top, alpha, beta, gamma

        assertEquals("first\ntop\nALPHA\nBETA\nGAMMA\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("first", "top", "ALPHA", "BETA", "GAMMA"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * Neovim changes a line Eclipse changed too: Eclipse's stays. What Neovim changes after that is dropped as
     * well, until it has Eclipse's text, since its lines are not where they were; then it counts again.
     */
    @Test
    void afterADroppedChangeNoneCountsUntilThePush() throws Exception {
        sync.start();
        document.replace(6, 4, "by Eclipse");
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("two", "lines")));
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("LINES"))); // of alpha, two, lines, gamma
        assertEquals("alpha\nby Eclipse\ngamma\n", document.get());

        neovim.runQueued();
        assertEquals(List.of(List.of("alpha", "by Eclipse", "gamma")), neovim.pushed);
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));
        assertEquals("alpha\nby Eclipse\nGAMMA\n", document.get());
    }

    /**
     * A push that brings a new line is not answered in time: a busy Neovim has not got it, and counts its lines
     * without it. It gets the push late, over what it changed since: from then on its lines are those of that
     * push, and what it changed before is an edit it lacks.
     */
    @Test
    void aPushThatIsNotAnsweredInTimeCountsFromItsLateAnswer() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(6, 0, "new\n");
            neovim.unanswered = 1;
            neovim.runQueued();

            neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of())); // of alpha, beta, gamma
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("GAMMA"))); // of beta, gamma
            assertEquals("new\nbeta\nGAMMA\n", document.get());
            neovim.lateAnswers.forEach(Runnable::run);
            neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("delta"))); // "gamma", which is "GAMMA" by now
            assertEquals("new\nbeta\nGAMMA\n", document.get());

            neovim.runQueued();
            assertEquals(List.of("new", "beta", "GAMMA"), neovim.pushed.get(neovim.pushed.size() - 1));
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA")));
            assertEquals("new\nBETA\nGAMMA\n", document.get());
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * A plug-in is told of each push, works for longer than a push waits, and then changes the text itself. Its
     * change comes after the late answer, and goes in. Dropped, it would be pushed out of Neovim again, which
     * sets the plug-in to work again, without end.
     */
    @Test
    void aChangeAfterALateAnswerFindsItsLine() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 1;
            neovim.runQueued(); // and the push that follows the one without an answer
            neovim.pushed.clear();
            document.replace(0, 0, "import\n"); // Neovim gets that with the next push
            neovim.lateAnswers.forEach(Runnable::run);
            neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("beta!"))); // of top, alpha, beta, gamma
            assertEquals("import\ntop\nalpha\nbeta!\ngamma\n", document.get());

            neovim.runQueued();
            assertEquals(List.of("import", "top", "alpha", "beta!", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * Neovim puts a carriage return into "beta" before it carries the late push out, which takes it out again.
     * The document has two lines there and Neovim one: "gamma" is Neovim's line 3, and the document's line 4.
     */
    @Test
    void aLineSplitBeforeALateAnswerIsAnEditNeovimLacks() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 1;
            neovim.queued.remove(0).run();
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("be\rta"))); // of alpha, beta, gamma
            neovim.lateAnswers.forEach(Runnable::run);

            neovim.neovimChanged(buffer, new BufferChange(3, 4, List.of("GAMMA"))); // of top, alpha, beta, gamma
            assertEquals("top\nalpha\nbe\rta\nGAMMA\n", document.get());
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * The answer comes as the fifth push has just given up, and is told of before the push says so. None
     * follows that push by itself, though it took "BETA" out of Neovim.
     */
    @Test
    void anAnswerAsTheLastPushGivesUpBringsWhatItLacked() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 4;
            for (int i = 0; i < 4; i++) {
                neovim.runQueued();
            }
            neovim.unanswered = 1;
            neovim.duringPush = () ->
                    neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // of alpha, beta, gamma
            neovim.answersAsThePushGivesUp = true;
            neovim.runQueued();
            neovim.pushed.clear();
            neovim.runQueued();

            assertEquals("top\nalpha\nBETA\ngamma\n", document.get());
            assertEquals(List.of(List.of("top", "alpha", "BETA", "gamma")), neovim.pushed);
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * A line put on top of the background file is not answered for in time, nor is the attach as the user comes
     * back. The user leaves again. Neovim still has the old text, whose line 2 is "gamma".
     */
    @Test
    void anAttachThatFailedLeavesNeovimsLinesUnknown() throws Exception {
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        BufferSynchronizer editor = attachedEditor(editorPort);
        document.replace(0, 0, "top\n");
        editor.pushNotMade();
        editor.close();

        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA"))); // of alpha, beta, gamma, delta
        assertEquals("top\nalpha\nbeta\ngamma\ndelta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("top", "alpha", "beta", "gamma", "delta"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /** Neovim has no buffer for the editor's document yet, and the last editor's is attached: nothing goes there. */
    @Test
    void noPushGoesToAnotherDocumentsBuffer() throws Exception {
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        try (BufferSynchronizer editor = new BufferSynchronizer(document, buffer, editorPort, UiExecutor.IMMEDIATE)) {
            editorPort.otherAttached = true;
            document.replace(0, 0, "top\n");
            editor.pushDocumentToNeovim();
            editor.pushChangedLinesToNeovim();
            assertEquals(List.of(), editorPort.pushed);

            editorPort.otherAttached = false;
            editor.pushChangedLinesToNeovim();
            assertEquals(List.of(List.of("top", "alpha", "beta", "gamma")), editorPort.pushed);
        }
    }

    /** The file is renamed between the push and its late answer: a change after that is dropped, and Neovim gets the text. */
    @Test
    void aLateAnswerFromBeforeARenameDoesNotCount() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 1;
            neovim.queued.remove(0).run();
            Document renamed = new Document(document.get());
            UnattachedDocumentSync moved = sync.moveTo(renamed);
            neovim.lateAnswers.forEach(Runnable::run);

            neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("BETA"))); // of top, alpha, beta, gamma
            assertEquals("top\nalpha\nbeta\ngamma\n", renamed.get());
            neovim.runQueued();
            assertEquals(List.of("top", "alpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
            moved.close();
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /** After five pushes without an answer none follows by itself. The late answer brings the change they lacked. */
    @Test
    void aLateAnswerAfterTheLastPushBringsWhatItLacked() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 5;
            while (!neovim.queued.isEmpty()) {
                neovim.runQueued();
            }
            neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA"))); // of alpha, beta, gamma
            neovim.runQueued();
            assertEquals("top\nalpha\nBETA\ngamma\n", document.get());
            neovim.pushed.clear();

            neovim.lateAnswers.forEach(Runnable::run); // each takes "BETA" out of Neovim
            neovim.runQueued();

            assertEquals(List.of("top", "alpha", "BETA", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * A push that is not answered in time, then an editor that comes and goes, whose own push failed: which of
     * the two Neovim carried out last is not known here, so its lines have no place.
     */
    @Test
    void aLateAnswerFromBeforeAnEditorDoesNotCount() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 1;
            neovim.queued.remove(0).run();
            sync.attach();
            document.replace(0, 0, "import\n");
            sync.detach(NeovimText.BEHIND);
            neovim.lateAnswers.forEach(Runnable::run);

            neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("BETA"))); // of import, top, alpha: the editor's
            assertEquals("import\ntop\nalpha\nbeta\ngamma\n", document.get());
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /**
     * Eclipse and Neovim change one line, and the user is back in the editor before the plug-in hears of
     * Neovim's change. It is dropped, and no push is queued for it: behind the {@code i} typed since, it would
     * bring Neovim half of the text that Neovim gets at Esc. The attach and the detach push.
     */
    @Test
    void aChangeDroppedOnceAttachedQueuesNoPush() throws Exception {
        sync.start();
        document.replace(6, 4, "BETA");
        sync.attach();
        neovim.runQueued(); // the push from before the attach
        document.replace(6, 4, "Beta");
        neovim.pushed.clear();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("beta!")));
        assertEquals("alpha\nBeta\ngamma\n", document.get());
        assertEquals(List.of(), neovim.queued);

        sync.detach(NeovimText.NOT_FOLLOWED);
        neovim.runQueued();
        assertEquals(List.of(List.of("alpha", "Beta", "gamma")), neovim.pushed);
    }

    /**
     * A push that is not answered in time, and the user comes back to the editor before its late answer: that
     * queues no push. It would run behind the attach's, amid text typed since, which Neovim gets at Esc.
     */
    @Test
    void aLateAnswerPushesNothingIntoAnEditorComeBackTo() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            sync.start();
            document.replace(0, 0, "top\n");
            neovim.unanswered = 1;
            neovim.runQueued();
            sync.attach();
            neovim.pushed.clear();

            neovim.lateAnswers.forEach(Runnable::run);
            document.replace(0, 3, "typed");
            neovim.runQueued();

            assertEquals(List.of(), neovim.pushed);
            log.assertLogged(Level.WARNING, "Could not push");
        }
    }

    /** An unsaved line on top as the file is renamed: the new document is the file as saved, then gets the text. */
    @Test
    void aChangeFindsItsLineInTheRenamedUnsavedFile() throws Exception {
        sync.start();
        String saved = document.get();
        document.replace(0, 0, "top\n");
        neovim.runQueued(); // Neovim has it
        IDocument renamed = new Document(saved);

        UnattachedDocumentSync next = sync.moveTo(renamed);
        renamed.set(document.get());
        neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("BETA"))); // of top, alpha, beta, gamma

        assertEquals("top\nalpha\nBETA\ngamma\n", renamed.get());
        next.close();
    }

    /** A push that comes to run while changes are kept back waits for them: it would write over them in Neovim. */
    @Test
    void noPushReadsTheDocumentWhileChangesAreKeptBack() throws Exception {
        sync.start();
        document.replace(0, 0, "top\n");
        sync.hold();
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("BETA")));
        neovim.runQueued();
        assertEquals(List.of(), neovim.pushed);

        sync.resume();
        assertEquals("top\nalpha\nBETA\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("top", "alpha", "BETA", "gamma")), neovim.pushed);
    }

    /** Neovim waits for a key, so Eclipse's change is not pushed yet: a change by old line numbers is dropped. */
    @Test
    void aChangeWhileAPushIsHeldIsDroppedAndTheTextPushed() throws Exception {
        sync.start();
        document.replace(0, 0, "top\n");
        neovim.holding = true;
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of()));
        neovim.holding = false;
        assertEquals("top\nalpha\nbeta\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("top", "alpha", "beta", "gamma")), neovim.pushed);
    }

    /** A push that failed leaves Neovim without Eclipse's change: a macro's does not go in beside it. */
    @Test
    void aMacroAfterAFailedPushIsReplacedByEclipsesText() throws Exception {
        sync.start();
        document.replace(0, 0, "top\n");
        neovim.failing = true;
        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            neovim.runQueued();
            log.assertLogged(Level.WARNING, "Could not push");
        }
        neovim.failing = false;
        neovim.neovimChanged(buffer, macroDeletedBeta());
        assertEquals("top\nalpha\nbeta\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("top", "alpha", "beta", "gamma")), neovim.pushed);
    }

    @Test
    void neovimsChangesAreAppliedEvenWhileAttached() {
        // Routed here by the session while the buffer was not attached; applied in order regardless.
        sync.start();
        sync.attach();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("ALPHA")));

        assertEquals("ALPHA\nbeta\ngamma\n", document.get());
    }

    @Test
    void aChangeThatNoLongerFitsIsReplacedByEclipsesText() throws Exception {
        sync.start();
        document.set("only\n"); // Eclipse changed it, and Neovim's change below was made before that
        neovim.runQueued();
        neovim.pushed.clear();

        try (ExpectedLog log = ExpectedLog.of(UnattachedDocumentSync.class)) {
            neovim.neovimChanged(buffer, new BufferChange(2, 3, List.of("GAMMA")));
            neovim.runQueued();
            log.assertLogged(Level.WARNING, "does not fit the document");
        }

        assertEquals("only\n", document.get());
        assertEquals(List.of(List.of("only")), neovim.pushed, "Neovim gets Eclipse's text, so they agree again");
    }

    /**
     * The editor's synchronizer and this one agree on a document's final newline: after {@code o}
     * in the editor on a file without one, its editor is switched away from, and {@code :bufdo}'s
     * {@code o} on the empty last line adds a second empty line, not a replacement of it.
     */
    @Test
    void theFinalNewlineDecidedInTheEditorIsKeptHere() {
        IDocument noFinalNewline = new Document("alpha");
        BufferSynchronizerTest.FakeBufferPort editorPort = new BufferSynchronizerTest.FakeBufferPort();
        try (BufferSynchronizer editor = new BufferSynchronizer(noFinalNewline, editorPort, UiExecutor.IMMEDIATE);
                UnattachedDocumentSync background =
                        new UnattachedDocumentSync(noFinalNewline, buffer, neovim, UiExecutor.IMMEDIATE)) {
            editor.pushDocumentToNeovim();
            editor.startRemoteListening();
            editorPort.neovimChanged(new BufferChange(1, 1, List.of(""))); // o in the editor
            editor.close();
            background.start();

            neovim.neovimChanged(buffer, new BufferChange(2, 2, List.of(""))); // o on line 2, the empty one
            // "alpha" had no line break, so the first one was the platform's (CRLF on Windows).
            String nl = LineDelimiters.of(noFinalNewline);
            assertEquals("alpha" + nl + nl, noFinalNewline.get());
        }
    }

    @Test
    void neovimCountsNoLineAfterAFinalLineBreak() {
        assertEquals(1, FinalNewlines.neovimLineCount(new Document(""), true), "an empty buffer has one line");
        assertEquals(1, FinalNewlines.neovimLineCount(new Document("a\n"), true));
        assertEquals(2, FinalNewlines.neovimLineCount(new Document("a\r\nb"), false));
        assertEquals(2, FinalNewlines.neovimLineCount(new Document("a\n"), false),
                "without a final newline the line break starts an empty last line");
    }

    /**
     * {@code x}, another editor, and a rename of the first file, which gives its editor a new document: the
     * change reaches the new one, whether it was on its way to the old one or comes later. Not one whose line
     * numbers the old document would not have taken: Neovim gets the text then. "shown" is a change that
     * comes when the editor shows the new document already, but the plug-in does not know that yet.
     */
    @Test
    void aChangeOnItsWayAsTheFileIsRenamedReachesTheNewDocument() throws Exception {
        BufferChange x = new BufferChange(0, 1, List.of("lpha"));
        for (String when : new String[] { "before", "shown", "after", "renamed twice", "below a split line",
                "below a split line, after" }) {
            document.set("alpha\nbeta\ngamma\n");
            HeldUi ui = new HeldUi();
            ui.syncAtOnce = true; // the pushes read the document
            try (UnattachedDocumentSync old = new UnattachedDocumentSync(document, buffer, neovim, ui)) {
                old.start();
                boolean split = when.startsWith("below");
                if (split) {
                    neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("be\rta")));
                    ui.runHeld();
                }
                IDocument renamed = new Document(document.get());
                if (when.equals("shown")) {
                    old.hold();
                    neovim.neovimChanged(buffer, x);
                    ui.runHeld();
                } else if (!when.endsWith("after")) {
                    neovim.neovimChanged(buffer, x);
                }
                UnattachedDocumentSync next = old.moveTo(renamed);
                if (when.equals("renamed twice")) {
                    renamed = new Document(document.get());
                    next = next.moveTo(renamed);
                }
                if (when.endsWith("after")) {
                    neovim.neovimChanged(buffer, x);
                }
                ui.runHeld();
                assertEquals(split ? "alpha\nbe\rta\ngamma\n" : "lpha\nbeta\ngamma\n", renamed.get(), when);
                neovim.pushed.clear();
                neovim.runQueued();
                assertEquals(List.of(split ? List.of("alpha", "be", "ta", "gamma") : List.of("lpha", "beta", "gamma")),
                        neovim.pushed, when);
                old.resume(); // after the move: nothing left to do
                assertEquals(List.of(), neovim.queued, when);
                next.close();
            }
        }
    }

    /** The editor got a new input, but the buffer stays with the document (another editor shows it): nothing is lost. */
    @Test
    void aChangeHeldForARenameThatWasNoneIsApplied() {
        sync.start();
        sync.hold();
        neovim.neovimChanged(buffer, new BufferChange(0, 1, List.of("lpha")));
        assertEquals("alpha\nbeta\ngamma\n", document.get());

        sync.resume();
        assertEquals("lpha\nbeta\ngamma\n", document.get());
        neovim.neovimChanged(buffer, new BufferChange(1, 2, List.of("eta")));
        assertEquals("lpha\neta\ngamma\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(List.of("lpha", "eta", "gamma")), neovim.pushed);
    }

    /** Eclipse's change waits for its push as the file is renamed: the new document's text is pushed, once. */
    @Test
    void aPushThatWaitsAsTheFileIsRenamedIsMadeOfTheNewDocument() throws Exception {
        sync.start();
        document.replace(0, 5, "ALPHA");
        IDocument renamed = new Document(document.get());

        UnattachedDocumentSync next = sync.moveTo(renamed);
        neovim.runQueued();

        assertEquals(List.of(List.of("ALPHA", "beta", "gamma")), neovim.pushed);
        document.replace(0, 5, "old"); // nobody shows this one any more
        renamed.replace(0, 5, "NEW");
        neovim.runQueued();
        assertEquals(List.of("NEW", "beta", "gamma"), neovim.pushed.get(1));
        next.close();
    }

    @Test
    void afterCloseNeitherSideIsMirrored() throws Exception {
        sync.start();
        sync.close();
        assertNull(neovim.listeners.get(buffer));

        document.replace(0, 5, "ALPHA");

        assertEquals(List.of(), neovim.queued);
    }

    /**
     * {@code 'fileformat'} says how the lines end from the start, and after each change of that: {@code :set ff},
     * and Eclipse's own conversion. Neovim is answered also when nothing changed: its option may say otherwise.
     */
    @Test
    void fileFormatFollowsTheDocumentsLineEnds() {
        FakeDocumentBufferPort port = new FakeDocumentBufferPort();
        IDocument doc = new Document("a\r\nb\n");
        UnattachedDocumentSync s = new UnattachedDocumentSync(doc, new DocumentBuffer("/ws/ff.txt"), port, UiExecutor.IMMEDIATE);
        s.start();
        assertEquals(List.of(LineEndings.Format.DOS), port.formats, "what new lines get");
        s.setFileFormat(LineEndings.Format.UNIX);
        assertEquals("a\nb\n", doc.get());
        assertEquals(LineEndings.Format.UNIX, port.formats.get(port.formats.size() - 1));
        port.formats.clear();
        s.setFileFormat(LineEndings.Format.UNIX);
        assertEquals(List.of(LineEndings.Format.UNIX), port.formats);
        doc.set("a\r\nb\r\n");
        assertEquals(List.of(LineEndings.Format.UNIX, LineEndings.Format.DOS), port.formats, "converted in Eclipse");
        s.close();
        doc.set("a\nb\n");
        s.setFileFormat(LineEndings.Format.MAC);
        assertEquals("a\nb\n", doc.get(), "closed");
        assertEquals(2, port.formats.size());
    }
}
