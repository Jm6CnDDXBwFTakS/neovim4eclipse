// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.eclipse.jface.text.IDocumentExtension;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.TextUtilities;
import org.eclipse.text.undo.DocumentUndoManagerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.VimText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ChangedLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.UnattachedDocumentSync.NeovimText;

/**
 * {@link BufferSynchronizer} against a real JFace {@link Document} and a fake {@link BufferPort}: no
 * Neovim process. The fake keeps queued work until the test runs it, the way the session's input
 * thread would run it later; Neovim's changes are delivered by calling the registered listeners.
 * The UI thread is {@link UiExecutor#IMMEDIATE}, or {@link HeldUi} to act as if Neovim's change
 * came from a session thread and is still waiting for the UI thread.
 */
class BufferSynchronizerTest {

    /** Records pushes and queued work; delivers buffer changes on demand. */
    static class FakeBufferPort implements BufferPort {
        final List<List<String>> pushed = new ArrayList<>();
        final List<Runnable> queued = new ArrayList<>();
        final List<Consumer<BufferChange>> listeners = new ArrayList<>();
        /** Runs inside each push, as if things happened while the input thread was writing the buffer. */
        Runnable duringPush = () -> { };
        /** Runs inside a push that fails, before it does. */
        Runnable beforeFailure = () -> { };
        /** Runs once Neovim has written a push, before the push returns to the input thread. */
        Runnable afterWrite = () -> { };

        /**
         * Neovim's buffer as the next whole push finds it, which the push answers; {@code null}: as
         * a push that loaded a new buffer, with nothing to compare. Each push makes it the pushed
         * lines, as Neovim's buffer would be then.
         */
        List<String> neovimLines;

        @Override
        public List<String> setBufferLines(List<String> lines, Runnable written) {
            pushed.add(List.copyOf(lines));
            duringPush.run();
            written.run();
            afterWrite.run();
            List<String> before = neovimLines;
            if (before != null) {
                neovimLines = List.copyOf(lines.isEmpty() ? List.of("") : lines);
            }
            return before;
        }

        /** Runs while a push waits for the handlers of an insert's end. */
        Runnable insertLeaveHandlers = () -> { };

        @Override
        public void awaitInsertLeaveHandlers() {
            insertLeaveHandlers.run();
        }

        /** The attached buffer is another document's. */
        boolean otherAttached;

        @Override
        public boolean isOtherDocumentAttached(DocumentBuffer buffer) {
            return otherAttached;
        }

        /** Each partial push, as "first|unchangedAtEnd|lines". */
        final List<String> regions = new ArrayList<>();
        /** Whether a partial push is accepted (false: as a buffer not loaded yet). */
        boolean regionsAccepted = true;
        /** A partial push fails, as one whose request timed out. */
        boolean regionsFail;

        @Override
        public boolean setBufferRegion(int first, int unchangedAtEnd, List<String> lines) {
            if (regionsFail) {
                beforeFailure.run();
                throw new IllegalStateException("Neovim did not answer");
            }
            if (!regionsAccepted) {
                return false;
            }
            regions.add(first + "|" + unchangedAtEnd + "|" + lines);
            return true;
        }

        /** Each split of Neovim's lines at carriage returns: the parts by Neovim line. */
        final List<Map<Integer, List<String>>> splits = new ArrayList<>();
        /** The buffer each split was for ({@code null}: the attached one). */
        final List<DocumentBuffer> splitBuffers = new ArrayList<>();
        /** Runs inside each split: Neovim's line events for it. */
        Runnable duringSplit = () -> { };

        @Override
        public void splitLineBreaks(DocumentBuffer buffer, Map<Integer, List<String>> parts) {
            splits.add(Map.copyOf(parts));
            splitBuffers.add(buffer);
            duringSplit.run();
        }

        @Override
        public void runAsync(String what, Runnable work) {
            queued.add(work);
        }

        @Override
        public void addBufferChangeListener(Consumer<BufferChange> listener) {
            listeners.add(listener);
        }

        @Override
        public void removeBufferChangeListener(Consumer<BufferChange> listener) {
            listeners.remove(listener);
        }

        final List<Runnable> inputHandled = new ArrayList<>();

        @Override
        public void addInputHandledListener(Runnable listener) {
            inputHandled.add(listener);
        }

        @Override
        public void removeInputHandledListener(Runnable listener) {
            inputHandled.remove(listener);
        }

        /** Says that Neovim has handled the key, as the session does after each queued key. */
        void keyHandled() {
            List.copyOf(inputHandled).forEach(Runnable::run);
        }

        /** The work to run once the key is handled ({@link BufferPort#runBeforeNextKey}). */
        Runnable beforeNextKey = () -> { };

        @Override
        public void runBeforeNextKey(Runnable work) {
            beforeNextKey = work;
        }

        /** Whether Neovim waits for the rest of a command, so that a queued push is held. */
        boolean holding;

        @Override
        public boolean isHoldingDocumentWork() {
            return holding;
        }

        /** Runs the queued work in order, as the input thread would. */
        void runQueued() {
            List<Runnable> work = new ArrayList<>(queued);
            queued.clear();
            work.forEach(Runnable::run);
        }

        /** Delivers a change as Neovim's buffer event would. */
        void neovimChanged(BufferChange change) {
            List.copyOf(listeners).forEach(l -> l.accept(change));
        }
    }

    /** A UI thread that is never the caller's: work waits until {@link #runHeld()}. */
    static final class HeldUi implements UiExecutor {
        final List<Runnable> held = new ArrayList<>();
        boolean available = true;
        /** {@link #syncExec} runs its work, as for a push once the UI thread is idle. */
        boolean syncAtOnce;

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public boolean isUiThread() {
            return false;
        }

        @Override
        public void asyncExec(Runnable work) {
            held.add(work);
        }

        @Override
        public void syncExec(Runnable work) {
            if (syncAtOnce) {
                work.run();
            } else {
                held.add(work); // a real syncExec would wait; the test decides when the UI thread gets to it
            }
        }

        void runHeld() {
            List<Runnable> work = new ArrayList<>(held);
            held.clear();
            work.forEach(Runnable::run);
        }
    }

    private final IDocument document = new Document("alpha\nbeta\n");
    private final FakeBufferPort neovim = new FakeBufferPort();
    private final BufferSynchronizer sync = new BufferSynchronizer(document, neovim, UiExecutor.IMMEDIATE);

    {
        sync.setCompareWholeUpToLines(0); // the region push even on these short documents
    }

    @AfterEach
    void close() {
        sync.close();
    }

