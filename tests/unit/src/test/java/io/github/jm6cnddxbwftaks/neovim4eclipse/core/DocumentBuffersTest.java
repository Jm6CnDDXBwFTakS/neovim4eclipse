// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Handle;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.MsgpackNeovimApi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;

/**
 * {@link DocumentBuffers} when a step in Neovim fails: what it takes back and what it still tries.
 * Without Neovim: a scripted {@link MsgpackNeovimApi} records each call by name (an
 * {@code nvim_exec_lua} by the {@link LuaScripts} constant it runs) and answers from a table the
 * test fills; a call whose answer is an {@link Exception} fails with it. (The scripts themselves
 * are tested against a real Neovim: {@code NeovimBufferIntegrationTest}, the Lua specs.)
 */
class DocumentBuffersTest {

    private static final Map<String, String> SCRIPT_NAMES = Map.of(
            LuaScripts.CREATE_DOCUMENT_BUFFER, "CREATE_DOCUMENT_BUFFER",
            LuaScripts.DOCUMENT_BUFFER, "DOCUMENT_BUFFER",
            LuaScripts.SHOW_WINDOW, "SHOW_WINDOW",
            LuaScripts.OPEN_WINDOW, "OPEN_WINDOW",
            LuaScripts.HOME_BUFFER, "HOME_BUFFER",
            LuaScripts.RELEASE_BUFFER, "RELEASE_BUFFER",
            LuaScripts.CLOSE_WINDOW, "CLOSE_WINDOW",
            LuaScripts.CLOSE_DOCUMENT_BUFFER, "CLOSE_DOCUMENT_BUFFER",
            LuaScripts.RENAME_DOCUMENT_BUFFER, "RENAME_DOCUMENT_BUFFER");

    /** The calls made, in order: {@code "DOCUMENT_BUFFER [5]"}, {@code "nvim_buf_delete ..."}. */
    private final List<String> calls = new CopyOnWriteArrayList<>();
    /**
     * The answer to each call, by its name; an Exception fails it, a {@link Function} gets the call's
     * arguments and gives the answer. Unlisted calls answer null.
     */
    private final Map<String, Object> answers = new HashMap<>();
    /** The arguments of each first step of a route out of a float (END_FLOAT_INSERT), in order. */
    private final List<String> firstSteps = new CopyOnWriteArrayList<>();
    /** The first step's answer: false (nothing ended), true (it ran :stopinsert), or an Exception that fails it. */
    private Object firstStepAnswer = false;

    @SuppressWarnings("unchecked") // the Function answers take the call's argument list
    private final MsgpackNeovimApi api = new MsgpackNeovimApi((method, params) -> {
        String name = method;
        List<Object> args = new ArrayList<>(List.of(params));
        if (method.equals("nvim_exec_lua")) {
            // The first step of every route out of a float, kept apart since no float is open: the
            // lists most tests compare hold the steps that move or close. FloatInsertIntegrationTest
            // and windows_spec.lua test the step itself, in a real Neovim.
            if (LuaScripts.END_FLOAT_INSERT.equals(params[0])) {
                firstSteps.add(String.valueOf(params[1]));
                return firstStepAnswer instanceof Exception e ? CompletableFuture.failedFuture(e)
                        : CompletableFuture.completedFuture(firstStepAnswer);
            }
            name = SCRIPT_NAMES.getOrDefault((String) params[0], "some other script");
            args = new ArrayList<>((List<?>) params[1]);
        }
        calls.add(name + " " + args);
        Object answer = answers.get(name);
        if (answer instanceof Function<?, ?> byArgs) {
            answer = ((Function<List<Object>, ?>) byArgs).apply(args); // an answer that depends on the arguments
        }
        if (answer instanceof CompletableFuture<?> later) {
            return (CompletableFuture<Object>) later; // the test answers when it likes
        }
        return answer instanceof Exception e ? CompletableFuture.failedFuture(e)
                : CompletableFuture.completedFuture(answer);
    });
    private final BusyWait busy = new BusyWait(api);
    private final DocumentBuffers buffers = new DocumentBuffers(api, busy, Handle.buffer(1), 1000);

    DocumentBuffersTest() {
        answers.put("SHOW_WINDOW", 1000L);
        answers.put("nvim_buf_attach", true);
        // The close scripts' answers when nothing was wiped: no window closed with the buffer, and
        // the home window 1000 with the home buffer 1 (the closes throw on any other shape).
        answers.put("RELEASE_BUFFER", List.of(List.of(), 1L));
        answers.put("CLOSE_WINDOW", List.of(1000L, 1L));
    }

    private boolean called(String name) {
        return calls.stream().anyMatch(call -> call.startsWith(name + " "));
    }

    // ---- a buffer whose setup fails ----

    /**
     * A named buffer whose setup fails is closed as a closed editor's, with the file's name kept,
     * so that the next show reuses it rather than making a second, unnamed one.
     */
    @Test
    void aNamedBufferWhoseSetupFailsIsClosedAndReusedByTheNextShow() throws Exception {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        answers.put("DOCUMENT_BUFFER", new IllegalStateException("timed out"));

        assertThrows(Exception.class, () -> buffers.show(doc));

        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), calls.toString());
        assertFalse(buffers.owns(doc));
        assertNull(buffers.documentOf(5));

        answers.remove("DOCUMENT_BUFFER");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, true)); // the kept buffer, by name
        buffers.show(doc);
        assertTrue(buffers.owns(doc));
        assertEquals(5, doc.bufnr);
        assertNotNull(buffers.documentOf(5));
    }

    /**
     * A show that failed leaves Neovim in the home window, not in the file shown before: the keys typed at the
     * new editor would change that one.
     */
    @Test
    void aFailedShowTakesNeovimToTheHomeWindow() throws Exception {
        DocumentBuffer before = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        answers.put("OPEN_WINDOW", 1001L);
        answers.put("SHOW_WINDOW", (Function<List<Object>, ?>) args -> {
            long win = Long.parseLong(String.valueOf(args.get(0)));
            return win < 0 ? 1000L : win; // -1: the home window
        });
        buffers.show(before, new EditorWindow(), "", false);
        assertEquals(1001, buffers.attachedWin());

        answers.put("CREATE_DOCUMENT_BUFFER", List.of(6L, true, false));
        answers.put("OPEN_WINDOW", new IllegalStateException("Invalid tabpage id: 3")); // a handler closed it
        DocumentBuffer next = new DocumentBuffer("/ws/b.txt");
        EditorWindow window = new EditorWindow();
        assertThrows(Exception.class, () -> buffers.show(next, window, "", false));

        assertEquals("SHOW_WINDOW [-1, 1, 0]", calls.get(calls.size() - 1), calls.toString());
        assertEquals(List.of(1, 1000), List.of(buffers.attachedBufnr(), buffers.attachedWin()));
        assertNull(buffers.attachedDocument());

        answers.put("OPEN_WINDOW", 1002L); // the user comes back to the editor
        buffers.show(next, window, "", false);
        assertEquals(List.of(6, 1002), List.of(buffers.attachedBufnr(), buffers.attachedWin()));
    }

    /** An unnamed scratch buffer whose attach fails cannot be reused: it is wiped. */
    @Test
    void anUnnamedBufferWhoseAttachFailsIsWiped() {
        DocumentBuffer doc = new DocumentBuffer("");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(6L, false, false, false));
        answers.put("nvim_buf_attach", new IllegalStateException("timed out"));

        assertThrows(Exception.class, () -> buffers.show(doc));

        assertTrue(calls.contains("nvim_buf_delete [" + Handle.buffer(6) + ", {force=true, unload=false}]"),
                calls.toString());
        assertFalse(buffers.owns(doc));
    }

    /** Neovim hangs: taking the buffer back fails too, which is logged with the buffer's number. */
    @Test
    void aBufferThatCannotBeTakenBackIsLogged() {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        answers.put("DOCUMENT_BUFFER", new IllegalStateException("timed out"));
        answers.put("CLOSE_DOCUMENT_BUFFER", new IllegalStateException("timed out again"));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(Exception.class, () -> buffers.show(doc));
            assertEquals(1, e.getSuppressed().length);
            log.assertLogged(Level.WARNING, "Buffer 5 could not be set up nor taken back");
        }
    }

    // ---- closing a buffer ----

    private DocumentBuffer shown(String name, long bufnr) throws Exception {
        DocumentBuffer doc = new DocumentBuffer(name);
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(bufnr, true, false));
        buffers.show(doc);
        calls.clear();
        return doc;
    }

    /**
     * Leaving the buffer fails (it times out), and the buffer is closed all the same: otherwise it
     * would stay listed and attached in Neovim, unknown to Java, which forgot it already.
     */
    @Test
    void aBufferIsClosedEvenWhenLeavingItFails() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("RELEASE_BUFFER", new IllegalStateException("timed out"));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(Exception.class, () -> buffers.close(doc));
            assertTrue(e.getMessage().contains("buffer 5 (/ws/a.txt)"), e.getMessage());
            log.assertLogged(Level.WARNING, "Closing buffer 5 (/ws/a.txt) failed");
        }

        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), calls.toString());
        assertFalse(buffers.owns(doc));
        assertEquals(1, buffers.attachedBufnr(), "the home buffer is attached");
    }

    /** Both steps fail: the first failure is the cause, the second is kept with it. */
    @Test
    void whenLeavingAndClosingFailBothFailuresAreKept() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("RELEASE_BUFFER", new IllegalStateException("release timed out"));
        answers.put("CLOSE_DOCUMENT_BUFFER", new IllegalStateException("close timed out"));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(Exception.class, () -> buffers.close(doc));
            assertTrue(e.getCause().getMessage().contains("release timed out"), e.getCause().toString());
            assertEquals(1, e.getCause().getSuppressed().length);
        }
    }

    /**
     * A plug-in's {@code :bwipeout 5 6} took the attached buffer (6) as well. Closing 5's editor then
     * comes back to the home buffer: going back to 6 failed with E86, and the close was logged as
     * failed. SHOW_WINDOW answers -2 for a buffer that is gone.
     */
    @Test
    void closingWhenTheAttachedBufferWasWipedInNeovimReturnsToTheHomeBuffer() throws Exception {
        DocumentBuffer a = shown("/ws/a.txt", 5);
        shown("/ws/b.txt", 6);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "6".equals(args.get(1)) ? -2L : 1000L);

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.close(a);
            log.assertNothingAtOrAbove(Level.WARNING);
        }

        // These documents have no editor window: both are shown in the home window (-1).
        int back = calls.indexOf("SHOW_WINDOW [-1, 6, 0]");
        assertTrue(back >= 0, calls.toString());
        assertEquals("SHOW_WINDOW [-1, 1, 0]", calls.get(back + 1), "then the home buffer");
        assertEquals(1, buffers.attachedBufnr(), "the home buffer is attached");
        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), calls.toString());
    }

    /**
     * The home buffer was wiped as well ({@code :bwipeout 1 6}): Neovim makes a new one (9), which
     * is attached for line events, shown in the home window and attached from then on.
     */
    @Test
    void closingWhenTheHomeBufferWasWipedTooShowsANewHomeBuffer() throws Exception {
        DocumentBuffer a = shown("/ws/a.txt", 5);
        shown("/ws/b.txt", 6);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> switch ((String) args.get(1)) {
            case "1", "6" -> -2L; // wiped
            default -> 1000L;
        });
        answers.put("HOME_BUFFER", 9L);

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.close(a);
            log.assertNothingAtOrAbove(Level.WARNING);
        }

        assertEquals(9, buffers.attachedBufnr(), "the new home buffer is attached");
        assertEquals(1000, buffers.attachedWin(), "in the home window");
        assertTrue(calls.contains("nvim_buf_attach [" + Handle.buffer(9) + ", true, {}]"), calls.toString());
        assertTrue(calls.contains("SHOW_WINDOW [-1, 9, 0]"), calls.toString());
    }

    /** The new home buffer is wiped at once as well: nothing is shown, and the window id is never -2. */
    @Test
    void aNewHomeBufferWipedAtOnceLeavesTheHomeWindowAttached() throws Exception {
        DocumentBuffer a = shown("/ws/a.txt", 5);
        shown("/ws/b.txt", 6);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "5".equals(args.get(1)) ? 1000L : -2L);
        answers.put("HOME_BUFFER", 9L);

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.close(a);
            log.assertNothingAtOrAbove(Level.WARNING);
        }

        assertEquals(9, buffers.attachedBufnr());
        assertEquals(1000, buffers.attachedWin(), "the home window, not -2");
    }

    /**
     * A buffer wiped in Neovim with no notice to Eclipse ({@code :noautocmd bwipeout 5}): the
     * editor's next show makes the buffer anew rather than failing on every activation.
     */
    @Test
    void showingADocumentWhoseBufferWasWipedMakesItAnew() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        shown("/ws/b.txt", 6);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "5".equals(args.get(1)) ? -2L : 1000L);
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(7L, true, false));

        buffers.show(doc);

        assertEquals(7, doc.bufnr);
        assertEquals(7, buffers.attachedBufnr());
        assertNull(buffers.documentOf(5), "the wiped number is no document's");
        assertEquals(doc, buffers.documentOf(7));
        assertTrue(calls.contains("SHOW_WINDOW [-1, 7, 0]"), calls.toString());
    }

    /**
     * The document's second editor is shown for the first time after the wipe: its window would be
     * opened on the wiped buffer, which OPEN_WINDOW refuses (-2). The buffer is made anew and the
     * window opened on that.
     */
    @Test
    void anEditorWindowOpenedOnAWipedBufferGetsTheBufferMadeAnew() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("OPEN_WINDOW", (Function<List<Object>, Object>) args -> "5".equals(args.get(0)) ? -2L : 1001L);
        // As Neovim does: the window shown is the one asked for (-1: the home window, 1000).
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "-1".equals(args.get(0)) ? 1000L
                : Long.parseLong((String) args.get(0)));
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(7L, true, false));

        buffers.show(doc, new EditorWindow(), "/ws", false);

        assertEquals(7, doc.bufnr);
        assertEquals(7, buffers.attachedBufnr());
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("OPEN_WINDOW [7, ")), calls.toString());
        assertTrue(calls.contains("SHOW_WINDOW [1001, 7, 0]"), calls.toString());
        assertEquals(1001, buffers.attachedWin(), "the editor's new window, not the home window");
    }

    // ---- a buffer Neovim closed by itself ----

    /**
     * A plug-in's {@code :bwipeout 5} (with autocommands, so the safety net's notice is sent) runs
     * just as a.txt's editor is activated, its show queued already. Neovim sends the notice during
     * the wipe, so the reader thread reads it before SHOW_WINDOW's answer -2; here it is delivered
     * the same way, while the fake Neovim answers. The show then makes the buffer anew as 7, before
     * the UI thread gets to the notice. The notice must have named a.txt's document all the same, so
     * that its editor closes: looked up by the number 5 on the UI thread, it would be found no more,
     * and the editor would stay open.
     */
    @Test
    void aWipeNoticeReadBeforeAShowMakesTheBufferAnewNamesItsDocument() throws Exception {
        EditorBuffers<String, String> editors = new EditorBuffers<>(); // the Eclipse side, as the attach manager keeps it
        DocumentBuffer doc = editors.add("a.txt", "a.txt's editor", () -> "/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        buffers.show(doc);
        shown("/ws/b.txt", 6); // the active editor's
        List<DocumentBuffer> closed = new ArrayList<>();
        buffers.setClosedHandler((document, window) -> closed.add(document));
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> {
            if ("5".equals(args.get(1))) {
                buffers.onClosed(5, EditorWindow.UNKNOWN); // the BufWipeout notice, read before this answer
                return -2L;
            }
            return 1000L;
        });
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(7L, true, false));

        buffers.show(doc);

        assertEquals(7, doc.bufnr, "made anew by the show");
        assertEquals(1, closed.size(), closed.toString());
        assertSame(doc, closed.get(0), "the notice named a.txt's document");
        // The UI thread, afterwards: the editor is found by the document, and not by the number.
        assertEquals("a.txt's editor", editors.editorShowing(closed.get(0)).orElseThrow().editor());
        assertTrue(editors.editorShowing(5, buffers::owns).isEmpty(), "5 is no document's buffer any more");
    }

    /**
     * The notice of a buffer that is no document's reaches no handler: the home buffer, a buffer
     * Neovim made for itself (help, {@code :enew}), or a document's buffer that Eclipse gave up
     * already (its last editor closed).
     */
    @Test
    void aCloseNoticeForABufferThatIsNoDocumentsIsDropped() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        List<DocumentBuffer> closed = new ArrayList<>();
        buffers.setClosedHandler((document, window) -> closed.add(document));

        buffers.onClosed(1, EditorWindow.UNKNOWN); // the home buffer
        buffers.onClosed(9, EditorWindow.UNKNOWN); // help
        buffers.close(doc);
        buffers.onClosed(5, EditorWindow.UNKNOWN);

        assertTrue(closed.isEmpty(), closed.toString());
    }

    // ---- closing an editor's window ----

    /** A quit's notice names its editor's window, also when Eclipse is told next that the window is gone. */
    @Test
    void aQuitsNoticeNamesTheEditorsWindow() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        List<EditorWindow> told = new ArrayList<>();
        buffers.setClosedHandler((document, quit) -> told.add(quit));
        buffers.onClosed(5, 1001);
        buffers.onWindowClosed(1001);
        assertEquals(List.of(window), told);
        buffers.onClosed(5, 4711); // a split's: no editor's window
        buffers.onClosed(5, EditorWindow.UNKNOWN);
        assertNull(told.get(1));
        assertNull(told.get(2));
    }

    /** A document shown in an editor's own window (1001), as Neovim answers: the window asked for. */
    private EditorWindow shownInWindow(String name, long bufnr) throws Exception {
        answers.put("OPEN_WINDOW", 1001L);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "-1".equals(args.get(0)) ? 1000L
                : Long.parseLong((String) args.get(0)));
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(bufnr, true, false));
        EditorWindow window = new EditorWindow();
        buffers.show(new DocumentBuffer(name), window, "/ws", false);
        calls.clear();
        return window;
    }

    // ---- a plug-in's handler that waits while a window opens ----

    /** Shows {@code document} in {@code window}, whose opening a plug-in's {@code TabNew} handler holds up. */
    private CompletableFuture<Object> showHeldUp(DocumentBuffer document, EditorWindow window) {
        CompletableFuture<Object> opening = new CompletableFuture<>();
        answers.put("OPEN_WINDOW", opening);
        answers.put("nvim_get_mode", Map.of("mode", "n", "blocking", false)); // Neovim is not busy
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        busy.checkAfter(1);
        assertThrows(LateAnswerException.class, () -> buffers.show(document, window, "/ws", false));
        return opening;
    }

    /** The next show takes the window the late call opened: a second one would leave a tab page nobody owns. */
    @Test
    void theNextShowTakesTheWindowThatWasStillOpening() throws Exception {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        EditorWindow window = new EditorWindow();
        CompletableFuture<Object> opening = showHeldUp(a, window);
        assertFalse(called("SHOW_WINDOW"), calls.toString());

        opening.complete(1001L);
        answers.put("SHOW_WINDOW", 1001L);
        buffers.show(a, window, "/ws", false);

        assertEquals(1, calls.stream().filter(call -> call.startsWith("OPEN_WINDOW ")).count(), calls.toString());
        assertTrue(calls.contains("SHOW_WINDOW [1001, 5, 0]"), calls.toString());
        assertEquals(1001, buffers.attachedWin());
        assertSame(a, buffers.attachedDocument());
    }

    /** The late call failed (the handler closed the tab page, say): the next show opens a window anew. */
    @Test
    void aLateOpeningThatFailedIsTriedAgain() throws Exception {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        EditorWindow window = new EditorWindow();
        CompletableFuture<Object> opening = showHeldUp(a, window);
        opening.completeExceptionally(new IllegalStateException("Tabpage was closed immediately"));

        answers.put("OPEN_WINDOW", 1002L);
        answers.put("SHOW_WINDOW", 1002L);
        buffers.show(a, window, "/ws", false);
        assertEquals(1002, buffers.attachedWin());
    }

    /** Neovim answers nothing, the mode neither: the show waits, however often it has asked. */
    @Test
    void aBusyNeovimIsWaitedForByTheShow() throws Exception {
        CompletableFuture<Object> opening = new CompletableFuture<>();
        answers.put("OPEN_WINDOW", opening);
        answers.put("SHOW_WINDOW", 1001L);
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        int[] asked = { 0 };
        boolean[] heldUp = { false };
        answers.put("nvim_get_mode", (Function<List<Object>, Object>) args -> {
            if (++asked[0] == 3) {
                heldUp[0] = busy.isLong(); // a <C-c> now goes past the queue
                opening.complete(1001L);
            }
            return new CompletableFuture<>();
        });
        busy.checkAfter(1);
        buffers.show(new DocumentBuffer("/ws/a.txt"), new EditorWindow(), "/ws", false);
        assertEquals(1001, buffers.attachedWin());
        assertTrue(heldUp[0]);
        assertFalse(busy.isLong());
        assertTrue(buffers.isWhereShown());
    }

    /** Keys Neovim holds for the file shown are not typed into the one before (answerCommandAsync). */
    @Test
    void afterAShowGivenUpNeovimIsNotWhereItWasToGo() throws Exception {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        EditorWindow window = new EditorWindow();
        CompletableFuture<Object> opening = showHeldUp(a, window);
        assertFalse(buffers.isWhereShown());
        opening.complete(1001L);
        answers.put("SHOW_WINDOW", 1001L);
        buffers.show(a, window, "/ws", false);
        assertTrue(buffers.isWhereShown());
    }

    /** A handler that waits and then fails, every time: the tries end. */
    @Test
    void aShowHeldUpEveryTimeIsGivenUpForGood() {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        EditorWindow window = new EditorWindow();
        for (int i = 0; i < DocumentBuffers.MOST_LATE_SHOWS; i++) {
            showHeldUp(a, window).completeExceptionally(new IllegalStateException("a handler's error"));
        }
        answers.put("OPEN_WINDOW", new CompletableFuture<>());
        assertThrows(IllegalStateException.class, () -> buffers.show(a, window, "/ws", false));
        assertThrows(LateAnswerException.class, () -> buffers.show(a, window, "/ws", false), "a later visit tries again");
    }

    /** Shows {@code document}, whose buffer's making a plug-in's {@code BufAdd} handler holds up. */
    private CompletableFuture<Object> creationHeldUp(DocumentBuffer document, String call) {
        CompletableFuture<Object> creating = new CompletableFuture<>();
        answers.put(call, creating);
        answers.put("nvim_get_mode", Map.of("mode", "n", "blocking", false));
        busy.checkAfter(1);
        assertThrows(LateAnswerException.class, () -> buffers.show(document));
        return creating;
    }

    /** The next show takes the buffer the late call made: a second one would get no name. */
    @Test
    void theNextShowTakesTheBufferThatWasStillBeingMade() throws Exception {
        for (String name : List.of("/ws/a.txt", "")) { // a file's, an untitled editor's
            calls.clear();
            DocumentBuffer a = new DocumentBuffer(name);
            CompletableFuture<Object> creating = creationHeldUp(a, "CREATE_DOCUMENT_BUFFER");
            long bufnr = name.isEmpty() ? 6 : 5;
            creating.complete(List.of(bufnr, !name.isEmpty(), false));
            buffers.show(a);
            assertEquals(1, calls.stream().filter(c -> c.startsWith("CREATE_DOCUMENT_BUFFER ")).count(), calls.toString());
            assertEquals(bufnr, a.bufnr);
        }
    }

    /** No show comes for it, the editor closed or the document renamed: it does not keep the file's name. */
    @Test
    void aBufferStillBeingMadeIsClosedAfterItsEditor() throws Exception {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        CompletableFuture<Object> creating = creationHeldUp(a, "CREATE_DOCUMENT_BUFFER");
        buffers.close(a);
        creating.complete(List.of(5L, true, false));
        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), calls.toString());

        creating = creationHeldUp(a, "CREATE_DOCUMENT_BUFFER");
        a.rename("/ws/b.txt");
        buffers.rename(a);
        creating.complete(List.of(6L, false, false)); // the name was another document's
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("nvim_buf_delete [" + Handle.buffer(6))), calls.toString());
    }

    /**
     * The file is closed and opened again while Neovim still makes its first buffer: the new editor
     * takes that one, however the path is spelled, and nothing closes it under the editor when the
     * call ends.
     */
    @Test
    void aFileOpenedAgainTakesTheBufferStillBeingMade() throws Exception {
        DocumentBuffer closed = new DocumentBuffer("/ws/a.txt");
        CompletableFuture<Object> creating = creationHeldUp(closed, "CREATE_DOCUMENT_BUFFER");
        buffers.close(closed);
        DocumentBuffer opened = new DocumentBuffer("/ws/sub/../a.txt");
        assertThrows(LateAnswerException.class, () -> buffers.show(opened));

        creating.complete(List.of(5L, true, false));
        buffers.show(opened);
        assertEquals(5, opened.bufnr);
        assertEquals(1, calls.stream().filter(c -> c.startsWith("CREATE_DOCUMENT_BUFFER ")).count(), calls.toString());
        assertFalse(called("CLOSE_DOCUMENT_BUFFER"), calls.toString());
    }

    /** The user comes back to the editor again and again during one long wait: that is one show given up. */
    @Test
    void visitsDuringOneWaitCountOnce() throws Exception {
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        EditorWindow window = new EditorWindow();
        CompletableFuture<Object> opening = showHeldUp(a, window);
        for (int i = 0; i < 2 * DocumentBuffers.MOST_LATE_SHOWS; i++) {
            assertThrows(LateAnswerException.class, () -> buffers.show(a, window, "/ws", false));
        }
        opening.complete(1001L);
        answers.put("SHOW_WINDOW", 1001L);
        buffers.show(a, window, "/ws", false);
        assertEquals(1001, buffers.attachedWin());
    }

    /** The editor is closed meanwhile: its window goes as soon as Neovim has opened it. */
    @Test
    void aWindowStillOpeningIsClosedAfterItsEditor() throws Exception {
        EditorWindow window = new EditorWindow();
        CompletableFuture<Object> opening = showHeldUp(new DocumentBuffer("/ws/a.txt"), window);

        buffers.closeWindow(window);
        assertFalse(called("CLOSE_WINDOW"), calls.toString());

        opening.complete(1001L);
        assertTrue(calls.contains("CLOSE_WINDOW [1001, 1]"), calls.toString());
    }

    /**
     * The home buffer was wiped in Neovim ({@code :bwipeout 2}), then the active editor closes:
     * Neovim makes a new home buffer (9) for the home window and names it in CLOSE_WINDOW's answer,
     * and Eclipse attaches it, in the same one call, rather than the gone one.
     */
    @Test
    void closingTheActiveWindowAfterTheHomeBufferWasWipedAttachesANewOne() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        answers.put("CLOSE_WINDOW", List.of(1000L, 9L));

        buffers.closeWindow(window);

        assertEquals(9, buffers.attachedBufnr(), "the new home buffer is attached");
        assertNull(buffers.attachedDocument());
        assertEquals(1000, buffers.attachedWin(), "in the home window");
        assertEquals(List.of("CLOSE_WINDOW [1001, 1]", "nvim_buf_attach [" + Handle.buffer(9) + ", true, {}]"),
                calls, "no call of its own to ask for the home buffer");
    }

    /** The home buffer is still there: it is not attached a second time. */
    @Test
    void closingTheActiveWindowKeepsAHomeBufferThatIsStillThere() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        answers.put("CLOSE_WINDOW", List.of(1000L, 1L));

        buffers.closeWindow(window);

        assertEquals(1, buffers.attachedBufnr());
        assertEquals(List.of("CLOSE_WINDOW [1001, 1]"), calls);
    }

    /** Closing a window that is not the attached one leaves the attached document as it is. */
    @Test
    void closingAnotherWindowKeepsTheAttachedDocument() throws Exception {
        EditorWindow other = shownInWindow("/ws/b.txt", 6);
        answers.put("OPEN_WINDOW", 1002L);
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        DocumentBuffer a = new DocumentBuffer("/ws/a.txt");
        buffers.show(a, new EditorWindow(), "/ws", false);
        calls.clear();
        answers.put("CLOSE_WINDOW", List.of(1000L, 1L));

        buffers.closeWindow(other);

        assertEquals(5, buffers.attachedBufnr());
        assertEquals(a, buffers.attachedDocument());
        assertEquals(1002, buffers.attachedWin());
        assertEquals(List.of("CLOSE_WINDOW [1001, 5]"), calls);
    }

    /** Neovim does not answer the close: the closed editor's document is not left attached. */
    @Test
    void aFailedCloseOfTheActiveWindowLeavesTheHomeBufferAttached() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        answers.put("CLOSE_WINDOW", new IllegalStateException("timed out"));

        assertThrows(Exception.class, () -> buffers.closeWindow(window));

        assertEquals(1, buffers.attachedBufnr());
        assertNull(buffers.attachedDocument());
        assertEquals(1000, buffers.attachedWin());
    }

    /**
     * The home buffer is wiped while it is the attached one (no editor active): Neovim's BufEnter of
     * the buffer it took instead brings Eclipse back (returnToAttached), which finds the home buffer
     * gone and shows a new one.
     */
    @Test
    void returningToAWipedAttachedHomeBufferShowsANewOne() throws Exception {
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "1".equals(args.get(1)) ? -2L : 1000L);
        answers.put("HOME_BUFFER", 9L);

        buffers.returnToAttached();

        assertEquals(9, buffers.attachedBufnr());
        assertEquals(1000, buffers.attachedWin());
        assertTrue(calls.contains("SHOW_WINDOW [-1, 9, 0]"), calls.toString());
    }

    /**
     * The last editor of a document shown in the home window (its own window was closed in Neovim)
     * closes after the home buffer was wiped: RELEASE_BUFFER puts a new home buffer there itself and
     * names it, and Eclipse takes it and goes back to it straight away; the close logs nothing.
     */
    @Test
    void closingADocumentAfterTheHomeBufferWasWipedTakesTheNewOne() throws Exception {
        DocumentBuffer a = shown("/ws/a.txt", 5);
        answers.put("RELEASE_BUFFER", List.of(List.of(), 9L));
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "1".equals(args.get(1)) ? -2L : 1000L);

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.close(a);
            log.assertNothingAtOrAbove(Level.WARNING);
        }

        assertEquals(List.of("RELEASE_BUFFER [5, 1]", "nvim_buf_attach [" + Handle.buffer(9) + ", true, {}]",
                "SHOW_WINDOW [-1, 9, 0]", "CLOSE_DOCUMENT_BUFFER [5]"), calls, "no call to ask for the home buffer");
        assertEquals(9, buffers.attachedBufnr());
    }

    /**
     * A plug-in holds up the making anew of the wiped buffer, then the editor closes: the closed document
     * does not stay attached, the home buffer is.
     */
    @Test
    void closingAfterTheMakingAnewWasHeldUpAttachesTheHomeBuffer() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "5".equals(args.get(1)) ? -2L : 1000L);
        creationHeldUp(doc, "CREATE_DOCUMENT_BUFFER");
        calls.clear();

        buffers.close(doc);

        assertEquals(1, buffers.attachedBufnr(), "the home buffer is attached");
        assertNull(buffers.attachedDocument(), "no closed document");
        assertTrue(calls.contains("SHOW_WINDOW [-1, 1, 0]"), "and Neovim shows it: " + calls);
    }

    /** The switch to the home buffer in that close fails too: logged at WARNING, saying what failed. */
    @Test
    void aFailedSwitchToTheHomeBufferAfterAHeldUpMakingAnewIsLogged() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("SHOW_WINDOW", (Function<List<Object>, Object>) args -> "5".equals(args.get(1)) ? -2L : 1000L);
        creationHeldUp(doc, "CREATE_DOCUMENT_BUFFER");
        answers.put("SHOW_WINDOW", new IllegalStateException("timed out again"));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            assertThrows(IllegalStateException.class, () -> buffers.close(doc));
            log.assertLogged(Level.WARNING, "Showing the home buffer after closing the editor of buffer 5 (/ws/a.txt)");
        }
        assertEquals(1, buffers.attachedBufnr(), "the home buffer is attached all the same");
    }

    /** Wiped again as soon as it was made: the show fails, naming the buffer. */
    @Test
    void aBufferWipedAgainAsSoonAsItWasMadeFailsTheShow() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("SHOW_WINDOW", -2L);
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(7L, true, false));

        Exception e = assertThrows(IllegalStateException.class, () -> buffers.show(doc));
        assertTrue(e.getMessage().contains("wiped in Neovim"), e.getMessage());
    }

    /** Eclipse no longer knows the window: closing it again asks nothing of Neovim. */
    private void assertForgotten(EditorWindow window) throws Exception {
        calls.clear();
        buffers.closeWindow(window);
        assertEquals(List.of(), calls, "the window is forgotten");
    }

    /**
     * Neovim switched the attached window (A's, 1001) to another document's buffer ({@code :b 6}),
     * and that document closes before Eclipse followed: RELEASE_BUFFER closes 1001, and A is shown
     * in the home window from then on rather than in the closed window.
     */
    @Test
    void anAttachedWindowClosedWithAnotherDocumentHandsOverToTheHomeWindow() throws Exception {
        DocumentBuffer b = shown("/ws/b.txt", 6);
        shownInWindow("/ws/a.txt", 5);
        assertEquals(1001, buffers.attachedWin());
        answers.put("RELEASE_BUFFER", List.of(List.of(1001L), 1L));

        buffers.close(b);

        assertEquals(1000, buffers.attachedWin(), "the home window, not the closed 1001");
        assertEquals(5, buffers.attachedBufnr(), "A stays attached");
    }

    /**
     * The document's editor windows close with its buffer (RELEASE_BUFFER names them before the
     * home buffer): Eclipse forgets them, and the attached one hands over to the home window.
     */
    @Test
    void theWindowsReleasedWithABufferAreForgotten() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        DocumentBuffer a = buffers.documentAt(5);
        answers.put("RELEASE_BUFFER", List.of(List.of(1001L), 1L));

        buffers.close(a);

        assertForgotten(window);
        assertEquals(1000, buffers.attachedWin(), "the home window");
        assertEquals(1, buffers.attachedBufnr());
    }

    /** Taking the new home buffer fails: the windows released are forgotten all the same. */
    @Test
    void theReleasedWindowsAreForgottenWhenTakingTheNewHomeBufferFails() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        DocumentBuffer a = buffers.documentAt(5);
        answers.put("RELEASE_BUFFER", List.of(List.of(1001L), 9L));
        answers.put("nvim_buf_attach", new IllegalStateException("timed out"));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            assertThrows(Exception.class, () -> buffers.close(a));
            log.assertLogged(Level.WARNING, "Closing buffer 5 (/ws/a.txt) failed");
        }

        assertForgotten(window);
        assertEquals(1000, buffers.attachedWin(), "the home window, not the closed one");
    }

    /**
     * RELEASE_BUFFER's earlier answer, a bare list of window ids (a class compiled against the old
     * script): the close fails and says so, rather than taking window 1002 as the home buffer.
     */
    @Test
    void anAnswerOfTheWrongShapeFailsTheCloseInsteadOfTakingAWindowAsTheHomeBuffer() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("RELEASE_BUFFER", List.of(1001L, 1002L));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(IllegalStateException.class, () -> buffers.close(doc));
            assertTrue(e.getCause().getMessage().contains("Unexpected answer from RELEASE_BUFFER"),
                    e.getCause().getMessage());
            log.assertLogged(Level.WARNING, "Closing buffer 5 (/ws/a.txt) failed");
        }
        assertFalse(called("nvim_buf_attach"), "no buffer 1002 attached");
        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), "closed all the same");
        assertEquals(1, buffers.attachedBufnr(), "the home buffer stays");
    }

    /**
     * A wrong answer when the attached editor's document closes: its window, which Neovim closed,
     * is not left as the attached one; the home buffer is attached in the home window.
     */
    @Test
    void anUnreadableReleaseOfTheAttachedDocumentLeavesTheHomeWindowAttached() throws Exception {
        shownInWindow("/ws/a.txt", 5);
        DocumentBuffer a = buffers.documentAt(5);
        assertEquals(1001, buffers.attachedWin());
        answers.put("RELEASE_BUFFER", List.of(1001L, 1002L));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            assertThrows(IllegalStateException.class, () -> buffers.close(a));
            log.assertLogged(Level.WARNING, "Closing buffer 5 (/ws/a.txt) failed");
        }
        assertEquals(1000, buffers.attachedWin(), "the home window, not the closed 1001");
        assertEquals(1, buffers.attachedBufnr());
    }

    /** A window id that is not a number fails the close rather than being skipped. */
    @Test
    void aReleasedWindowIdThatIsNotANumberFailsTheClose() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        answers.put("RELEASE_BUFFER", List.of(List.of("1001"), 1L));

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(IllegalStateException.class, () -> buffers.close(doc));
            assertTrue(e.getCause().getMessage().contains("Unexpected window id from RELEASE_BUFFER"),
                    e.getCause().getMessage());
            log.assertLogged(Level.WARNING, "Closing buffer 5 (/ws/a.txt) failed");
        }
    }

    /**
     * CLOSE_WINDOW's answer of the wrong shape fails the close with a warning (the session logs a
     * failed window close at FINE only); the home window stays known.
     */
    @Test
    void aCloseWindowAnswerOfTheWrongShapeFails() throws Exception {
        EditorWindow window = shownInWindow("/ws/a.txt", 5);
        answers.put("CLOSE_WINDOW", 1000L); // the answer before the home buffer was added

        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            Exception e = assertThrows(IllegalStateException.class, () -> buffers.closeWindow(window));
            assertTrue(e.getMessage().contains("Unexpected answer from CLOSE_WINDOW"), e.getMessage());
            log.assertLogged(Level.WARNING, "Unexpected answer from CLOSE_WINDOW");
        }
        assertEquals(1000, buffers.attachedWin(), "the home window");
        assertEquals(1, buffers.attachedBufnr(), "the home buffer, attached before the call");
    }

    @Test
    void aBufferThatClosesWellLeavesItThenClosesIt() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);

        buffers.close(doc);

        assertEquals("RELEASE_BUFFER [5, 1]", calls.get(0));
        assertEquals("CLOSE_DOCUMENT_BUFFER [5]", calls.get(calls.size() - 1));
        assertFalse(called("nvim_buf_delete"));
    }

    // ---- the first step of a route out of a float ----

    /**
     * The first step is sent the route and the script's own arguments, so that it ends the insert
     * of a float only where that script leaves it (windows_spec.lua, "leaves"): here the release
     * of buffer 5, the attached buffer 1 to show instead.
     */
    @Test
    void theFirstStepNamesTheRouteAndTheScriptsArguments() throws Exception {
        DocumentBuffer doc = shown("/ws/a.txt", 5);
        firstSteps.clear();

        buffers.close(doc);

        assertEquals("[release, 5, 1]", firstSteps.get(0), firstSteps.toString());
        assertEquals("RELEASE_BUFFER [5, 1]", calls.get(0));
    }

    /**
     * A first step that fails (Neovim busy past the wait) does not cost the second: the window is
     * closed all the same, as the caller has already forgotten it.
     */
    @Test
    void aFailedFirstStepStillSendsTheClose() throws Exception {
        EditorWindow other = shownInWindow("/ws/b.txt", 6);
        calls.clear();
        firstSteps.clear();
        firstStepAnswer = new IllegalStateException("Neovim is busy");

        buffers.closeWindow(other);

        assertEquals(List.of("[close, 1001, 1]"), firstSteps);
        assertEquals(List.of("CLOSE_WINDOW [1001, 1]"), calls);
    }

    /**
     * A first step that stopped an insert holds the second until Neovim reports the insert over:
     * {@code :stopinsert} takes effect only once its call is over, and under load Neovim can take
     * both calls in one batch, ending the insert in the editor's window instead of the float.
     */
    @Test
    void aStoppedInsertIsWaitedForBeforeTheClose() throws Exception {
        EditorWindow other = shownInWindow("/ws/b.txt", 6);
        calls.clear();
        firstStepAnswer = true;
        java.util.Iterator<String> modes = List.of("i", "niI", "n").iterator();
        answers.put("nvim_get_mode", (Function<List<Object>, Object>) args -> Map.of("mode", modes.next(), "blocking", false));

        buffers.closeWindow(other);

        assertEquals(List.of("nvim_get_mode []", "nvim_get_mode []", "nvim_get_mode []", "CLOSE_WINDOW [1001, 1]"), calls,
                "the close only once the mode is no insert's");
    }

    /** No insert stopped, no wait: the second step follows the first at once. */
    @Test
    void nothingStoppedNoWait() throws Exception {
        EditorWindow other = shownInWindow("/ws/b.txt", 6);
        calls.clear();

        buffers.closeWindow(other);

        assertEquals(List.of("CLOSE_WINDOW [1001, 1]"), calls);
    }

    /** A mode that cannot be read (Neovim gone, say) does not cost the second step either. */
    @Test
    void aFailedModeQuestionStillSendsTheClose() throws Exception {
        EditorWindow other = shownInWindow("/ws/b.txt", 6);
        calls.clear();
        firstStepAnswer = true;
        answers.put("nvim_get_mode", new IllegalStateException("connection closed"));

        buffers.closeWindow(other);

        assertEquals(List.of("nvim_get_mode []", "CLOSE_WINDOW [1001, 1]"), calls);
    }

    /** Only the scripts listed with their route go through the two steps; any other is refused. */
    @Test
    void aScriptWithoutARouteIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> buffers.leavingFloat(LuaScripts.HOME_BUFFER, List.of()));
        assertTrue(firstSteps.isEmpty() && calls.isEmpty(), calls.toString());
    }

    // ---- a buffer renamed after its file ----

    /** A buffer this Neovim made is renamed in place: it keeps its number (and Neovim its undo history). */
    @Test
    void aShownBufferIsRenamedInNeovimAndKeepsItsNumber() throws Exception {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        buffers.show(doc);
        answers.put("RENAME_DOCUMENT_BUFFER", true);

        doc.rename("/ws/b.txt");
        buffers.rename(doc);

        assertTrue(calls.contains("RENAME_DOCUMENT_BUFFER [5, /ws/b.txt]"), calls.toString());
        assertTrue(buffers.owns(doc));
        assertEquals(5, doc.bufnr);
    }

    /** Neovim refuses the name (a loaded buffer has it): the buffer is closed, to be made anew under it. */
    @Test
    void aRefusedRenameClosesTheBuffer() throws Exception {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        buffers.show(doc);
        answers.put("RENAME_DOCUMENT_BUFFER", false);

        doc.rename("/ws/b.txt");
        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.rename(doc);
            log.assertLogged(Level.WARNING, "Neovim refused the name /ws/b.txt for buffer 5");
        }

        assertTrue(calls.contains("CLOSE_DOCUMENT_BUFFER [5]"), calls.toString());
        assertFalse(buffers.owns(doc));
    }

    /**
     * The attached buffer's rename refused: the close leaves the home buffer attached for a moment,
     * and the editor's attach that follows the rename (queued right behind it) makes and attaches a
     * buffer under the new name. That show runs before any key typed after the rename.
     */
    @Test
    void aRefusedRenameOfTheAttachedBufferIsShownAgainByTheNextShow() throws Exception {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        buffers.show(doc);
        answers.put("RENAME_DOCUMENT_BUFFER", false);
        doc.rename("/ws/b.txt");
        try (ExpectedLog log = ExpectedLog.of(DocumentBuffers.class)) {
            buffers.rename(doc);
        }
        assertEquals(1, buffers.attachedBufnr(), "the home buffer until the attach");
        assertNull(buffers.attachedDocument());

        answers.put("CREATE_DOCUMENT_BUFFER", List.of(7L, true, false));
        buffers.show(doc); // the attach's
        assertTrue(calls.stream().anyMatch(call -> call.startsWith("CREATE_DOCUMENT_BUFFER [/ws/b.txt")), calls.toString());
        assertEquals(7, buffers.attachedBufnr());
        assertEquals(doc, buffers.attachedDocument());
        assertFalse(doc.isInSyncAt(1), "out of sync: the attach pushes the document into it");
    }

    /**
     * A buffer this Neovim has not made (not shown yet, or a Neovim restarted since) is not renamed
     * in Neovim; it is made under the new name when shown.
     */
    @Test
    void aBufferNotMadeYetIsMadeUnderItsNewName() throws Exception {
        DocumentBuffer doc = new DocumentBuffer("/ws/a.txt");
        doc.rename("/ws/b.txt");
        buffers.rename(doc);
        assertFalse(called("RENAME_DOCUMENT_BUFFER"), calls.toString());

        answers.put("CREATE_DOCUMENT_BUFFER", List.of(5L, true, false));
        buffers.show(doc);
        assertTrue(calls.stream().anyMatch(call -> call.startsWith("CREATE_DOCUMENT_BUFFER [/ws/b.txt")), calls.toString());
    }
}