    /**
     * Neovim ended an insert by itself: the typed text goes to it, once, also when Neovim is in the next
     * insert by then (the gate is shut), and nothing goes if it has the text.
     */
    @Test
    void typedTextIsPushedWhenNeovimEndsTheInsert() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null);
        int before = neovim.pushed.size();
        int[] done = { 0 };
        assertTrue(sync.pushTypedText(Runnable::run, () -> done[0]++));
        neovim.runQueued();
        assertEquals(before, neovim.pushed.size(), "nothing was typed");
        document.replace(0, 0, "typed ");
        assertTrue(sync.pushTypedText(Runnable::run, () -> done[0]++));
        assertFalse(sync.pushTypedText(Runnable::run, () -> done[0]++), "the queued one stands for it");
        neovim.runQueued();
        assertEquals(before + 1, neovim.pushed.size());
        assertEquals("typed alpha", neovim.pushed.get(before).get(0));
        assertEquals(2, done[0], "the one in the queue stands for both ends");
    }

    /**
     * Neovim asks for the typed text as the insert ends ({@code TypedText}): all lines, once. A change of Neovim's from
     * before it wrote them is in them; one of the handlers after it is applied. The push queued behind then
     * has nothing to do.
     */
    @Test
    void neovimTakesTheTypedTextAsTheInsertEnds() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null);
        int before = neovim.pushed.size();
        assertNull(sync.takeTypedText(), "nothing was typed");
        document.replace(0, 0, "typed ");
        BufferSynchronizer.TypedLines typed = sync.takeTypedText();
        assertEquals(List.of("typed alpha", "beta"), typed.lines());
        assertNull(sync.takeTypedText(), "it is on its way");
        assertFalse(sync.neovimHasEclipsesEdits());
        neovim.listeners.forEach(each -> each.accept(new BufferChange(0, 1, List.of("ALPHA"))));
        typed.written().accept("");
        assertTrue(sync.neovimHasEclipsesEdits());
        neovim.listeners.forEach(each -> each.accept(new BufferChange(1, 2, List.of("BETA"))));
        assertEquals("typed alpha\nBETA\n", document.get());
        neovim.insertLeaveHandlers = () -> fail("nothing to wait for: Neovim has the text");
        sync.pushTypedText(Runnable::run, () -> { });
        neovim.runQueued();
        assertEquals(before, neovim.pushed.size());
    }

    /** Neovim could not write the typed text: the push behind the insert's end brings it, with what was typed since. */
    @Test
    void typedTextNeovimCouldNotWriteIsPushed() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null);
        int before = neovim.pushed.size();
        document.replace(0, 0, "typed ");
        BufferSynchronizer.TypedLines typed = sync.takeTypedText();
        document.replace(0, 0, "2 ");
        try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            typed.written().accept("on_lines failed");
            log.assertLogged(Level.SEVERE, "Failed to push the text of an insert that ended");
        }
        assertNull(sync.takeTypedText(), "the push writes everything");
        sync.pushTypedText(Runnable::run, () -> { });
        neovim.runQueued();
        assertEquals(List.of("2 typed alpha", "beta"), neovim.pushed.get(before));
        assertTrue(sync.neovimHasEclipsesEdits());
    }

    /** What a plug-in's {@code InsertLeave} handler changes is in the document before the push reads it. */
    @Test
    void typedTextIsPushedOnceTheHandlersOfTheInsertsEndHaveRun() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null);
        int before = neovim.pushed.size();
        document.replace(0, 0, "typed ");
        neovim.insertLeaveHandlers = () -> neovim.listeners.forEach(
                each -> each.accept(new BufferChange(1, 2, List.of("BETA"))));
        sync.pushTypedText(Runnable::run, () -> { });
        neovim.runQueued();
        assertEquals("typed alpha\nBETA\n", document.get());
        assertEquals(List.of("typed alpha", "BETA"), neovim.pushed.get(before));
    }

    // ---- the push of the changed lines only (INSERT_CTRL_KEYS.md, section 4) ----

    @Test
    void theFirstChangedLinesPushWritesTheWholeDocument() {
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of(List.of("alpha", "beta")), neovim.pushed, "nothing is known yet");
        assertEquals(List.of(), neovim.regions);
    }

    /** One line typed in: only that line goes; Neovim's last line ("beta") stays as it is. */
    @Test
    void aChangedLinesPushWritesOnlyTheTypedLines() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        document.replace(8, 0, "XY"); // "beXYta"
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of("1|1|[beXYta]"), neovim.regions);
        assertEquals(1, neovim.pushed.size(), "only the full push before");
    }

    @Test
    void enterTypedPushesBothLinesItMade() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        document.replace(8, 0, "\n"); // "be" / "ta"
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of("1|1|[be, ta]"), neovim.regions);
    }

    /** A short document is compared whole: that repairs a difference anywhere. */
    @Test
    void aShortDocumentIsComparedWhole() throws Exception {
        sync.setCompareWholeUpToLines(ChangedLines.COMPARE_WHOLE_UP_TO_LINES);
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        document.replace(8, 0, "XY");
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of(), neovim.regions);
        assertEquals(List.of("alpha", "beXYta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    // ---- a push that repairs a drift is reported (TextRepairs) ----

    /** Compares whole, as on short documents, with Neovim's buffer equal to the document. */
    private void startComparedWhole(String text) {
        sync.setCompareWholeUpToLines(ChangedLines.COMPARE_WHOLE_UP_TO_LINES);
        document.set(text);
        neovim.neovimLines = List.of(); // known from here on: the push below makes it the document's
        sync.pushDocumentToNeovim();
    }

    /** A "\r" at the end of Neovim's line is a part of the line's "\r\n" in Eclipse: the push has no drift to report. */
    @Test
    void aCarriageReturnAtTheEndOfNeovimsLineIsNoDrift() {
        assertEquals(List.of("a", "", "b\rc", "d\r"), TextRepairs.asEclipseReads(List.of("a\r", "\r", "b\rc", "d\r\r")));
        List<String> plain = List.of("a", "b");
        assertSame(plain, TextRepairs.asEclipseReads(plain));
    }

    /** Neovim's buffer drifted in line 3, Eclipse typed in line 1: the push at Esc repairs line 3. */
    @Test
    void aPushAtEscThatRepairsAnotherLineIsReported() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        neovim.neovimLines = List.of("alpha", "beta", "GAMMA");
        document.replace(0, 0, "X");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.pushChangedLinesToNeovim();
            log.assertLogged(Level.WARNING, "Neovim's line 3 (of 3) differed from Eclipse's line 3 (of 3)");
            log.assertLogged(Level.WARNING, "Found at Esc or a sync point.");
            // The lines are for the tests, in the record's own fields: no log formatter prints
            // them (an XMLFormatter prints every parameter of a message without placeholders).
            TextRepairs.RepairRecord repair = (TextRepairs.RepairRecord) log.records().get(0);
            assertEquals("GAMMA", repair.neovimLine());
            assertEquals("gamma", repair.documentLine());
            assertNull(repair.getParameters());
            assertFalse(repair.getMessage().contains("amma"), "no file text in the message");
        }
        assertEquals(List.of("Xalpha", "beta", "gamma"), neovim.neovimLines, "repaired all the same");
    }

    @Test
    void aPushAtEscOfOnlyTheTypedLinesReportsNothing() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        document.replace(6, 0, "X\nY");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.pushChangedLinesToNeovim();
            log.assertNothingAtOrAbove(Level.FINE);
        }
        assertEquals(List.of("alpha", "X", "Ybeta", "gamma"), neovim.neovimLines);
    }

    /** The push of Eclipse's own change (a format, say) is checked too. */
    @Test
    void aPushOfAnEclipseChangeThatRepairsAnotherLineIsReported() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.pushLocalChanges(() -> true, null);
        neovim.neovimLines = List.of("ALPHA", "beta", "gamma");
        document.replace(document.getLineOffset(2), 5, "GAMMA");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            neovim.runQueued();
            log.assertLogged(Level.WARNING, "Neovim's line 1 (of 3) differed");
            log.assertLogged(Level.WARNING, "Found after an Eclipse edit that was not typing.");
        }
    }

    /** The editor is told before each edit of Eclipse's own, in time to open the gate, and not before one of Neovim's. */
    @Test
    void theEditorIsAskedBeforeEclipsesOwnEditsOnly() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        List<String> before = new ArrayList<>();
        boolean[] open = { false };
        sync.pushLocalChanges(() -> open[0], null);
        sync.setBeforeUnpushedEdit(() -> {
            before.add(document.get());
            open[0] = true;
        });
        neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
        assertEquals(List.of(), before);
        document.replace(document.getLineOffset(2), 5, "GAMMA");
        neovim.runQueued();
        assertEquals(List.of("ALPHA\nbeta\ngamma\n"), before);
        assertEquals(List.of("ALPHA", "beta", "GAMMA"), neovim.neovimLines);
    }

    /** Told only of what the document has got: not of a change dropped for an edit of Eclipse's on the same line. */
    @Test
    void theEditorIsToldOfNeovimsLinesTheDocumentGot() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        List<List<String>> shown = new ArrayList<>();
        sync.pushLocalChanges(() -> true, null);
        sync.setAfterNeovimsLines(lines -> {
            assertTrue(document.get().contains(lines.get(0)));
            shown.add(lines);
        });
        neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
        document.replace(document.getLineOffset(2), 5, "GAMMA"); // its push is queued
        neovim.neovimChanged(new BufferChange(2, 3, List.of("gamma, Neovim's")));
        assertEquals(List.of(List.of("ALPHA")), shown);
        neovim.runQueued();
    }

    /**
     * {@code :set ff=dos | 2s/b/B/}: the substitution comes as the lines were just converted. Neovim has the converted
     * text already, its lines being the same, so nothing is pushed over it, and its change finds its line.
     */
    @Test
    void neovimsChangeRightAfterAConversionIsKept() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.pushLocalChanges(() -> true, null);
        LineDelimiters.convert(document, "\r\n");
        assertEquals(List.of(), neovim.queued, "nothing Neovim lacks");
        for (Consumer<BufferChange> listener : neovim.listeners) {
            listener.accept(new BufferChange(1, 2, List.of("Beta")));
        }
        assertEquals("alpha\r\nBeta\r\ngamma\r\n", document.get());
    }

    /**
     * Eclipse's Undo of {@code :set ff=mac}, in a file whose line 1 ends in a lone {@code \r}: neither the conversion
     * nor the Undo touches that line, and Neovim's next line ends in {@code \n} again, as in the file just opened.
     * With Eclipse's own undo manager, which puts the line ends back one edit at a time
     * ({@code UnattachedDocumentSyncTest} has the same for a file in the background).
     */
    @Test
    void anUndoneConversionGivesNewLinesTheFilesEndAgain() throws Exception {
        DocumentUndoManagerRegistry.connect(document);
        try {
            org.eclipse.text.undo.IDocumentUndoManager undo = DocumentUndoManagerRegistry.getDocumentUndoManager(document);
            startComparedWhole("a\rb\nc\n");
            sync.startRemoteListening();
            sync.pushLocalChanges(() -> true, null);
            undo.connect(this); // as the editor's text viewer does
            assertEquals("\n", LineDelimiters.of(document));
            LineDelimiters.convert(document, "\r");
            assertEquals("a\rb\rc\r", document.get());
            undo.undo(); // Ctrl+Z
            assertEquals("a\rb\nc\n", document.get());
            neovim.neovimChanged(new BufferChange(2, 2, List.of("new"))); // o on line 2
            assertEquals("a\rb\nnew\nc\n", document.get());
        } finally {
            DocumentUndoManagerRegistry.getDocumentUndoManager(document).disconnect(this);
            DocumentUndoManagerRegistry.disconnect(document);
        }
    }

    /** Neovim reports an insert in the middle of an edit begun in Normal mode: it is pushed all the same. */
    @Test
    void anEditIsPushedAsDecidedWhenItBegan() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        boolean[] open = { true };
        document.addDocumentListener(new IDocumentListener() {
            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                open[0] = false; // heard before the synchronizer's own listener
            }
        });
        sync.pushLocalChanges(() -> open[0], null);
        document.replace(0, 5, "ALPHA");
        neovim.runQueued();
        assertEquals(List.of("ALPHA", "beta", "gamma"), neovim.neovimLines);
    }

    /** What the editor gave: the file's kind and the versions, and how often the user was told. */
    private static final class Reporting implements RepairReporting {
        int reported;

        @Override
        public String fileKind() {
            return "a .txt file in the Text Editor";
        }

        @Override
        public String neovimVersion() {
            return "0.12.6";
        }

        @Override
        public String pluginVersion() {
            return "0.2.16";
        }

        @Override
        public void reported() {
            reported++;
        }
    }

    /**
     * A document's first repair is a warning, with the editor's part of the report, and the user is
     * told; the next one is logged at FINE only, and nobody is told again.
     */
    @Test
    void onlyADocumentsFirstRepairIsAWarning() throws Exception {
        Reporting reporting = new Reporting();
        sync.setRepairReporting(reporting);
        startComparedWhole("alpha\nbeta\ngamma\n");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            neovim.neovimLines = List.of("alpha", "beta", "GAMMA");
            document.replace(0, 0, "X");
            sync.pushChangedLinesToNeovim();
            neovim.neovimLines = List.of("Xalpha", "BETA", "gamma");
            document.replace(0, 0, "Y");
            sync.pushChangedLinesToNeovim();
            assertEquals(List.of(Level.WARNING, Level.FINE), log.records().stream().map(r -> r.getLevel()).toList());
            log.assertLogged(Level.WARNING, "Neovim's copy of a .txt file in the Text Editor differed");
            log.assertLogged(Level.WARNING, "Neovim 0.12.6, Neovim for Eclipse 0.2.16.");
            log.assertLogged(Level.FINE, "Neovim's line 2 (of 3) differed");
        }
        assertEquals(1, reporting.reported, "the user is told once");
    }

    /** After a save, the whole document is compared on the input thread: a drift is repaired and reported. */
    @Test
    void aComparisonAfterASaveRepairsAndReportsADrift() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        neovim.neovimLines = List.of("alpha", "BETA", "gamma");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.checkAfterSaveAsync(() -> true);
            neovim.runQueued();
            log.assertLogged(Level.WARNING, "Found after a save.");
        }
        assertEquals(List.of("alpha", "beta", "gamma"), neovim.neovimLines, "repaired");
    }

    /** Not while the gate is closed (Eclipse types an insert): nothing is read, pushed or cleared. */
    @Test
    void aComparisonAfterASaveWaitsForItsGate() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        neovim.neovimLines = List.of("alpha", "BETA", "gamma");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.checkAfterSaveAsync(() -> false);
            neovim.runQueued();
            log.assertNothingAtOrAbove(Level.FINE);
        }
        assertEquals(List.of("alpha", "BETA", "gamma"), neovim.neovimLines, "nothing pushed");
    }

    /**
     * An undo back to the saved text makes the editor clean, as a save does: the comparison is
     * queued first, then the undo's own push. The comparison leaves the change to that push, whose
     * runner puts Neovim's cursor back at the caret.
     */
    @Test
    void aComparisonAfterASaveLeavesAWaitingChangeToItsPush() throws Exception {
        startComparedWhole("beta\ngamma\n");
        List<List<String>> beforeTheRunner = new ArrayList<>();
        sync.pushLocalChanges(() -> true, push -> {
            beforeTheRunner.add(neovim.neovimLines);
            push.run();
        });
        sync.checkAfterSaveAsync(() -> true);
        document.replace(0, 0, "alpha\n");
        neovim.runQueued();
        assertEquals(List.of(List.of("beta", "gamma")), beforeTheRunner, "the comparison pushed nothing");
        assertEquals(List.of("alpha", "beta", "gamma"), neovim.neovimLines);
    }

    /** A document longer than ChangedLines.CHECK_WHOLE_UP_TO_LINES is not compared after a save. */
    @Test
    void aVeryLongDocumentIsNotComparedAfterASave() throws Exception {
        startComparedWhole("x\n".repeat(ChangedLines.CHECK_WHOLE_UP_TO_LINES + 1));
        neovim.neovimLines = List.of("drifted");
        sync.checkAfterSaveAsync(() -> true);
        neovim.runQueued();
        assertEquals(List.of("drifted"), neovim.neovimLines, "not pushed");
    }

    /** An editor coming back to a document that did not change: compared, and a drift repaired and reported. */
    @Test
    void theComparisonWhenAnUnchangedEditorComesBackRepairsAndReports() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        neovim.neovimLines = List.of("ALPHA", "beta", "gamma");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.checkDocumentAgainstNeovim();
            log.assertLogged(Level.WARNING, "Found on switching to the editor.");
        }
        assertEquals(List.of("alpha", "beta", "gamma"), neovim.neovimLines, "repaired");
    }

    /** The push at attach carries what changed while Neovim was not followed: never a repair. */
    @Test
    void thePushAtAttachReportsNothing() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        neovim.neovimLines = List.of("ALPHA", "beta", "gamma");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.pushDocumentToNeovim();
            log.assertNothingAtOrAbove(Level.FINE);
        }
    }

    /** Neovim's own change, applied to the document, explains its lines: no repair. */
    @Test
    void aNeovimChangeAppliedToTheDocumentIsNoRepair() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.startRemoteListening();
        neovim.neovimLines = List.of("alpha", "beta", "GAMMA");
        neovim.neovimChanged(new BufferChange(2, 3, List.of("GAMMA")));
        document.replace(0, 0, "X");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            sync.pushChangedLinesToNeovim();
            log.assertNothingAtOrAbove(Level.FINE);
        }
        assertEquals("Xalpha\nbeta\nGAMMA\n", document.get());
    }

    /** A change of no line only runs its after-apply action, in order: the cheap sync-point handshake. */
    @Test
    void aMarkerChangesNothingAndRunsItsAction() {
        List<String> ran = new ArrayList<>();
        sync.startRemoteListening();
        neovim.neovimChanged(BufferChange.marker(() -> ran.add("after")));
        assertEquals(List.of("after"), ran);
        assertEquals("alpha\nbeta\n", document.get());
    }

    @Test
    void nothingChangedPushesNothing() {
        sync.pushDocumentToNeovim();
        sync.pushChangedLinesToNeovim();
        assertEquals(1, neovim.pushed.size());
        assertEquals(List.of(), neovim.regions);
    }

    /** The last line may have gained or lost a final line break: the whole document. */
    @Test
    void aChangeOfTheLastLinePushesTheWholeDocument() throws Exception {
        document.set("alpha\nbeta");
        sync.pushDocumentToNeovim();
        document.replace(document.getLength(), 0, "!");
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of(List.of("alpha", "beta"), List.of("alpha", "beta!")), neovim.pushed);
        assertEquals(List.of(), neovim.regions);
    }

    /** A buffer that cannot be written in part (its first push, say) gets the whole document. */
    @Test
    void aRefusedPartialPushFallsBackToTheWholeDocument() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        neovim.regionsAccepted = false;
        document.replace(0, 0, "X");
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of("Xalpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * A failed partial push leaves Neovim without the typed lines: Neovim's whole-buffer text must
     * not replace the document's then, and the next push writes everything.
     */
    @Test
    void aFailedPartialPushKeepsNeovimsWholeBufferOut() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        sync.startRemoteListening();
        document.replace(0, 0, "X");
        neovim.regionsFail = true;
        try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            sync.pushChangedLinesToNeovim();
            log.assertLogged(Level.SEVERE, "Failed to push the changed lines");
        }
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "beta", "gamma")));
        assertEquals("Xalpha\nbeta\ngamma\n", document.get(), "Neovim's stale buffer is not applied");
        neovim.regionsFail = false;
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of("Xalpha", "beta", "gamma"), neovim.pushed.get(neovim.pushed.size() - 1),
                "the whole document next");
    }

    /** After a partial push, the next one starts from there: only what changed since. */
    @Test
    void eachPartialPushStartsOver() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        sync.pushDocumentToNeovim();
        document.replace(0, 0, "X");
        sync.pushChangedLinesToNeovim();
        document.replace(document.getLineOffset(2), 0, "Y");
        sync.pushChangedLinesToNeovim();
        assertEquals(List.of("0|2|[Xalpha]", "2|0|[Ygamma]"), neovim.regions);
    }

    @Test
    void aPushSendsTheDocumentsLines() {
        sync.pushDocumentToNeovim();
        assertEquals(List.of(List.of("alpha", "beta")), neovim.pushed);
    }

    @Test
    void anEclipseChangeQueuesAPushThatTheRunnerRuns() throws Exception {
        List<String> steps = new ArrayList<>();
        neovim.duringPush = () -> steps.add("push");
        sync.pushLocalChanges(() -> true, push -> {
            steps.add("before");
            push.run();
            steps.add("after");
        });
        document.replace(0, 5, "gamma");
        assertEquals(List.of(), neovim.pushed); // queued, not yet run
        neovim.runQueued();
        assertEquals(List.of(List.of("gamma", "beta")), neovim.pushed);
        assertEquals(List.of("before", "push", "after"), steps);
    }

    @Test
    void aClosedGateQueuesNothing() throws Exception {
        sync.pushLocalChanges(() -> false, null);
        document.replace(0, 5, "gamma");
        assertEquals(List.of(), neovim.queued);
    }

    /** During Eclipse's own change, and only if a push follows it: the caret's move is left to that push. */
    @Test
    void eclipseIsEditingDuringItsOwnChangeOnly() throws Exception {
        List<Boolean> during = new ArrayList<>();
        document.addDocumentListener(new IDocumentListener() { // as the widget: told first, it moves the caret
            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                during.add(sync.isEclipseEditing());
            }
        });
        boolean[] pushing = { true };
        sync.pushLocalChanges(() -> pushing[0], null);
        sync.startRemoteListening();

        document.replace(0, 0, "top\n");
        assertFalse(sync.isEclipseEditing());
        neovim.runQueued();
        neovim.neovimChanged(new BufferChange(1, 2, List.of("ALPHA")));
        pushing[0] = false; // typing in an insert
        document.replace(0, 0, "x");

        assertEquals(List.of(true, false, false), during);
    }

    /**
     * A plug-in wiped the buffer, and Neovim mode was switched off and on: Neovim makes a new, empty
     * buffer, where a plug-in puts a header into every empty file before the document's text comes. That
     * is no change of the document. After the text has come, a change is.
     */
    @Test
    void aChangeOfABufferWithoutTheDocumentsTextIsNotApplied() {
        DocumentBuffer anew = new DocumentBuffer("/ws/a.txt");
        FakeBufferPort port = new FakeBufferPort();
        try (BufferSynchronizer s = new BufferSynchronizer(document, anew, port, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            s.startRemoteListening(); // it followed Neovim before
            port.neovimChanged(new BufferChange(0, 0, List.of("header")));
            assertEquals("alpha\nbeta\n", document.get());

            assertEquals(List.of(), port.queued, "the text is on its way");

            port.duringPush = () -> {
                port.neovimChanged(new BufferChange(0, 1, List.of("alpha", "beta"))); // the load's own event
                anew.markLoaded(); // Neovim's answer
            };
            s.pushDocumentToNeovim();
            assertEquals("alpha\nbeta\n", document.get());
            assertEquals(List.of(), port.queued, "loaded once: a second push could take back a key typed meanwhile");
            port.neovimChanged(new BufferChange(0, 0, List.of("header")));
            assertEquals("header\nalpha\nbeta\n", document.get());
        }
    }

    /** The first load failed (Neovim did not answer in time): the next change in the empty buffer asks for it again. */
    @Test
    void aFirstLoadThatFailedIsTriedAgainAtTheNextChange() {
        DocumentBuffer anew = new DocumentBuffer("/ws/a.txt");
        FakeBufferPort port = new FakeBufferPort();
        try (BufferSynchronizer s = new BufferSynchronizer(document, anew, port, UiExecutor.IMMEDIATE);
                ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            s.pushLocalChanges(() -> true, null);
            port.duringPush = () -> {
                throw new IllegalStateException("Neovim did not answer");
            };
            s.pushDocumentToNeovim();
            port.duringPush = () -> {
                port.neovimChanged(new BufferChange(0, 1, List.of("alpha", "beta"))); // the load's own event
                anew.markLoaded(); // Neovim's answer
            };

            port.neovimChanged(new BufferChange(0, 1, List.of("typed")));
            assertEquals("alpha\nbeta\n", document.get());
            port.pushed.clear();
            port.runQueued();
            assertEquals(List.of(List.of("alpha", "beta")), port.pushed);
            assertEquals(List.of(), port.queued, "once");
        }
    }

    @Test
    void aNeovimChangeIsAppliedToTheDocumentWithoutAnEcho() {
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        neovim.neovimChanged(new BufferChange(1, 2, List.of("BETA")));
        assertEquals("alpha\nBETA\n", document.get());
        assertEquals(List.of(), neovim.queued); // Neovim's own change is not pushed back
    }

    /**
     * {@code o} on the last line of a file without a final newline adds one empty line, and the full
     * sync that follows (Neovim sends one when insert mode starts) adds none: the synchronizer
     * remembers from the push that the file had no final newline, although the document now ends
     * with a line break. It used to read that line break as a final newline and show two empty lines.
     */
    @Test
    void oOnTheLastLineOfAFileWithoutAFinalNewlineAddsOneLine() {
        IDocument noFinalNewline = new Document("alpha\nbeta");
        try (BufferSynchronizer noeol = new BufferSynchronizer(noFinalNewline, neovim, UiExecutor.IMMEDIATE)) {
            noeol.pushDocumentToNeovim();
            noeol.startRemoteListening();

            neovim.neovimChanged(new BufferChange(2, 2, List.of(""))); // o
            assertEquals("alpha\nbeta\n", noFinalNewline.get());
            neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "beta", "")));
            assertEquals("alpha\nbeta\n", noFinalNewline.get(), "the full sync adds no second empty line");
            neovim.neovimChanged(new BufferChange(3, 3, List.of(""))); // o again, on the empty line
            assertEquals("alpha\nbeta\n\n", noFinalNewline.get());
        }
    }

    /**
     * A push that fails leaves Neovim without the document (an empty buffer, on the first load), so
     * Neovim's next whole-buffer text is not applied: it would empty the Eclipse document, which a
     * save then writes (file-by-file security review of 0.2.1: a file of 33,000 lines failed to
     * load). The next push sends everything again.
     */
    @Test
    void afterAFailedPushNeovimsWholeBufferDoesNotReplaceTheDocument() {
        IDocument doc = new Document("keep\nthis\n");
        neovim.duringPush = () -> {
            throw new IllegalStateException("Lua: stack overflow (expected by the test)");
        };
        try (BufferSynchronizer sync = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE);
                ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            sync.pushDocumentToNeovim();
            log.assertLogged(Level.SEVERE, "Failed to push document to Neovim");
            sync.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, -1, List.of(""))); // Neovim's empty buffer
            assertEquals("keep\nthis\n", doc.get(), "not emptied");

            neovim.duringPush = () -> { };
            sync.pushDocumentToNeovim();
            assertEquals(List.of("keep", "this"), neovim.pushed.get(neovim.pushed.size() - 1), "pushed again");
        }
    }

    /**
     * A push keeps a file without a final newline that way: the empty last line that {@code o} made
     * is sent as a line, so {@code Go} after Esc goes to it and adds a second one, as in Vim.
     */
    @Test
    void aPushKeepsAnEmptyLastLineOfAFileWithoutAFinalNewline() {
        IDocument noFinalNewline = new Document("alpha");
        try (BufferSynchronizer noeol = new BufferSynchronizer(noFinalNewline, neovim, UiExecutor.IMMEDIATE)) {
            noeol.pushDocumentToNeovim();
            noeol.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 1, List.of(""))); // o: "alpha\n", no final newline
            noeol.pushDocumentToNeovim(); // Esc

            assertEquals(List.of(List.of("alpha"), List.of("alpha", "")), neovim.pushed);
            neovim.neovimChanged(new BufferChange(2, 2, List.of(""))); // Go
            // A document with no line break yet gets the platform's (CRLF on Windows), as when typed.
            String nl = LineDelimiters.of(noFinalNewline);
            assertEquals("alpha" + nl + nl, noFinalNewline.get());
        }
    }

    /** A "\r" Neovim keeps inside line 1 is not the file's delimiter; a file of "\r" alone keeps it. */
    @Test
    void theDelimiterLooksPastACarriageReturnInsideALine() {
        assertEquals("\n", LineDelimiters.of(new Document("\ra\nb\n")));
        assertEquals("\r\n", LineDelimiters.of(new Document("x\ry\r\nb\r\n")));
        assertEquals("\r", LineDelimiters.of(new Document("a\rb\r")));
        assertEquals("\n", LineDelimiters.of(new Document("a\nb\n")));
    }

    /**
     * A file loses its final newline when Eclipse deletes its last line break (Backspace at the end
     * in insert mode): Neovim's changes are then applied to a file without one.
     */
    @Test
    void deletingTheLastLineBreakInEclipseDropsTheFinalNewline() throws Exception {
        IDocument doc = new Document("alpha\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushDocumentToNeovim();
            doc.replace(5, 1, "");
            s.pushDocumentToNeovim();
            s.startRemoteListening();

            assertEquals(List.of(List.of("alpha"), List.of("alpha")), neovim.pushed);
            neovim.neovimChanged(new BufferChange(1, 1, List.of(""))); // o
            // The document has no line break left, so the new one is the platform's (CRLF on Windows).
            String nl = LineDelimiters.of(doc);
            assertEquals("alpha" + nl, doc.get());
            neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "")));
            assertEquals("alpha" + nl, doc.get(), "no second empty line");
        }
    }

    /**
     * Undoing a Neovim change brings the document back to the stamp it had before, every time, so
     * an editor saved at that stamp is clean again (see {@link UndoSteps}). Without a new undo step
     * per change, the second round restored a stale stamp and the file stayed marked as changed.
     */
    @Test
    void undoingANeovimChangeRestoresTheStampBeforeIt() throws Exception {
        IDocument doc = new Document("alpha\nbeta\ngamma\n");
        DocumentUndoManagerRegistry.connect(doc);
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            org.eclipse.text.undo.IDocumentUndoManager undo =
                    DocumentUndoManagerRegistry.getDocumentUndoManager(doc);
            undo.connect(this); // as the editor's text viewer does
            s.pushDocumentToNeovim();
            s.startRemoteListening();
            for (int round = 0; round < 3; round++) {
                long saved = ((IDocumentExtension4) doc).getModificationStamp(); // as if saved here
                neovim.neovimChanged(new BufferChange(2, 2, List.of("beta"))); // yyp on line 2
                neovim.keyHandled();
                assertEquals("alpha\nbeta\nbeta\ngamma\n", doc.get());
                undo.undo(); // Ctrl+Z
                assertEquals("alpha\nbeta\ngamma\n", doc.get());
                assertEquals(saved, ((IDocumentExtension4) doc).getModificationStamp(), "round " + round);
            }
        } finally {
            DocumentUndoManagerRegistry.getDocumentUndoManager(doc).disconnect(this);
            DocumentUndoManagerRegistry.disconnect(doc);
        }
    }

    /**
     * The changes of one Neovim command are one undo step: {@code J} changes line 1 and deletes line
     * 2, and one Ctrl+Z undoes both. The next command is a step of its own.
     */
    @Test
    void theChangesOfOneNeovimCommandAreOneUndoStep() throws Exception {
        IDocument doc = new Document("alpha\nbeta\ngamma\n");
        DocumentUndoManagerRegistry.connect(doc);
        org.eclipse.text.undo.IDocumentUndoManager undo =
                DocumentUndoManagerRegistry.getDocumentUndoManager(doc);
        undo.connect(this);
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushDocumentToNeovim();
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("alpha beta"))); // J: two changes
            neovim.neovimChanged(new BufferChange(1, 2, List.of()));
            neovim.keyHandled();
            neovim.neovimChanged(new BufferChange(1, 2, List.of())); // dd on gamma: the next command
            neovim.keyHandled();
            assertEquals("alpha beta\n", doc.get());

            undo.undo();
            assertEquals("alpha beta\ngamma\n", doc.get(), "one Ctrl+Z undoes dd");
            undo.undo();
            assertEquals("alpha\nbeta\ngamma\n", doc.get(), "one more undoes all of J");
        } finally {
            undo.disconnect(this);
            DocumentUndoManagerRegistry.disconnect(doc);
        }
    }

    @Test
    void closeUnregistersFromTheSession() {
        sync.startRemoteListening();
        assertEquals(1, neovim.listeners.size());
        sync.close();
        assertTrue(neovim.listeners.isEmpty());
    }

    @Test
    void aNeovimChangeFromASessionThreadIsAppliedOnTheUiThread() {
        HeldUi ui = new HeldUi();
        try (BufferSynchronizer offThread = new BufferSynchronizer(document, neovim, ui)) {
            offThread.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
            assertEquals("alpha\nbeta\n", document.get()); // not on the session thread
            ui.runHeld();
            assertEquals("ALPHA\nbeta\n", document.get());
        }
    }

    @Test
    void aChangeStillWaitingForTheUiThreadWhenTheEditorClosesIsDropped() {
        HeldUi ui = new HeldUi();
        BufferSynchronizer offThread = new BufferSynchronizer(document, neovim, ui);
        offThread.startRemoteListening();
        neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
        offThread.close();
        ui.runHeld();
        assertEquals("alpha\nbeta\n", document.get());
    }

    @Test
    void withoutAUiNeovimsChangesAreDropped() {
        HeldUi ui = new HeldUi();
        ui.available = false;
        try (BufferSynchronizer offThread = new BufferSynchronizer(document, neovim, ui)) {
            offThread.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
            assertTrue(ui.held.isEmpty());
        }
    }

    // ---- bursts: several edits in a row, from either side ----

    @Test
    void aBurstOfEclipseEditsQueuesOnePushWithTheFinalText() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        for (int i = 0; i < 20; i++) {
            document.replace(0, 0, "x"); // e.g. a formatter making many small edits
        }
        assertEquals(1, neovim.queued.size());
        neovim.runQueued();
        assertEquals(List.of(List.of("x".repeat(20) + "alpha", "beta")), neovim.pushed);
    }

    @Test
    void anEditWhileAPushRunsQueuesOneMore() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        neovim.duringPush = () -> {
            neovim.duringPush = () -> { };
            replace(0, 5, "gamma"); // Eclipse changes the document while the push is on its way
        };
        document.replace(0, 5, "omega");
        neovim.runQueued();
        assertEquals(1, neovim.queued.size(), "the later edit must not be lost");
        neovim.runQueued();
        assertEquals(List.of(List.of("omega", "beta"), List.of("gamma", "beta")), neovim.pushed);
        assertTrue(neovim.queued.isEmpty(), "no push loop");
    }

    @Test
    void manyNeovimChangesInARowApplyInOrderWithoutEchoes() {
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        for (int i = 1; i <= 50; i++) {
            neovim.neovimChanged(new BufferChange(0, 1, List.of("line " + i))); // e.g. a macro's steps
        }
        assertEquals("line 50\nbeta\n", document.get());
        assertTrue(neovim.queued.isEmpty());
    }

    @Test
    void neovimChangesAddingAndRemovingLinesKeepTheRestInPlace() {
        IDocument doc = VimText.parse(VimText.SAMPLE).document();
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 1, List.of("new", "lines"))); // o, twice
            neovim.neovimChanged(new BufferChange(0, 1, List.of()));              // dd on line 1
            neovim.neovimChanged(new BufferChange(3, 4, List.of("aé ü!")));       // A! on "aé ü"
            assertEquals("new\nlines\n\tindented with a tab\naé ü!\nsmile 😀 end\n\nlast\n", doc.get());
        }
    }

    @Test
    void anEditMadeInReactionToNeovimsChangeIsPushedBack() {
        // Linked mode (a rename) mirrors each change into the other occurrences with a
        // post-notification replace, inside Neovim's own change. Neovim must learn about the mirror.
        IDocument doc = new Document("foo = foo\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            s.startRemoteListening();
            mirrorFirstWordInto(doc, 6);
            neovim.neovimChanged(new BufferChange(0, 1, List.of("bar = foo")));
            assertEquals("bar = bar\n", doc.get());
            assertEquals(1, neovim.queued.size());

            // Before the push runs, Neovim's own full re-sync arrives, still without the mirror. It is
            // stale: applying it would undo the mirror.
            neovim.neovimChanged(new BufferChange(0, -1, List.of("bar = foo")));
            assertEquals("bar = bar\n", doc.get());

            neovim.runQueued();
            assertEquals(List.of(List.of("bar = bar")), neovim.pushed);
            assertTrue(neovim.queued.isEmpty(), "no push loop");

            // After the push Neovim is up to date again, so full re-syncs apply.
            neovim.neovimChanged(new BufferChange(0, -1, List.of("baz = baz")));
            assertEquals("baz = baz\n", doc.get());
        }
    }

    /**
     * Ctrl-V Ctrl-M at the start of line 1 of "a\nb\nc\n" (as line 0 of Neovim's buffer "x"): Neovim's
     * line "\ra" is two lines in Eclipse. Without a push back, Neovim's next {@code j dd} (delete
     * line 2, "b") would delete "a" here. Neovim splits its line as Eclipse does, and its later
     * changes land on the right lines; its full sync before the split has the same text, and the
     * document keeps its "\n" line breaks (the delimiter is not taken from the "\r"'s line).
     */
    @Test
    void aCarriageReturnInsideANeovimLineIsSplitInNeovimSoBothCountTheSameLines() {
        IDocument doc = new Document("a\nb\nc\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("\ra")));
            assertEquals("\ra\nb\nc\n", doc.get(), "the carriage return is kept, as Neovim has it");
            assertEquals(1, neovim.queued.size(), "Neovim's split is queued");

            neovim.neovimChanged(new BufferChange(0, -1, List.of("\ra", "b", "c")));
            assertEquals("\ra\nb\nc\n", doc.get(), "the full sync changes nothing: its lines are joined with \"\\n\"");
            assertEquals(1, neovim.queued.size(), "one split for both");

            neovim.runQueued();
            assertEquals(List.of(Map.of(0, List.of("", "a"))), neovim.splits, "the document's lines for Neovim's line 0");
            assertEquals(List.of(), neovim.pushed, "Neovim splits its lines itself");
            neovim.neovimChanged(new BufferChange(0, 1, List.of("", "a"))); // the split's line event
            assertEquals("\ra\nb\nc\n", doc.get(), "the same lines");
            assertTrue(neovim.queued.isEmpty(), "no split loop");

            // Neovim now has "", "a", "b", "c": "dd" on "b" is line 2 on both sides.
            neovim.neovimChanged(new BufferChange(2, 3, List.of()));
            assertEquals("\ra\nc\n", doc.get());
        }
    }

    /**
     * Ctrl+A, Delete, then {@code u}, as line events and as the whole text: the text comes back with its final
     * newline. The empty line Eclipse shows after that is no part of Neovim's last line; taken for one,
     * Neovim would be told to split "two" and get a line that is not in the document. Later changes land
     * on their lines.
     */
    @Test
    void anUndoneDeleteOfTheWholeTextBringsTheFinalNewlineBackAndSplitsNothing() {
        for (BufferChange undo : List.of(new BufferChange(0, 1, List.of("one", "two")),
                new BufferChange(0, -1, List.of("one", "two")))) {
            FakeBufferPort port = new FakeBufferPort();
            IDocument doc = new Document("one\ntwo\n");
            try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                s.pushLocalChanges(() -> true, null);
                s.pushDocumentToNeovim();
                doc.set(""); // Ctrl+A, Delete
                port.runQueued();
                assertEquals(List.of(""), port.pushed.get(port.pushed.size() - 1));

                port.neovimChanged(undo);
                assertEquals("one\ntwo\n", doc.get(), undo.toString());
                port.runQueued();
                assertEquals(List.of(), port.splits, undo.toString());
                port.neovimChanged(new BufferChange(0, -1, List.of("one", "two")));
                assertEquals("one\ntwo\n", doc.get(), "a full sync changes nothing");
                port.neovimChanged(new BufferChange(2, 2, List.of("three"))); // Go
                assertEquals("one\ntwo\nthree\n", doc.get());
            }
        }
    }

    /**
     * A file keeps its own line ends when a change leaves it no line break to read them from: emptied, or
     * down to one line. Each kind is tried, so that one is not this computer's own and the test means
     * something on every system.
     */
    @Test
    void anEmptiedTextKeepsItsLineEndsForWhatComesNext() {
        for (String nl : List.of("\n", "\r\n", "\r")) {
            String name = nl.replace("\r", "CR").replace("\n", "LF");
            FakeBufferPort port = new FakeBufferPort();
            IDocument doc = new Document("one" + nl + "two" + nl);
            try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                s.pushLocalChanges(() -> true, null);
                s.pushDocumentToNeovim();
                port.neovimChanged(new BufferChange(0, 2, List.of())); // ggdG
                assertEquals("", doc.get(), name);
                assertEquals(nl, TextUtilities.getDefaultLineDelimiter(doc), name + ": what Eclipse's Enter types");
                port.neovimChanged(new BufferChange(0, 1, List.of("one", "two"))); // u
                assertEquals("one" + nl + "two" + nl, doc.get(), name + " emptied by Neovim");

                doc.set(""); // Ctrl+A, Delete
                port.runQueued();
                port.neovimChanged(new BufferChange(0, 1, List.of("one", "two"))); // u
                assertEquals("one" + nl + "two" + nl, doc.get(), name + " emptied by Eclipse");

                doc.set("one"); // one line, typed in place of all: Neovim's next change ends it as the file's did
                port.runQueued();
                port.neovimChanged(new BufferChange(1, 1, List.of("two"))); // o
                assertEquals("one" + nl + "two" + nl, doc.get(), name + " down to one line");
            }
        }
    }

    /**
     * A {@code ^M} Neovim puts into the only line, and takes out again, is no line end of the file: the next line
     * begins with the file's own, or, in a text that never had one, with the project's (set as the file was opened).
     */
    @Test
    void aCarriageReturnTypedAndDeletedIsNotTheFilesLineEnd() {
        for (String nl : List.of("\n", "\r\n")) {
            for (boolean hadLines : new boolean[] { true, false }) {
                FakeBufferPort port = new FakeBufferPort();
                Document doc = new Document(hadLines ? "one" + nl + "two" + nl : "foo");
                if (!hadLines) {
                    doc.setInitialLineDelimiter(nl);
                }
                String name = nl.replace("\r", "CR").replace("\n", "LF") + ", had lines: " + hadLines;
                try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                    s.pushLocalChanges(() -> true, null);
                    doc.set("foo");
                    port.runQueued();
                    port.neovimChanged(new BufferChange(0, 1, List.of("f\roo"))); // Ctrl-V Enter
                    assertEquals(nl, LineDelimiters.of(doc), name + ": with the ^M");
                    port.neovimChanged(new BufferChange(0, 1, List.of("foo"))); // u
                    assertEquals(nl, LineDelimiters.of(doc), name);
                    port.neovimChanged(new BufferChange(1, 1, List.of("two"))); // o
                    assertTrue(doc.get().startsWith("foo" + nl + "two"), name + ": " + doc.get());
                }
            }
        }
    }

    /**
     * A {@code ^M} at the end of the first line of a {@code \n} file reads as {@code \r\n} with the {@code \n}
     * behind it. The other lines keep {@code \n}, as in Vim: Neovim's next whole text gave all of them
     * {@code \r\n}. The same if every line gets a {@code ^M}, and a line put in later has the file's own.
     */
    @Test
    void aCarriageReturnOnTheFirstLineLeavesTheOthersAsTheyWere() {
        for (List<String> changed : List.of(List.of("a\r", "b", "c"), List.of("a\r", "b\r", "c\r"))) {
            FakeBufferPort port = new FakeBufferPort();
            IDocument doc = new Document("a\nb\nc\n");
            try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                s.pushLocalChanges(() -> true, null);
                s.pushDocumentToNeovim();
                port.neovimChanged(new BufferChange(0, 3, changed)); // :call setline(...)
                assertEquals(String.join("\n", changed) + "\n", doc.get());
                port.neovimChanged(new BufferChange(3, 3, List.of("x"))); // Go
                assertEquals(String.join("\n", changed) + "\nx\n", doc.get());
                port.neovimChanged(new BufferChange(0, -1, List.of("a", "b", "c", "x")));
                assertEquals("a\nb\nc\nx\n", doc.get(), "the whole text has one kind (OwnLineBreaks), the file's own");
            }
        }
    }

    /**
     * Eclipse converts a file into which Neovim once put a {@code ^M}: the new line ends stay, for Neovim's next line
     * and its next whole text. At once ({@code set}, a file read again), or line by line (Convert Line Delimiters To).
     */
    @Test
    void aFileEclipseConvertsAfterACarriageReturnStaysConverted() throws Exception {
        for (boolean atOnce : new boolean[] { true, false }) {
            FakeBufferPort port = new FakeBufferPort();
            IDocument doc = new Document("one\ntwo\n");
            try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                s.pushLocalChanges(() -> true, null);
                s.pushDocumentToNeovim();
                port.neovimChanged(new BufferChange(1, 2, List.of("t\rwo")));
                port.neovimChanged(new BufferChange(1, 2, List.of("two"))); // u
                if (atOnce) {
                    doc.set("one\r\ntwo\r\n");
                } else {
                    doc.replace(7, 1, "\r\n");
                    assertEquals("\n", LineDelimiters.of(doc), "half converted");
                    doc.replace(3, 1, "\r\n");
                }
                port.runQueued();
                port.neovimChanged(new BufferChange(2, 2, List.of("three")));
                assertEquals("one\r\ntwo\r\nthree\r\n", doc.get());
                port.neovimChanged(new BufferChange(0, -1, List.of("one", "2", "three")));
                assertEquals("one\r\n2\r\nthree\r\n", doc.get());
            }
        }
    }

    /** Typing in Eclipse is no conversion: a file whose lines Neovim all gave a {@code ^M} is still a {@code \n} file. */
    @Test
    void anEditInEclipseLeavesTheFilesLineEndAfterCarriageReturns() throws Exception {
        FakeBufferPort port = new FakeBufferPort();
        IDocument doc = new Document("a\nb\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            port.neovimChanged(new BufferChange(0, 2, List.of("a\r", "b\r")));
            doc.replace(0, 0, "x");
            assertEquals("\n", LineDelimiters.of(doc));
        }
    }

    /** The line ends of a text that has some are its own, whatever it had before (a file read again). */
    @Test
    void aTextWithNewLineEndsKeepsThoseOnceEmptied() {
        FakeBufferPort port = new FakeBufferPort();
        IDocument doc = new Document("one\ntwo\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            doc.set("one\r\ntwo\r\n");
            port.runQueued();
            port.neovimChanged(new BufferChange(0, 2, List.of()));
            port.neovimChanged(new BufferChange(0, 1, List.of("one", "two")));
            assertEquals("one\r\ntwo\r\n", doc.get());
        }
    }

    /**
     * The whole text is deleted, in Neovim ({@code ggdG}) or in Eclipse (Ctrl+A, Delete), and typed anew in an insert,
     * which begins with a full sync: the file keeps its final newline. An Enter typed last leaves an empty line
     * in Neovim too, so the caret on it has a place there.
     */
    @Test
    void textTypedInPlaceOfAllKeepsTheFinalNewline() {
        for (boolean inNeovim : new boolean[] { true, false }) {
            for (Map.Entry<String, List<String>> typed : Map.of("abc", List.of("abc"), "abc\ndef", List.of("abc", "def"),
                    "abc\n", List.of("abc", "")).entrySet()) {
                FakeBufferPort port = new FakeBufferPort();
                IDocument doc = new Document("one\ntwo\n");
                try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                    boolean[] typing = { false };
                    s.pushLocalChanges(() -> !typing[0], null);
                    s.setInsertMode(() -> typing[0]);
                    s.pushDocumentToNeovim();
                    if (inNeovim) {
                        port.neovimChanged(new BufferChange(0, 2, List.of()));
                    } else {
                        doc.set("");
                        port.runQueued();
                    }
                    assertEquals("", doc.get());
                    typing[0] = true;
                    port.neovimChanged(new BufferChange(0, -1, List.of(""))); // i
                    doc.replace(0, 0, typed.getKey());
                    typing[0] = false;
                    s.insertEnded(true);
                    s.pushDocumentToNeovim(); // Esc

                    String what = typed + (inNeovim ? " after ggdG" : " after Delete");
                    assertEquals(typed.getKey() + "\n", doc.get(), what);
                    assertEquals(typed.getValue(), port.pushed.get(port.pushed.size() - 1), what);
                    assertEquals(List.of(), port.splits, what);
                } catch (BadLocationException e) {
                    fail(e);
                }
            }
        }
    }

    /**
     * An insert in an emptied file gives it the final newline, in the file's own kind, and takes it back if nothing
     * was entered: then the document is at the state from before, so Eclipse shows the file as unchanged, and
     * Ctrl+Z brings back the old text. With an undo history and without one. {@code x} changes nothing at all.
     */
    @Test
    void anInsertWithoutTextLeavesAnEmptiedFileAsItWas() throws Exception {
        for (String file : new String[] { "one\ntwo\n", "one\r\ntwo\r\n", "one", "" }) {
            for (boolean history : new boolean[] { true, false }) {
                FakeBufferPort port = new FakeBufferPort();
                Document doc = new Document(file);
                if (file.contains("\r\n")) {
                    doc.setInitialLineDelimiter("\r\n"); // as the editor does, from the file
                }
                String what = file + (history ? "" : ", no history");
                String delimiter = file.endsWith("\n") ? file.contains("\r\n") ? "\r\n" : "\n" : "";
                if (history) {
                    DocumentUndoManagerRegistry.connect(doc);
                    DocumentUndoManagerRegistry.getDocumentUndoManager(doc).connect(this);
                }
                try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                    boolean[] typing = { false };
                    s.pushLocalChanges(() -> !typing[0], null);
                    s.setInsertMode(() -> typing[0]);
                    s.pushDocumentToNeovim();
                    doc.set("");
                    port.runQueued();
                    long empty = doc.getModificationStamp();
                    int pushes = port.pushed.size();
                    port.neovimChanged(new BufferChange(0, -1, List.of(""))); // x
                    assertEquals(empty, doc.getModificationStamp(), what);

                    for (int i = 0; i < 2; i++) {
                        typing[0] = true;
                        port.neovimChanged(new BufferChange(0, -1, List.of(""))); // i
                        assertEquals(delimiter, doc.get(), what);
                        s.insertEnded(true); // told late, of an insert before this one
                        assertEquals(delimiter, doc.get(), what);
                        typing[0] = false;
                        s.insertEnded(true); // Esc
                        assertEquals("", doc.get(), what);
                        assertEquals(empty, doc.getModificationStamp(), what);
                    }
                    port.runQueued();
                    assertEquals(pushes, port.pushed.size(), "Neovim has one empty line all along: " + what);
                    if (history && !file.isEmpty()) {
                        DocumentUndoManagerRegistry.getDocumentUndoManager(doc).undo();
                        assertEquals(file, doc.get(), what);
                    }
                } finally {
                    if (history) {
                        DocumentUndoManagerRegistry.getDocumentUndoManager(doc).disconnect(this);
                        DocumentUndoManagerRegistry.disconnect(doc);
                    }
                }
            }
        }
    }

    /** Saved in the insert: the file has the line break now, so it stays, also at the end of a later insert. */
    @Test
    void theLineBreakOfAnInsertStaysOnceSaved() {
        FakeBufferPort port = new FakeBufferPort();
        IDocument doc = new Document("one\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
            boolean[] typing = { false };
            s.pushLocalChanges(() -> !typing[0], null);
            s.setInsertMode(() -> typing[0]);
            s.pushDocumentToNeovim();
            doc.set("");
            port.runQueued();
            typing[0] = true;
            port.neovimChanged(new BufferChange(0, -1, List.of("")));
            typing[0] = false;
            s.insertEnded(false);
            assertEquals("\n", doc.get());
            s.insertEnded(true);
            assertEquals("\n", doc.get());
        }
    }

    /** Text that was entered and deleted again is a change: the insert's line break stays, as Vim writes one. */
    @Test
    void anInsertWithTextKeepsItsLineBreak() throws Exception {
        FakeBufferPort port = new FakeBufferPort();
        IDocument doc = new Document("one\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
            boolean[] typing = { false };
            s.pushLocalChanges(() -> !typing[0], null);
            s.setInsertMode(() -> typing[0]);
            s.pushDocumentToNeovim();
            doc.set("");
            port.runQueued();
            typing[0] = true;
            port.neovimChanged(new BufferChange(0, -1, List.of("")));
            doc.replace(0, 0, "a");
            doc.replace(0, 1, "");
            typing[0] = false;
            s.insertEnded(true);
            assertEquals("\n", doc.get());
        }
    }

    /**
     * A text without a last line break pasted over the whole file, then {@code u} (as line events or as the
     * whole text) or Ctrl+Z: the file's own last line break is back, Neovim has no line more than the
     * document shows, and the next change lands on its line.
     */
    @Test
    void anUndoneTextPastedOverAllGivesTheFinalNewlineBack() {
        List<String> back = List.of("one", "two");
        for (List<BufferChange> undo : List.of(List.of(new BufferChange(0, 1, back)), List.of(new BufferChange(0, -1, back)),
                List.of(new BufferChange(0, 0, back), new BufferChange(2, 3, List.of())), List.<BufferChange>of())) {
            FakeBufferPort port = new FakeBufferPort();
            IDocument doc = new Document("one\ntwo\n");
            try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                s.pushLocalChanges(() -> true, null);
                s.pushDocumentToNeovim();
                long stamp = ((IDocumentExtension4) doc).getModificationStamp();
                doc.set("x");
                port.runQueued();
                assertEquals(List.of("x"), port.pushed.get(port.pushed.size() - 1));

                undo.forEach(port::neovimChanged);
                if (undo.isEmpty()) {
                    ((IDocumentExtension4) doc).set("one\ntwo\n", stamp); // Ctrl+Z
                    port.runQueued();
                    assertEquals(back, port.pushed.get(port.pushed.size() - 1));
                }
                assertEquals("one\ntwo\n", doc.get(), undo.toString());
                port.runQueued();
                assertEquals(List.of(), port.splits, undo.toString());
                port.neovimChanged(new BufferChange(1, 2, List.of())); // Gdd
                assertEquals("one\n", doc.get(), undo.toString());
            }
        }
    }

    /**
     * The whole text deleted, by {@code ggdG} or by Eclipse, a text without a last line break pasted, {@code u},
     * {@code u}, as line events and as whole texts: the file is as it was.
     */
    @Test
    void anUndoneTextPastedIntoAnEmptiedFileGivesTheFinalNewlineBack() {
        for (boolean inNeovim : new boolean[] { true, false }) {
            for (boolean whole : new boolean[] { true, false }) {
                FakeBufferPort port = new FakeBufferPort();
                IDocument doc = new Document("one\ntwo\n");
                String what = "emptied by Neovim: " + inNeovim + ", whole texts: " + whole;
                try (BufferSynchronizer s = new BufferSynchronizer(doc, port, UiExecutor.IMMEDIATE)) {
                    s.pushLocalChanges(() -> true, null);
                    s.pushDocumentToNeovim();
                    if (inNeovim) {
                        port.neovimChanged(new BufferChange(0, 2, List.of()));
                    } else {
                        doc.set("");
                    }
                    port.runQueued();
                    doc.set("x");
                    port.runQueued();
                    port.neovimChanged(new BufferChange(0, whole ? -1 : 1, List.of("")));
                    assertEquals("", doc.get(), what);
                    port.neovimChanged(new BufferChange(0, whole ? -1 : 1, List.of("one", "two")));
                    assertEquals("one\ntwo\n", doc.get(), what);
                }
            }
        }
    }

    /**
     * The split names the synchronizer's own buffer, not "the attached one": it runs on the input
     * thread after the keys before it, and by then the user may have switched to another editor,
     * whose buffer would be tried instead (and this one never split).
     */
    @Test
    void theSplitIsForTheSynchronizersOwnBuffer() {
        IDocument doc = new Document("a\nb\n");
        DocumentBuffer buffer = new DocumentBuffer("/ws/p/a.txt");
        buffer.markLoaded();
        try (BufferSynchronizer s = new BufferSynchronizer(doc, buffer, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> true, null);
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("\ra")));
            neovim.runQueued();
            assertEquals(List.of(Map.of(0, List.of("", "a"))), neovim.splits);
            assertEquals(1, neovim.splitBuffers.size());
            assertSame(buffer, neovim.splitBuffers.get(0));
        }
    }

    /**
     * {@code qa i Ctrl-V Ctrl-M b Esc q} on "a" (line 3 of x, y, z, a, c): while a macro is recorded
     * Neovim types the whole insert, its keys in flight. The split is queued behind them, so the
     * line events of the keys before it use Neovim's numbers, one line fewer than Eclipse's below the
     * split; they land on the right lines all the same, and so does the full sync after Esc. Before,
     * the event for "b" replaced only Eclipse's line 3 and left a second "a", and the full sync after
     * Esc was skipped. No push is needed (the insert's gate stays closed throughout).
     */
    @Test
    void aSplitLineInANeovimDrivenInsertKeepsTheLinesUntilNeovimSplitsIt() {
        IDocument doc = new Document("x\ny\nz\na\nc\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> false, null); // insert mode
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(3, 4, List.of("\ra"))); // Ctrl-V Ctrl-M
            neovim.neovimChanged(new BufferChange(3, 4, List.of("\rba"))); // b, before the split ran
            assertEquals("x\ny\nz\n\rba\nc\n", doc.get());
            neovim.neovimChanged(new BufferChange(4, 4, List.of("d"))); // o d: below Neovim's line 3
            assertEquals("x\ny\nz\n\rba\nd\nc\n", doc.get());
            neovim.neovimChanged(new BufferChange(0, -1, List.of("x", "y", "z", "\rba", "d", "c"))); // after Esc
            assertEquals("x\ny\nz\n\rba\nd\nc\n", doc.get(), "Neovim's full sync is applied: it has the same text");

            neovim.runQueued();
            assertEquals(List.of(Map.of(3, List.of("", "ba"))), neovim.splits);
            neovim.neovimChanged(new BufferChange(3, 4, List.of("", "ba"))); // the split's line event
            neovim.neovimChanged(new BufferChange(6, 7, List.of())); // dd on "c": the same line on both sides
            assertEquals("x\ny\nz\n\rba\nd\n", doc.get());
            assertEquals(List.of(), neovim.pushed);
        }
    }

    /**
     * {@code Ctrl-R a} in an insert Eclipse types, register a holding "1\r2": Neovim drives while it
     * waits for the register name, inserts the register and hands typing back to Eclipse after a full
     * sync. That sync is applied (it used to be skipped once the split marked Neovim behind), but
     * lets Eclipse type only once Neovim has split the line, so that the caret is where the split
     * put Neovim's cursor (Eclipse's line 1, not line 0) when Eclipse types.
     */
    @Test
    void aSplitLineBeforeAHandBackLetsEclipseTypeOnlyAfterNeovimSplitIt() {
        IDocument doc = new Document("a\nb\n");
        List<String> order = new ArrayList<>();
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> false, null); // insert mode throughout
            s.setCaretKeeper((edit, eclipseAhead) -> () -> order.add("caret"));
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(0, 1, List.of("a1\r2")));
            neovim.neovimChanged(new BufferChange(0, -1, List.of("a1\r2", "b"), () -> order.add("Eclipse types")));
            assertEquals("a1\r2\nb\n", doc.get());
            assertTrue(!order.contains("Eclipse types"), "not before the split: " + order);

            order.clear();
            neovim.duringSplit = () -> neovim.neovimChanged(new BufferChange(0, 1, List.of("a1", "2")));
            neovim.runQueued();
            assertEquals(List.of("caret", "caret", "Eclipse types"), order,
                    "the split's event, then the caret on the cursor the split reported, then the typing");
            assertEquals("a1\r2\nb\n", doc.get());
            neovim.neovimChanged(new BufferChange(2, 3, List.of("B"))); // Neovim counts 3 lines now
            assertEquals("a1\r2\nB\n", doc.get());
        }
    }

    /**
     * Ctrl-V Ctrl-M at the end of "beta1", then "2" and "x". The "\r" typed before the "\n" goes in with
     * it, as one line break (inserted alone, a JFace document counts it as a line of its own), and with
     * the "2" Neovim's one line is two here; each key's line event still lands on its lines, and the "2" goes
     * between the carriage return and the newline. The split Neovim is asked for has the document's
     * lines.
     */
    @Test
    void aCarriageReturnTypedAtALinesEndThenTextAfterItGivesNeovimsText() {
        IDocument doc = new Document("alpha\nbeta1\ngamma\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> false, null);
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 2, List.of("beta1\r")));
            assertEquals("alpha\nbeta1\r\ngamma\n", doc.get());
            assertEquals(4, doc.getNumberOfLines(), "one line, as in Neovim");
            neovim.neovimChanged(new BufferChange(1, 2, List.of("beta1\r2")));
            assertEquals("alpha\nbeta1\r2\ngamma\n", doc.get());
            neovim.neovimChanged(new BufferChange(1, 2, List.of("beta1\r2x")));
            assertEquals("alpha\nbeta1\r2x\ngamma\n", doc.get());
            neovim.neovimChanged(new BufferChange(2, 3, List.of("GAMMA"))); // below the split line
            assertEquals("alpha\nbeta1\r2x\nGAMMA\n", doc.get());
            neovim.runQueued();
            assertEquals(List.of(Map.of(1, List.of("beta1", "2x"))), neovim.splits);
        }
    }

    /**
     * A file loaded with "beta1\r\n" (a CRLF line in an LF file): Neovim has "beta1\r", Eclipse one
     * line ending in "\r\n". No split, and a key after it keeps Neovim's text.
     */
    @Test
    void aLoadedCarriageReturnBeforeTheNewlineIsOneLine() {
        IDocument doc = new Document("alpha\nbeta1\r\ngamma\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.pushLocalChanges(() -> false, null);
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 2, List.of("Beta1\r")));
            assertEquals("alpha\nBeta1\r\ngamma\n", doc.get());
            neovim.neovimChanged(new BufferChange(2, 3, List.of("GAMMA")));
            assertEquals("alpha\nBeta1\r\nGAMMA\n", doc.get());
            assertEquals(List.of(), neovim.queued, "no split: one line on both sides");
        }
    }

    /** The push at Esc of a long document writes only a region: it holds the split line. */
    @Test
    void theRegionPushedAtEscHoldsTheSplitLine() {
        IDocument doc = new Document("a\nb\nc\nd\n");
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, UiExecutor.IMMEDIATE)) {
            s.setCompareWholeUpToLines(0);
            s.pushLocalChanges(() -> false, null);
            s.pushDocumentToNeovim(); // the attach: from here on only the changed lines are known
            neovim.pushed.clear();
            s.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 2, List.of("\rb")));
            s.pushChangedLinesToNeovim();
            assertEquals(List.of("1|2|[, b]"), neovim.regions, "Neovim's line 1 becomes two; c and d stay");
            neovim.neovimChanged(new BufferChange(3, 4, List.of("C"))); // Eclipse's numbers again
            assertEquals("a\n\rb\nC\nd\n", doc.get());
        }
    }

    /** A NUL byte arrives as "\0" (Neovim's API turns its internal "\n" back): no line break, no push. */
    @Test
    void aNulInsideANeovimLineIsAnOrdinaryCharacter() {
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        neovim.neovimChanged(new BufferChange(1, 2, List.of("be\0ta")));
        assertEquals("alpha\nbe\0ta\n", document.get());
        assertEquals(List.of(), neovim.queued);
    }

    @Test
    void thePushesOwnEchoIsNotApplied() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        neovim.duringPush = () -> neovim.neovimChanged(new BufferChange(0, -1, List.of("stale")));
        document.replace(0, 5, "gamma");
        neovim.runQueued();
        assertEquals("gamma\nbeta\n", document.get());
        assertEquals(1, neovim.listeners.size(), "listening resumes after the push");
    }

    // ---- Neovim's changes around a push (the class comment, "A push and Neovim's changes around it") ----

    /** A plug-in answers Eclipse's change: its edit is of the pushed lines, and comes before the push returns. */
    @Test
    void aChangeNeovimMakesRightAfterAPushWasWrittenIsApplied() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        neovim.afterWrite = () -> neovim.neovimChanged(new BufferChange(2, 3, List.of("BETA")));
        document.replace(0, 0, "zeta\n");
        neovim.runQueued();
        assertEquals("zeta\nalpha\nBETA\n", document.get());
        assertEquals(List.of(), neovim.queued, "applied, not pushed back");
    }

    /**
     * One from before the write has line numbers from before Eclipse's change (its line 1 is "beta",
     * the document's is "alpha" by now), and the write puts the document's lines in its place. The
     * difference the push finds is that change, no drift.
     */
    @Test
    void aChangeNeovimMadeBeforeAPushWasWrittenIsDroppedAndNoDrift() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> true, null);
        sync.startRemoteListening();
        neovim.neovimLines = List.of("alpha", "BETA");
        neovim.duringPush = () -> neovim.neovimChanged(new BufferChange(1, 2, List.of("BETA")));
        document.replace(0, 0, "zeta\n");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            neovim.runQueued();
            log.assertNothingAtOrAbove(Level.FINE);
        }
        assertEquals("zeta\nalpha\nbeta\n", document.get());
        assertEquals(List.of("zeta", "alpha", "beta"), neovim.neovimLines, "both have Eclipse's text");

        neovim.duringPush = () -> { };
        neovim.neovimLines = List.of("ZETA", "alpha", "beta"); // a real drift, at the next push
        document.replace(document.getLineOffset(2), 4, "gamma");
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            neovim.runQueued();
            log.assertLogged(Level.WARNING, "Neovim's line 1 (of 3) differed");
        }
    }

    /**
     * Eclipse changes the document again while its last change is pushed (two undos in a row), before
     * or after Neovim's answer to the write: a plug-in's answer to that push has line numbers from
     * before the second change. Applied by them, its line 2 would replace "beta".
     */
    @Test
    void anAnswerToAPushIsMovedPastEclipsesNextChange() throws Exception {
        for (boolean beforeTheWrite : new boolean[] { true, false }) {
            startComparedWhole("alpha\nbeta\ngamma\n");
            sync.pushLocalChanges(() -> true, null);
            Runnable secondChange = () -> replace(0, 0, "x\n");
            neovim.duringPush = beforeTheWrite ? secondChange : () -> { };
            neovim.afterWrite = () -> {
                if (!beforeTheWrite) {
                    secondChange.run();
                }
                neovim.neovimChanged(new BufferChange(2, 3, List.of("GAMMA")));
                neovim.neovimLines = List.of("alpha", "beta", "GAMMA");
            };
            document.replace(0, 0, "");
            neovim.runQueued();
            assertEquals("x\nalpha\nbeta\nGAMMA\n", document.get());

            neovim.duringPush = () -> { };
            neovim.afterWrite = () -> { };
            assertNoRepairInQueuedPush();
            assertEquals(List.of("x", "alpha", "beta", "GAMMA"), neovim.neovimLines);
        }
    }

    /**
     * The same with no push running: a key typed just before Eclipse's change, or a plug-in's timer.
     * Each of Neovim's changes moves the lines of the next.
     */
    @Test
    void neovimsChangesOnTheirWayAreMovedPastEclipsesChange() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(6, 0, "x\ny\n"); // two lines above "beta"
        assertEquals(OptionalInt.of(0), sync.documentLineOf(0));
        assertEquals(OptionalInt.of(3), sync.documentLineOf(1), "Neovim's cursor on beta");
        neovim.neovimChanged(new BufferChange(0, 0, List.of("header")));      // above it
        neovim.neovimChanged(new BufferChange(3, 4, List.of("G1", "G2")));    // "gamma", below it
        neovim.neovimChanged(new BufferChange(5, 6, List.of("DELTA")));
        neovim.neovimChanged(new BufferChange(1, 2, List.of("ALPHA")));
        assertEquals("header\nALPHA\nx\ny\nbeta\nG1\nG2\nDELTA\n", document.get());
        neovim.neovimLines = List.of("header", "ALPHA", "beta", "G1", "G2", "DELTA");
        assertNoRepairInQueuedPush();
        assertEquals(List.of("header", "ALPHA", "x", "y", "beta", "G1", "G2", "DELTA"), neovim.neovimLines);
    }

    /**
     * A linked rename copies Neovim's change to the occurrences above and below. The keys typed ahead
     * change the name again before the copies are pushed: they are applied, and the caret follows.
     */
    @Test
    void theNextKeysInALinkedRenameAreAppliedBeforeTheCopiesArePushed() throws Exception {
        startComparedWhole("foo\nfoo\nfoo\n");
        sync.pushLocalChanges(() -> true, null);
        int[] occurrences = { 8, 0 };
        document.addDocumentListener(new IDocumentListener() {
            private boolean done;

            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                if (!done) {
                    done = true;
                    for (int at : occurrences) {
                        ((IDocumentExtension) document).registerPostNotificationReplace(this,
                                (doc, owner) -> replace(doc, at, 1, "F"));
                    }
                }
            }
        });
        neovim.neovimChanged(new BufferChange(1, 2, List.of("Foo")));
        assertEquals("Foo\nFoo\nFoo\n", document.get());
        assertEquals(OptionalInt.of(1), sync.documentLineOf(1));
        neovim.neovimChanged(new BufferChange(1, 2, List.of("FOo")));
        assertEquals("Foo\nFOo\nFoo\n", document.get());
    }

    /** On "foo = foo;", as the second name is deleted: a linked rename deletes the first one too. */
    private void deleteTheFirstNameWithTheSecond() {
        document.addDocumentListener(new IDocumentListener() {
            private boolean done;

            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                if (!done) {
                    done = true;
                    ((IDocumentExtension) document).registerPostNotificationReplace(this,
                            (doc, owner) -> replace(doc, 0, 3, ""));
                }
            }
        });
        neovim.neovimChanged(new BufferChange(0, 1, List.of("foo = ;")));
        assertEquals(" = ;\n", document.get());
    }

    /** {@code Ctrl-W} in the middle of an insert: no push of Eclipse's edits is queued there. */
    @Test
    void aLinkedRenamesCopiesArePushedBeforeTheNextKeyInAnInsertToo() throws Exception {
        startComparedWhole("foo = foo;\n");
        sync.pushLocalChanges(() -> false, null);
        neovim.pushed.clear();
        deleteTheFirstNameWithTheSecond();
        assertEquals(List.of(), neovim.queued);

        neovim.beforeNextKey.run();
        assertEquals(List.of(List.of(" = ;")), neovim.pushed);
        neovim.beforeNextKey.run();
        assertEquals(1, neovim.pushed.size(), "Neovim has them");
    }

    /**
     * One key that changes the name again before any push (a mapping to {@code ciwb<Esc>}): Neovim's line
     * has the first name still, and only what changed in it goes into the document. A change inside that
     * first name has no place, and Neovim's line is taken as it is.
     */
    @Test
    void neovimsNextChangeOfALineWithCopiesLeavesTheCopies() throws Exception {
        startComparedWhole("foo = foo;\n");
        sync.pushLocalChanges(() -> true, null);
        deleteTheFirstNameWithTheSecond();
        neovim.neovimChanged(new BufferChange(0, 1, List.of("foo = ;"))); // the same line again
        assertEquals(" = ;\n", document.get());
        neovim.neovimChanged(new BufferChange(0, 1, List.of("foo = b;")));
        assertEquals(" = b;\n", document.get());
        assertEquals(OptionalInt.of(4), sync.documentColumnOf(0, 7), "Neovim's cursor, behind the b");

        neovim.neovimChanged(new BufferChange(0, 1, List.of("fo = b;")));
        assertEquals("fo = b;\n", document.get());
        assertEquals(OptionalInt.empty(), sync.documentColumnOf(0, 6), "both sides read the same");
    }

    /** The copies' push failed: the next key's line lacks them, or has them, and is dropped. */
    @Test
    void afterAFailedPushALinkedRenamesCopiesAreNotTakenBack() throws Exception {
        startComparedWhole("foo = foo;\n");
        sync.pushLocalChanges(() -> true, null);
        deleteTheFirstNameWithTheSecond();
        failPush("whole");
        neovim.neovimChanged(new BufferChange(0, 1, List.of("foo = b;")));
        assertEquals(" = ;\n", document.get());
        neovim.runQueued();
        assertEquals(List.of(" = ;"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * The comparison after a save failed: nothing of Eclipse's was unsent, yet Neovim's whole text is
     * skipped from then on, and asks for a push. (Here one that does not say which lines it changed.)
     */
    @Test
    void aTextSkippedAfterAFailedPushAsksForAnother() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        sync.checkAfterSaveAsync(() -> true);
        failPush("whole");
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "gamma", "delta"))); // @q: dd on "beta"
        assertEquals(1, neovim.queued.size(), "the skipped text asks for a push");
        neovim.neovimChanged(new BufferChange(1, 2, List.of())); // dd on "gamma"
        assertEquals("alpha\nbeta\ngamma\ndelta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("alpha", "beta", "gamma", "delta"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /** An edit typed while the whole document is on its way is not in it: Neovim lacks it once that arrived. */
    @Test
    void neovimHasEclipsesEditsOnlyOnceTheirPushIsAnswered() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null); // as in an insert: typing is recorded, and sent at Esc
        assertTrue(sync.neovimHasEclipsesEdits());
        document.replace(0, 0, "x");
        assertFalse(sync.neovimHasEclipsesEdits(), "typed, not pushed");
        neovim.duringPush = () -> {
            assertFalse(sync.neovimHasEclipsesEdits(), "on its way");
            neovim.duringPush = () -> { };
            try {
                document.replace(1, 0, "\n");
            } catch (BadLocationException e) {
                throw new AssertionError(e);
            }
        };
        sync.pushDocumentToNeovim();
        assertFalse(sync.neovimHasEclipsesEdits(), "the Enter came after the push had read the text");
        sync.pushDocumentToNeovim();
        assertTrue(sync.neovimHasEclipsesEdits());
    }

    /**
     * Eclipse edited the document while a macro played, whose changes come with Neovim's whole text at
     * its end. That text lacks Eclipse's edit; the lines the macro changed go in beside it. Changes on
     * lines Eclipse edited too are lost, as a key's are: the push writes Eclipse's.
     */
    @Test
    void aMacroPlayedWhileEclipseEditsIsKept() throws Exception {
        assertEquals(NeovimText.NOT_FOLLOWED, sync.neovimText());
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        assertEquals(NeovimText.CURRENT, sync.neovimText());
        document.replace(0, 0, "top\n");
        assertEquals(NeovimText.BEHIND, sync.neovimText());
        BufferChange macro = new BufferChange(1, 3, List.of("beta!")); // on "beta" and "gamma"
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "beta!", "delta"), null, macro));
        assertEquals("top\nalpha\nbeta!\ndelta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("top", "alpha", "beta!", "delta"), neovim.pushed.get(neovim.pushed.size() - 1));
        assertEquals(NeovimText.CURRENT, sync.neovimText());

        document.replace(4, 5, "ALPHA");
        neovim.neovimChanged(new BufferChange(0, -1, List.of("top!", "alpha!", "beta!", "delta"), null,
                new BufferChange(0, 2, List.of("top!", "alpha!"))));
        assertEquals("top\nALPHA\nbeta!\ndelta\n", document.get());
        assertEquals(1, neovim.queued.size());
    }

    /**
     * Eclipse edited between "@" and "q": its push is held while Neovim waits for the register, and
     * still is as the macro's changes arrive. One whose lines are not known is lost, and then no line of
     * Neovim's has a place, though its text has as many lines as before.
     */
    @Test
    void aMacroThatEndsAWaitWithAnEclipseEditFindsItsLines() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(17, 5, "DELTA");
        neovim.holding = true;
        neovim.neovimChanged(new BufferChange(0, -1, List.of("beta", "gamma", "delta"), null,
                new BufferChange(0, 1, List.of()))); // dd on "alpha"
        assertEquals("beta\ngamma\nDELTA\n", document.get());

        neovim.neovimChanged(new BufferChange(0, -1, List.of("gamma", "delta", "new"), null, BufferChange.ANYWHERE));
        assertEquals("beta\ngamma\nDELTA\n", document.get(), "ddGo, and it is not known where: lost");
        neovim.holding = false;
        neovim.neovimChanged(new BufferChange(0, 1, List.of())); // dd on "gamma"
        assertEquals("beta\ngamma\nDELTA\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("beta", "gamma", "DELTA"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /** The same after a push that failed with nothing of Eclipse's unsent: every line has its place. */
    @Test
    void aMacroPlayedAfterAFailedPushIsKept() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.pushLocalChanges(() -> true, null);
        sync.checkAfterSaveAsync(() -> true);
        failPush("whole");
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "gamma"), null, new BufferChange(1, 2, List.of())));
        assertEquals("alpha\ngamma\n", document.get());
    }

    /** A push that fails again and again is one error in the log, until one succeeds. */
    @Test
    void onlyTheFirstFailedPushInARowIsAnError() throws Exception {
        startComparedWhole("alpha\n");
        neovim.duringPush = () -> {
            throw new IllegalStateException("Buffer is not modifiable (expected by the test)");
        };
        for (int round = 0; round < 2; round++) {
            try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
                sync.pushDocumentToNeovim();
                log.assertLogged(Level.SEVERE, "Failed to push document");
            }
            try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class, Level.FINE)) {
                sync.pushDocumentToNeovim();
                log.assertNothingAtOrAbove(Level.INFO);
            }
            Runnable fail = neovim.duringPush;
            neovim.duringPush = () -> { };
            sync.pushDocumentToNeovim();
            neovim.duringPush = fail;
        }
    }

    /**
     * Two names on one line: the copy is pushed before Neovim's next key, whose whole line would take
     * it back, and the queued push then has nothing left to do. Until then Neovim's column is the one
     * behind the copy ("\u00e9t\u00e9" is three characters and five bytes).
     */
    @Test
    void aLinkedRenamesCopiesArePushedBeforeTheNextKey() throws Exception {
        startComparedWhole("one\n\u00e9t\u00e9 = \u00e9t\u00e9;\n");
        sync.pushLocalChanges(() -> true, null);
        document.addDocumentListener(new IDocumentListener() {
            private boolean done;

            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                if (!done) {
                    done = true;
                    ((IDocumentExtension) document).registerPostNotificationReplace(this,
                            (doc, owner) -> replace(doc, 4, 3, "")); // the first name
                }
            }
        });
        neovim.pushed.clear();
        neovim.neovimChanged(new BufferChange(1, 2, List.of("\u00e9t\u00e9 = ;"))); // diw on the second
        assertEquals("one\n = ;\n", document.get());
        assertEquals(OptionalInt.of(3), sync.documentColumnOf(1, 8), "Neovim's cursor, where the name was");
        assertEquals(OptionalInt.empty(), sync.documentColumnOf(0, 1), "a line without a copy");

        neovim.beforeNextKey.run();
        assertEquals(List.of(List.of("one", " = ;")), neovim.pushed);
        assertEquals(OptionalInt.empty(), sync.documentColumnOf(1, 3), "both sides read the same");
        neovim.runQueued();
        assertEquals(1, neovim.pushed.size(), "pushed once");
        neovim.neovimChanged(new BufferChange(1, 2, List.of(" = x;")));
        assertEquals("one\n = x;\n", document.get());
    }

    /** Both changed one line: Eclipse's stays, and what Neovim changes below it still fits. */
    @Test
    void aChangeOfLinesEclipseEditedTooIsDropped() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(6, 4, "BETA");
        neovim.neovimChanged(new BufferChange(1, 3, List.of("b1", "b2", "b3"))); // "beta" and "gamma"
        assertEquals("alpha\nBETA\ngamma\ndelta\n", document.get());
        neovim.neovimChanged(new BufferChange(4, 5, List.of("DELTA")));
        assertEquals("alpha\nBETA\ngamma\nDELTA\n", document.get());
        neovim.neovimLines = List.of("alpha", "b1", "b2", "b3", "DELTA");
        assertNoRepairInQueuedPush(); // "gamma" differs, and that is no drift
        assertEquals(List.of("alpha", "BETA", "gamma", "DELTA"), neovim.neovimLines);
        neovim.neovimChanged(new BufferChange(1, 2, List.of("b")));
        assertEquals("alpha\nb\ngamma\nDELTA\n", document.get(), "after the push the numbers are the document's");
    }

    /**
     * {@code x}, and an Eclipse edit before the whole text that follows the key: that text lacks the
     * edit. It used to replace the document's, and the push then had nothing left to send.
     */
    @Test
    void neovimsWholeTextDoesNotTakeOutAnEclipseEditItLacks() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> true, null);
        neovim.neovimChanged(new BufferChange(0, 1, List.of("lpha")));
        document.replace(document.getLength(), 0, "delta\n");
        List<String> order = new ArrayList<>();
        neovim.neovimChanged(new BufferChange(0, -1, List.of("lpha", "beta"), () -> order.add("Eclipse types")));
        assertEquals("lpha\nbeta\ndelta\n", document.get());
        assertEquals(List.of("Eclipse types"), order, "an insert's start still goes on");

        neovim.neovimLines = List.of("lpha", "beta");
        assertNoRepairInQueuedPush();
        assertEquals(List.of("lpha", "beta", "delta"), neovim.neovimLines);
        neovim.neovimChanged(new BufferChange(0, -1, List.of("a", "b")));
        assertEquals("a\nb\n", document.get(), "after the push it is applied again");
    }

    /**
     * A macro's line events are held back: only the whole text tells of the line it deleted. That text
     * is not applied, so where the next key's change belongs is not known. Applied by its number, dd on
     * "delta" deleted "gamma".
     */
    @Test
    void aKeyAfterAMacroThatLostToAnEclipseEditDeletesNoOtherLine() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(0, 5, "ALPHA");
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "gamma", "delta"))); // @q: dd on "beta"
        neovim.neovimChanged(new BufferChange(2, 3, List.of())); // dd on "delta"
        assertEquals("ALPHA\nbeta\ngamma\ndelta\n", document.get());
        neovim.neovimLines = List.of("alpha", "gamma");
        assertNoRepairInQueuedPush();
        assertEquals(List.of("ALPHA", "beta", "gamma", "delta"), neovim.neovimLines);
    }

    /** The same as insert mode begins: the edit is pushed only when the insert ends. */
    @Test
    void anEclipseEditAsAnInsertBeginsSurvivesTheInsertsWholeText() throws Exception {
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> false, null);
        document.replace(0, 0, "x\n");
        neovim.neovimChanged(new BufferChange(0, -1, List.of("alpha", "beta")));
        assertEquals("x\nalpha\nbeta\n", document.get());
        neovim.neovimChanged(new BufferChange(1, 2, List.of("BETA"))); // a plug-in's timer
        assertEquals("x\nalpha\nBETA\n", document.get());
        assertEquals(List.of(), neovim.queued);
    }

    /** Typed and undone with Neovim mode off, in a document too long to compare: both texts are the same. */
    @Test
    void editsUndoneWithNeovimModeOffMoveNoNumbers() throws Exception {
        startComparedWhole("x\n".repeat(ChangedLines.CHECK_WHOLE_UP_TO_LINES + 1));
        sync.pushLocalChanges(() -> false, null);
        document.replace(0, 1, "typed");
        document.replace(0, 5, "x");
        sync.checkDocumentAgainstNeovim();
        neovim.neovimChanged(new BufferChange(0, 1, List.of("X")));
        assertEquals("X\nx\n", document.get(0, 4));
    }

    /**
     * Eclipse put a line on top and its push fails, whole, in part, or whole after a refused part. A push
     * that timed out may reach Neovim after all, so "gamma" is its line 2 or 3: {@code dd} there used to
     * delete "beta" in the one case, and would delete "delta" in the other if the number were moved.
     * It deletes nothing, and the next push makes the texts equal.
     */
    @Test
    void afterAFailedPushNoOtherLineIsDeleted() throws Exception {
        for (String kind : List.of("whole", "part", "refused part")) {
            for (int gamma : new int[] { 2, 3 }) {
                startComparedWhole("alpha\nbeta\ngamma\ndelta\n");
                sync.pushLocalChanges(() -> true, null);
                document.replace(0, 0, "x\n");
                failPush(kind);
                neovim.neovimChanged(new BufferChange(gamma, gamma + 1, List.of()));
                neovim.neovimChanged(new BufferChange(0, -1, List.of("Neovim's", "own")));
                assertEquals("x\nalpha\nbeta\ngamma\ndelta\n", document.get(), kind);
                assertEquals(OptionalInt.empty(), sync.documentLineOf(gamma), "the caret stays");

                assertEquals(1, neovim.queued.size(), "the dropped change asks for a push");
                neovim.runQueued();
                assertEquals(List.of("x", "alpha", "beta", "gamma", "delta"), neovim.pushed.get(neovim.pushed.size() - 1), kind);
                neovim.neovimChanged(new BufferChange(3, 4, List.of()));
                assertEquals("x\nalpha\nbeta\ndelta\n", document.get(), kind);
            }
        }
    }

    /** The file never reached Neovim, whose buffer is empty: {@code o} there is no line of the document's. */
    @Test
    void afterAFailedFirstPushNeovimsLinesHaveNoPlace() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        neovim.queued.add(sync::pushDocumentToNeovim);
        failPush("whole");
        neovim.neovimChanged(new BufferChange(1, 1, List.of("")));
        assertEquals("alpha\nbeta\n", document.get());
        neovim.runQueued();
        assertEquals(List.of("alpha", "beta"), neovim.pushed.get(neovim.pushed.size() - 1));
    }

    /**
     * A motion after a failed push, and after an insert Neovim ended by itself (a plug-in's
     * {@code stopinsert}): the caret cannot follow, and the push that lets it is asked for.
     */
    @Test
    void aCursorLineWithoutAPlaceAsksForAPush() throws Exception {
        boolean[] gate = { false };
        startComparedWhole("alpha\nbeta\n");
        sync.pushLocalChanges(() -> gate[0], null);
        document.replace(0, 0, "typed "); // in an insert
        assertEquals(OptionalInt.empty(), sync.documentLineOf(0));
        assertEquals(List.of(), neovim.queued, "Eclipse still types");
        gate[0] = true;
        assertEquals(OptionalInt.empty(), sync.documentLineOf(0));
        neovim.runQueued();
        assertEquals(OptionalInt.of(0), sync.documentLineOf(0));

        document.replace(0, 0, "x\n");
        failPush("whole");
        assertEquals(OptionalInt.empty(), sync.documentLineOf(1));
        neovim.runQueued();
        assertEquals(OptionalInt.of(1), sync.documentLineOf(1));
    }

    /** The failed push was of an edit inside a line: the numbers are the same with it and without it. */
    @Test
    void afterAFailedPushOfAnEditedLineTheOthersAreStillFound() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(0, 5, "ALPHA");
        failPush("whole");
        neovim.neovimChanged(new BufferChange(2, 3, List.of())); // dd on "gamma"
        assertEquals("ALPHA\nbeta\n", document.get());
        neovim.neovimChanged(new BufferChange(0, 1, List.of("lpha"))); // x on the line Neovim may not have
        assertEquals("ALPHA\nbeta\n", document.get());
    }

    /** A plug-in put a line on top before the push that then failed: the document never had it. */
    @Test
    void aChangeDroppedForAPushThatFailedLeavesNoLineAPlace() throws Exception {
        startComparedWhole("alpha\nbeta\ngamma\n");
        sync.pushLocalChanges(() -> true, null);
        document.replace(0, 5, "ALPHA");
        neovim.beforeFailure = () -> neovim.neovimChanged(new BufferChange(0, 0, List.of("header")));
        failPush("whole");
        neovim.neovimChanged(new BufferChange(2, 3, List.of())); // dd on "beta", Neovim's line 2
        assertEquals("ALPHA\nbeta\ngamma\n", document.get());
    }

    /**
     * A plug-in's change reaches the UI thread right behind the step that records the failed push, while
     * the input thread has more to do. It is above Eclipse's edit, so it has a place and is applied.
     */
    @Test
    void aChangeRightAfterAPushFailedIsApplied() throws Exception {
        IDocument doc = new Document("alpha\nbeta\n");
        List<Runnable> afterFailure = new ArrayList<>();
        FakeBufferPort port = new FakeBufferPort();
        UiExecutor ui = new UiExecutor() {
            private boolean inStep;

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean isUiThread() {
                return inStep;
            }

            @Override
            public void asyncExec(Runnable work) {
                syncExec(work);
            }

            @Override
            public void syncExec(Runnable work) {
                inStep = true;
                work.run();
                inStep = false;
                List<Runnable> next = List.copyOf(afterFailure);
                afterFailure.clear();
                next.forEach(Runnable::run);
            }
        };
        try (BufferSynchronizer sync = new BufferSynchronizer(doc, port, ui);
                ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            sync.pushDocumentToNeovim();
            sync.pushLocalChanges(() -> true, null);
            doc.replace(doc.getLength(), 0, "gamma\n");
            port.duringPush = () -> {
                afterFailure.add(() -> port.neovimChanged(new BufferChange(0, 1, List.of("ALPHA"))));
                throw new IllegalStateException("Neovim did not answer in time (expected by the test)");
            };
            port.runQueued();
            log.assertLogged(Level.SEVERE, "Failed to push");
            assertEquals("ALPHA\nbeta\ngamma\n", doc.get());
        }
    }

    /**
     * A document too long to compare: coming back to it pushes nothing, so what a push failed to send is
     * still unsent, and {@code dd} on "beta" (Neovim's line 1 or 2) must not delete another line.
     */
    @Test
    void comingBackToAVeryLongDocumentKeepsWhatAFailedPushLeft() throws Exception {
        startComparedWhole("alpha\nbeta\n" + "x\n".repeat(ChangedLines.CHECK_WHOLE_UP_TO_LINES));
        sync.pushLocalChanges(() -> true, null);
        document.replace(0, 0, "top\n");
        failPush("whole");
        sync.checkDocumentAgainstNeovim();
        neovim.neovimChanged(new BufferChange(1, 2, List.of()));
        assertEquals("top\nalpha\nbeta\nx\n", document.get(0, 17));
    }

    /** Runs the queued push, or one of the changed lines ({@code "part"}, {@code "refused part"}), which fails. */
    private void failPush(String kind) {
        neovim.duringPush = () -> {
            neovim.beforeFailure.run();
            throw new IllegalStateException("Neovim did not answer in time (expected by the test)");
        };
        try (ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            if (kind.equals("whole")) {
                neovim.runQueued();
            } else {
                sync.setCompareWholeUpToLines(0);
                neovim.regionsFail = kind.equals("part");
                neovim.regionsAccepted = false;
                sync.pushChangedLinesToNeovim();
            }
            log.assertLogged(Level.SEVERE, "Failed to push");
        }
        neovim.duringPush = () -> { };
        neovim.regionsFail = false;
        neovim.regionsAccepted = true;
    }

    private void assertNoRepairInQueuedPush() {
        try (ExpectedLog log = ExpectedLog.of(TextRepairs.class, Level.FINE)) {
            neovim.runQueued();
            log.assertNothingAtOrAbove(Level.FINE);
        }
    }

    /** Neovim sent the change before the push read the document, but the UI thread gets to it after. */
    @Test
    void aChangeStillWaitingForTheUiThreadWhenAPushReadsTheDocumentIsDropped() {
        List<Runnable> waiting = new ArrayList<>();
        boolean[] hold = { true };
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
                if (hold[0]) {
                    waiting.add(work);
                } else {
                    work.run();
                }
            }
        };
        IDocument doc = new Document("alpha\nbeta\n");
        try (BufferSynchronizer held = new BufferSynchronizer(doc, neovim, ui)) {
            held.startRemoteListening();
            neovim.neovimChanged(new BufferChange(1, 2, List.of("BETA")));
            hold[0] = false;
            neovim.duringPush = () -> waiting.forEach(Runnable::run);
            held.pushDocumentToNeovim();
        }
        assertEquals(1, waiting.size());
        assertEquals("alpha\nbeta\n", doc.get());
    }

    @Test
    void aChangeNeovimMakesRightAfterTheComparisonAfterASaveIsApplied() {
        sync.startRemoteListening();
        neovim.afterWrite = () -> neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
        sync.checkAfterSaveAsync(() -> true);
        neovim.runQueued();
        assertEquals("ALPHA\nbeta\n", document.get());
    }

    /** An attach listens to nothing until its push has read the document, and to everything after the write. */
    @Test
    void aPushAtAttachAppliesNeovimsChangesFromItsWriteOn() {
        neovim.neovimChanged(new BufferChange(0, 1, List.of("too early")));
        neovim.duringPush = () -> neovim.neovimChanged(new BufferChange(0, -1, List.of("the load's own event")));
        neovim.afterWrite = () -> neovim.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
        sync.pushDocumentToNeovim();
        assertEquals("ALPHA\nbeta\n", document.get());
    }

    /**
     * A push Neovim did not answer in time ends the wait too, or no change of Neovim's would reach
     * the document again. Its answer, should it still come, does not end a later push's wait.
     */
    @Test
    void aPushThatFailedEndsItsOwnWaitAndNoOther() throws Exception {
        Runnable[] lateAnswer = new Runnable[1];
        FakeBufferPort slow = new FakeBufferPort() {
            @Override
            public List<String> setBufferLines(List<String> lines, Runnable written) {
                if (pushed.size() == 1 && lateAnswer[0] == null) { // the second push
                    lateAnswer[0] = written;
                    throw new IllegalStateException("Neovim did not answer in time (expected by the test)");
                }
                return super.setBufferLines(lines, written);
            }
        };
        IDocument doc = new Document("alpha\nbeta\n");
        try (BufferSynchronizer sync = new BufferSynchronizer(doc, slow, UiExecutor.IMMEDIATE);
                ExpectedLog log = ExpectedLog.of(BufferSynchronizer.class)) {
            sync.pushDocumentToNeovim();
            sync.pushDocumentToNeovim();
            log.assertLogged(Level.SEVERE, "Failed to push document to Neovim");
            slow.neovimChanged(new BufferChange(0, 1, List.of("ALPHA")));
            assertEquals("ALPHA\nbeta\n", doc.get(), "applied again");

            slow.duringPush = () -> {
                lateAnswer[0].run();
                slow.neovimChanged(new BufferChange(0, 1, List.of("from before the write")));
            };
            sync.pushDocumentToNeovim();
            assertEquals("ALPHA\nbeta\n", doc.get());
        }
    }

    @Test
    void closingInsideADocumentEventDropsTheQueuedPushWithoutErrors() throws Exception {
        sync.pushLocalChanges(() -> true, null);
        document.addDocumentListener(new IDocumentListener() {
            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                sync.close(); // the editor closes while listeners are being notified
            }
        });
        document.replace(0, 5, "gamma");
        document.replace(0, 5, "delta"); // after close: nothing queued
        assertEquals(1, neovim.queued.size());
        neovim.runQueued();
        assertEquals(List.of(), neovim.pushed);
    }

    // ---- threads: the push reads the document on the UI thread ----

    /** A UI thread elsewhere that runs {@code syncExec} work at once, and tells when it does. */
    static final class OtherThreadUi implements UiExecutor {
        boolean available = true;
        boolean running;

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public boolean isUiThread() {
            return running;
        }

        @Override
        public void asyncExec(Runnable work) {
            syncExec(work);
        }

        @Override
        public void syncExec(Runnable work) {
            running = true;
            try {
                work.run();
            } finally {
                running = false;
            }
        }
    }

    /** A document that records, for each read of its text, whether the UI thread was reading. */
    private static IDocument documentRecordingReads(String text, OtherThreadUi ui, List<Boolean> readsOnUi) {
        return new Document(text) {
            @Override
            public String get() {
                readsOnUi.add(ui.isUiThread());
                return super.get();
            }
        };
    }

    @Test
    void aPushFromTheInputThreadReadsTheDocumentOnTheUiThread() {
        OtherThreadUi ui = new OtherThreadUi();
        List<Boolean> readsOnUi = new ArrayList<>();
        IDocument doc = documentRecordingReads("alpha\nbeta\n", ui, readsOnUi);
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, ui)) {
            s.pushDocumentToNeovim(); // the test thread plays the session's input thread
            assertEquals(List.of(List.of("alpha", "beta")), neovim.pushed);
            assertEquals(List.of(true), readsOnUi);
        }
    }

    @Test
    void aQueuedPushAfterAnEclipseChangeAlsoReadsOnTheUiThread() throws Exception {
        OtherThreadUi ui = new OtherThreadUi();
        List<Boolean> readsOnUi = new ArrayList<>();
        IDocument doc = documentRecordingReads("alpha\n", ui, readsOnUi);
        try (BufferSynchronizer s = new BufferSynchronizer(doc, neovim, ui)) {
            s.pushLocalChanges(() -> true, null);
            ui.syncExec(() -> replace(doc, 0, 5, "gamma")); // Eclipse's edit, on the UI thread
            readsOnUi.clear();
            neovim.runQueued(); // on the input thread
            assertEquals(List.of(List.of("gamma")), neovim.pushed);
            assertEquals(List.of(true), readsOnUi);
        }
    }

    @Test
    void withoutAUiThereIsNoPush() {
        OtherThreadUi ui = new OtherThreadUi();
        ui.available = false;
        try (BufferSynchronizer s = new BufferSynchronizer(document, neovim, ui)) {
            s.pushDocumentToNeovim();
            assertEquals(List.of(), neovim.pushed);
        }
    }

    /** Once: when the first word changes, copies it to {@code mirrorAt}, as linked mode would. */
    private static void mirrorFirstWordInto(IDocument doc, int mirrorAt) {
        doc.addDocumentListener(new IDocumentListener() {
            private boolean done;

            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                if (done || event.getOffset() >= mirrorAt) {
                    return;
                }
                done = true;
                String word = event.getText();
                ((IDocumentExtension) doc).registerPostNotificationReplace(this,
                        (document, owner) -> replace(document, mirrorAt, word.length(), word));
            }
        });
    }

    private void replace(int offset, int length, String text) {
        replace(document, offset, length, text);
    }

    private static void replace(IDocument doc, int offset, int length, String text) {
        try {
            doc.replace(offset, length, text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
