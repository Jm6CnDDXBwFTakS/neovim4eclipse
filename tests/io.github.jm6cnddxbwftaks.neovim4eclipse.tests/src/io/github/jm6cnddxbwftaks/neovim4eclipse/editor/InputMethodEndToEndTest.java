// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.requireKeyboardFocus;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.jface.text.link.ILinkedModeListener;
import org.eclipse.jface.text.link.LinkedModeModel;
import org.eclipse.jface.text.link.LinkedPosition;
import org.eclipse.jface.text.link.LinkedPositionGroup;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.IME;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PageKind;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * Japanese typed through a real input method, on Neovim's {@code :} line, in a plug-in's float and
 * in Normal mode: real keys, a real candidate list, a real Neovim. {@code LineInputMethodTest} sends
 * the same widget events of its own making; only an input method shows which events come, in which
 * order, and where the list opens.
 *
 * <p><b>Words used here.</b> While you type {@code kyou}, the input method shows きょう underlined and
 * keeps it to itself: the <em>composition</em>. Space <em>converts</em> it (今日); a second Space opens
 * the <em>candidate list</em>, a window of the input method's own. Enter <em>commits</em>: only now
 * does the program get the text.
 *
 * <p><b>Where it runs.</b> On macOS with Apple's Japanese input method ({@link MacInputMethodDriver};
 * skipped where it is not added). On Linux inside {@code releng/input-method-session.sh}, which starts IBus
 * with the Japanese input method Anthy on a screen of its own (outside it the class fails at once:
 * the keys would go to whatever window has the keyboard); on Windows with the Microsoft IME, where
 * Japanese is installed (skipped where it is not). Each system's keys and list come from its {@link
 * InputMethodDriver}; the steps are the same. Hence the tag {@code inputMethod}, which {@code -Pui}
 * and {@code -PbeforePush} leave out and {@code LikeCi} runs in a Maven run of its own
 * (CONTRIBUTING.md, "The input method tests").
 *
 * <p>What no test does stays for a person on macOS, on the card {@code ime-keys} (docs/MANUAL_CHECKS.md).
 */
@Tag("inputMethod")
class InputMethodEndToEndTest extends EndToEndTestBase {

    /** The document as the test found it: no key typed on the line or in the float may reach it. */
    private String text;
    private InputMethodDriver input;

    @BeforeAll
    static void onlyWhereADriverRuns() {
        InputMethodDriver.requireHere();
    }

    @BeforeEach
    void focusTheText() {
        text = document.get();
        requireKeyboardFocus(widget, TIMEOUT_MS);
        input = InputMethodDriver.forThisSystem(widget);
        input.direct();
    }

    /** Whatever a failed test left open is closed, so that the next one does not fail for it. */
    @AfterEach
    void closeTheLine() {
        try {
            if (input != null) { // null: the test did not get to its first key
                // Esc first, the input method still as the test left it: it drops a composition,
                // where turning the input method off (restore) would commit it, into the file in
                // Normal mode. The first Esc also ends an r still waiting for its character.
                input.press("Escape");
                settle();
                for (int i = 0; i < 5 && (composing() || !commandLine().isEmpty() || session.isWaitingForArgument()); i++) {
                    input.press("Escape");
                    settle();
                }
            }
        } finally {
            try {
                if (input != null) {
                    input.restore();
                }
            } finally {
                SessionProbe.lua(session, "vim.cmd.stopinsert() pcall(vim.keymap.del, 'i', '<C-t>')"
                        + " pcall(vim.api.nvim_win_close, vim.g.n4e_float or -1, true) vim.g.n4e_float = nil");
                settle();
            }
        }
    }

    /** The whole way of a word: composed, converted, kept with an Enter that does not run the line, run. */
    @Test
    void aWordIsComposedConvertedAndCommittedOnce() {
        openLine(":echo \"");
        input.japanese();
        compose("kyou", "きょう");
        expectCommandLine(":echo \""); // Neovim has none of it yet
        openTheList("きょう", "the candidate list at the line's cursor");
        String chosen = anotherWordThan("きょう");
        input.keep();
        expectCommandLine(":echo \"" + chosen);
        await("the composition over", () -> !composing());

        input.direct();
        input.type("\"");
        expectCommandLine(":echo \"" + chosen + "\""); // once, and the Enter before did not run the line
        input.press("Return");
        expectCommandLine("");
        expectShown(chosen);
        assertEquals(text, document.get());
    }

    /** Kana kept as they are: each once, with no Latin letter of the keys that made them. */
    @Test
    void kanaAreCommittedWithoutTheirKeys() {
        openLine(":");
        input.japanese();
        String word = compose("konnnichiha", "こんにちは"); // nn is ん, then ni
        input.keep();
        expectCommandLine(":" + word);
        input.direct();
        input.press("Escape");
        expectCommandLine("");
        assertEquals(text, document.get());
    }

    /** Esc belongs to the input method while it composes; only the next one is Neovim's. */
    @Test
    void escDropsTheCompositionAndKeepsTheLine() {
        openLine(":abc");
        input.japanese();
        compose("ka", "か");
        input.drop();
        await("the composition dropped", () -> !composing());
        expectCommandLine(":abc");
        input.direct();
        input.press("Escape");
        expectCommandLine("");
        assertEquals(text, document.get());
    }

    /** A plug-in's prompt in a float: the composition and the list are at its cursor, the text goes there. */
    @Test
    void aFloatsPromptTakesTheWord() {
        SessionProbe.lua(session, FloatingWindowsEndToEndTest.OPEN_PROMPT);
        await("the prompt with the cursor", () -> widget.getCaret() == null);
        input.japanese();
        compose("kyou", "きょう");
        openTheList("きょう", "the candidate list at the prompt's cursor");
        String chosen = anotherWordThan("きょう");
        input.keep();
        await("the word in the prompt, once", () -> ("> " + chosen).equals(
                SessionProbe.lua(session, "return vim.api.nvim_buf_get_lines(vim.g.n4e_prompt, 0, -1, false)[1]")));
        assertEquals(text, document.get());
    }

    /**
     * The text behind the line is highlighted, then changed, while the list is open, as by a plug-in's
     * timer: StyledText may put the caret back in the text each time, and it must return to the line,
     * where the list is.
     */
    @Test
    void aRedrawOrChangeOfTheTextLeavesTheListAtTheLine() {
        openLine(":echo \"");
        input.japanese();
        compose("kyou", "きょう");
        openTheList("きょう", "the candidate list at the line's cursor");
        for (String highlight : List.of("vim.fn.matchadd('Search', 'alp')", "vim.fn.clearmatches()")) {
            SessionProbe.lua(session, highlight + " vim.cmd.redraw()");
            settle();
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
            await("the caret and the list still at the line after " + highlight, this::caretAndListAreAtTheComposition);
        }
        for (String line : List.of("changed", "changed again")) {
            // Scheduled, as a timer's work is: Neovim waits for Eclipse to take the change, and this
            // thread is Eclipse's.
            SessionProbe.lua(session, "vim.schedule(function() vim.api.nvim_buf_set_lines(0, 0, 1, false, { '" + line
                    + "' }) vim.cmd.redraw() end)");
            await("the text \"" + line + "\" in the editor", () -> document.get().startsWith(line + "\n"));
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
            await("the caret and the list still at the line after \"" + line + "\"", this::caretAndListAreAtTheComposition);
        }
        assertTrue(composing(), "still composing");
    }

    /**
     * Another application takes the keyboard: the composition ends unsent and the line stays, not
     * run, for when you come back. On Windows the Microsoft IME commits the composition as the window
     * loses the focus, and the plug-in drops that commit.
     */
    @Test
    void anotherApplicationEndsTheCompositionNotTheLine() {
        openLine(":abc");
        input.japanese();
        compose("ka", "か");
        leaveForAnotherApplication();
        await("the composition over", () -> !composing());
        input.direct();
        input.type("d");
        expectCommandLine(":abcd");
        assertEquals(text, document.get());
    }

    /**
     * A click in the text abandons the line, and with it the composition, which must not turn up later;
     * the candidate list closes, and the cursor goes to the click.
     */
    @Test
    void aClickInTheTextDropsLineAndComposition() {
        openLine(":abc");
        input.japanese();
        compose("ka", "か");
        openTheList("か", "the candidate list");
        clickAt(document.get().indexOf("gamma") + 2);
        expectCommandLine("");
        await("the composition over and its list closed", () -> !composing() && !input.listIsOpen(box()));
        await("the cursor at the click", () -> cursorLine() == 3);
        input.direct();
        openLine(":");
        input.type("x");
        expectCommandLine(":x"); // a か kept somewhere would come before the x
        assertEquals(text, document.get());
    }

    /** Eclipse's Paste goes to the line after a committed word, with the input method still on. */
    @Test
    void pasteFollowsACommittedWord() {
        SystemClipboard.INSTANCE.copy(ClipboardPort.Selection.CLIPBOARD, "src");
        openLine(":");
        input.japanese();
        String word = compose("kaka", "かか");
        input.keep();
        expectCommandLine(":" + word);
        input.press("shift+Insert");
        expectCommandLine(":" + word + "src");
        assertEquals(text, document.get());
    }

    /**
     * In Normal mode a composition is no edit: neither text changes, the file is not marked changed,
     * and {@code u} finds nothing to undo (it once brought きょう back as text). The {@code x} at the
     * end is the proof: it is the first change Neovim knows of, at the cursor's old place.
     */
    @Test
    void inNormalModeAWordLeavesFileAndUndoAlone() {
        cursorTo("beta", 2);
        input.japanese();
        compose("kyou", "きょう");
        assertEquals(widget.getLocationAtOffset(widget.getCaretOffset()), box().getLocation(), "drawn at the cursor");
        openTheList("きょう", "the candidate list at the cursor");
        anotherWordThan("きょう");
        assertEquals(text, document.get(), "nor does converting change the text");
        input.keep();
        await("the composition over", () -> !composing());
        assertEquals(text, document.get());
        assertFalse(editor.isDirty(), "not marked changed");

        input.direct();
        input.type("ux");
        expectText("alpha\nbea\ngamma\n");
        assertEquals(1L, SessionProbe.lua(session, "return vim.fn.undotree().seq_last"), "the x alone is an undo step");
    }

    /** After {@code r} the committed character is the one it waits for: one change, which {@code u} takes back. */
    @Test
    void aCommittedCharacterIsTheOneRWaitsFor() {
        cursorTo("beta", 2);
        waitForACharacter();
        input.japanese();
        compose("ka", "か");
        input.keep();
        expectText("alpha\nbeかa\ngamma\n");
        input.direct();
        input.type("u");
        expectText(text);
    }

    /**
     * Another application takes the keyboard while {@code r} waits: nothing is sent, and {@code r} waits
     * on. On Windows the Microsoft IME commits as the window loses the focus: sent, that commit
     * replaced the character.
     */
    @Test
    void anotherApplicationEndsTheCompositionNotTheWait() {
        cursorTo("beta", 2);
        waitForACharacter();
        input.japanese();
        compose("ka", "か");
        leaveForAnotherApplication();
        await("the composition over", () -> !composing());
        assertEquals(text, document.get());
        input.direct();
        input.type("x");
        expectText("alpha\nbexa\ngamma\n");
    }

    /** A click in the text drops the composition and moves the cursor; the next key is a command there. */
    @Test
    void aClickInNormalModeDropsTheComposition() {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        openTheList("か", "the candidate list");
        countKeysSent();
        clickAt(document.get().indexOf("alpha") + 2);
        await("the composition over and its list closed", () -> !composing() && !input.listIsOpen(box()));
        await("the cursor at the click", () -> cursorLine() == 1);
        input.direct();
        input.type("x");
        expectText("alha\nbeta\ngamma\n");
        assertEquals(0L, keysSent(), "nothing of the composition was sent");
    }

    /**
     * Eclipse mode, switched on while something is composed (the tool bar's button takes no focus): the
     * keys are Eclipse's from now on, and the composition does not follow them into the text. Its
     * events say "replace the document's start", so いま typed next would stand there.
     */
    @Test
    void switchingToEclipseModeDropsTheComposition() {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        controller.setNeovimModeActive(false);
        try {
            await("the composition over", () -> !composing());
            input.type("ima");
            String word = shown("Eclipse's own composition", "いま");
            input.keep();
            expectText("alpha\nbe" + word + "ta\ngamma\n");
        } finally {
            input.direct();
            controller.setNeovimModeActive(true);
        }
    }

    /**
     * The same switch, then a plain letter: no new composition asks for its place, and GTK hands SWT the
     * letter as a commit at the old one, the document's start.
     */
    @Test
    void aPlainKeyAfterSwitchingToEclipseModeStandsAtTheCaret() {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        controller.setNeovimModeActive(false);
        try {
            await("the composition over", () -> !composing());
            input.direct();
            input.type("xy");
            expectText("alpha\nbexyta\ngamma\n");
        } finally {
            controller.setNeovimModeActive(true);
        }
    }

    /**
     * The other way round: something is composed into the text in Eclipse mode, and Neovim mode comes
     * back. The composition ends and its text leaves the file, in both programs: the keys that would
     * finish it are Neovim's now, and か alone would stay behind.
     */
    @Test
    void switchingToNeovimModeTakesEclipsesCompositionOut() {
        cursorTo("beta", 2);
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        controller.setNeovimModeActive(false);
        try {
            input.japanese();
            composeInTheText("ka", "か");
            controller.setNeovimModeActive(true);
            assertEquals(text, document.get(), "at once, whenever the input method answers");
            compose("ki", "き"); // Neovim's: a new one, not かき
            input.drop();
            await("the composition dropped", () -> !composing());
            input.direct();
            input.type("x");
            expectText("alpha\nbea\ngamma\n"); // at the place the composition had, in Neovim as here
        } finally {
            input.direct();
            controller.setNeovimModeActive(true);
        }
    }

    /**
     * Eclipse mode, Neovim mode and Eclipse mode again while composing, with and without keys in
     * between: what was composed is gone, what follows stands at the caret, and nothing of the user's
     * text goes with it. The input method's late answer once took the characters after the caret.
     */
    @Test
    void twoSwitchesWhileComposingKeepTheText() {
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        try {
            for (String between : List.of("", "kiku")) {
                cursorTo("beta", 2);
                controller.setNeovimModeActive(false);
                input.japanese();
                composeInTheText("ka", "か");
                controller.setNeovimModeActive(true);
                if (!between.isEmpty()) {
                    input.type(between);
                    shown("composed for Neovim", "きく");
                }
                controller.setNeovimModeActive(false);
                input.type("ke");
                await("Eclipse's new composition", () -> composition().equals("け"));
                input.keep();
                expectText("alpha\nbeけta\ngamma\n");
                input.press("BackSpace");
                expectText(text);
                input.direct();
                controller.setNeovimModeActive(true);
            }
        } finally {
            input.direct();
            controller.setNeovimModeActive(true);
        }
    }

    /** Neovim ends an insert Eclipse types while something is composed there (a plug-in's timer): the same. */
    @Test
    void anInsertNeovimEndsTakesTheCompositionOut() {
        cursorTo("beta", 2);
        input.type("i");
        await("the insert", () -> "i".equals(session.getMode()));
        input.japanese();
        composeInTheText("ka", "か");
        SessionProbe.lua(session, "vim.cmd.stopinsert()");
        expectText(text);
        await("Normal mode", () -> "n".equals(session.getMode())); // か leaves the text before that
        input.type("ki");
        await("a composition of Neovim's", () -> composing() && composition().equals("き"));
        input.keep(); // き is no command
        await("the composition over", () -> !composing());
        assertEquals(text, document.get());
    }

    /**
     * A plug-in of Neovim's changes the first line while Eclipse composes (a "last changed" stamp from a
     * timer). SWT then looks for the composing text too far right: going on with it once took the
     * letters after it, and ending it the user's own か. Both must find the composing text itself.
     */
    @Test
    void changesAboveLeaveEclipsesCompositionInItsPlace() {
        String user = "alpha\n書いたか、と\ngamma\n";
        document.set(user);
        expectNeovimText(user);
        text = user;
        cursorTo("書い", 2);
        input.type("i");
        await("the insert", () -> "i".equals(session.getMode()));
        input.japanese();
        composeInTheText("ka", "か");
        stampFirstLine("one");
        input.type("ki");
        String word = shown("it goes on", "かき");
        assertEquals("one\n書い" + word + "たか、と\ngamma\n", document.get());
        input.press("BackSpace");
        await("か alone again", () -> composition().equals("か"));
        stampFirstLine("two");
        stampFirstLine("three");
        SessionProbe.lua(session, "vim.cmd.stopinsert()");
        expectText("three\n書いたか、と\ngamma\n");
        expectNeovimText(document.get());
    }

    /**
     * Another editor is activated while something is composed for Neovim: the first editor's controller
     * goes, and a new one comes with the return. GTK still holds the old composition's place, the
     * document's start, for that editor's text: a letter typed in Eclipse mode must not stand there.
     */
    @Test
    void anotherEditorAndBackLeavesNothingOfTheComposition() throws Exception {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        openOtherFile();
        page().activate(editor);
        waitForAttach(editor, "test.txt again");
        requireKeyboardFocus(widget, TIMEOUT_MS);
        input.direct();
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        controller.setNeovimModeActive(false);
        try {
            widget.setCaretOffset(text.indexOf("beta") + 2);
            input.type("xy");
            expectText("alpha\nbexyta\ngamma\n");
        } finally {
            controller.setNeovimModeActive(true);
        }
    }

    /** Neovim is detached from the editor while something is composed for it: the text stays, and so does its start. */
    @Test
    void detachingWhileComposingKeepsTheText() throws Exception {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        EditorAttachManager.getInstance().detach();
        try {
            await("the input method's answer", () -> composition().isEmpty());
            assertEquals(text, document.get());
            input.direct();
            input.type("xy");
            expectText("alpha\nbexyta\ngamma\n");
        } finally {
            EditorAttachManager.getInstance().attach(editor, true);
            waitForAttach(editor, "test.txt attached again");
        }
    }

    /**
     * The line closes while something is composed for it ({@code Ctrl-C}, which the input method lets
     * through, or a plug-in): the composition goes with it. It once stayed, drawn where the line had been,
     * and its commit went to Normal mode as keys.
     */
    @Test
    void aLineThatClosesTakesItsCompositionAlong() {
        openLine(":abc");
        input.japanese();
        compose("ka", "か");
        countKeysSent();
        SessionProbe.lua(session, "vim.api.nvim_input('<C-c>')");
        expectCommandLine("");
        await("the composition over", () -> !composing() && composition().isEmpty());
        input.press("Return"); // Neovim's now: it only moves the cursor
        settle();
        assertEquals(0L, keysSent(), "nothing of the composition was sent");
        assertEquals(text, document.get());
    }

    /** The same for a plug-in's prompt: its float closes, and what was composed for it is neither drawn nor sent. */
    @Test
    void aFloatThatClosesTakesItsCompositionAlong() {
        SessionProbe.lua(session, FloatingWindowsEndToEndTest.OPEN_PROMPT);
        await("the prompt with the cursor", () -> widget.getCaret() == null);
        input.japanese();
        compose("ka", "か");
        countKeysSent();
        SessionProbe.lua(session, "vim.cmd.stopinsert() vim.api.nvim_win_close(vim.g.n4e_float, true)");
        await("the caret back in the text", () -> widget.getCaret() != null);
        await("the composition over", () -> !composing() && composition().isEmpty());
        assertEquals(0L, keysSent(), "nothing of the composition was sent");
        assertEquals(text, document.get());
    }

    /** The same for an insert Neovim types that a plug-in ends: Return, meant for the word, commits nothing. */
    @Test
    void replaceModeEndedByAPluginTakesItsCompositionAlong() {
        cursorTo("beta", 2);
        input.type("R");
        await("Replace mode", () -> session.getMode().startsWith("R"));
        input.japanese();
        compose("ka", "か");
        countKeysSent();
        SessionProbe.lua(session, "vim.cmd.stopinsert()");
        await("Normal mode", () -> "n".equals(session.getMode()));
        await("the composition over", () -> !composing() && composition().isEmpty());
        assertEquals(0L, keysSent(), "nothing of the composition was sent");
        assertEquals(text, document.get());
    }

    /**
     * An insert ends while something is composed in it, by Neovim or by a key of yours bound to Neovim's
     * {@code Esc} (the input method takes {@code Esc} itself, but not every chord): Neovim gets
     * the typed letters alone, as one change. か once went along, and {@code u} brought it back as text.
     */
    @Test
    void anInsertThatEndsHandsOverNoComposingText() {
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        SessionProbe.lua(session, "vim.keymap.set('i', '<C-t>', '<Esc>')");
        for (Runnable end : List.<Runnable>of(() -> SessionProbe.lua(session, "vim.cmd.stopinsert()"),
                () -> controller.sendKey("<Esc>"), () -> controller.sendKey("<C-t>"))) {
            cursorTo("beta", 2);
            input.type("i");
            await("the insert", () -> "i".equals(session.getMode()));
            input.type("xy");
            input.japanese();
            input.type("ka");
            await("か in the text", () -> document.get().equals("alpha\nbexyかta\ngamma\n"));
            end.run();
            await("Normal mode", () -> "n".equals(session.getMode()));
            expectText("alpha\nbexyta\ngamma\n");
            expectNeovimText(document.get());
            assertEquals("xy", SessionProbe.lua(session, "return vim.fn.getreg('.')"), "what . repeats");
            input.direct();
            input.type("u");
            expectText(text);
            expectNeovimText(text);
        }
    }

    /** The first text of an emptied file is composed: it stands before the file's last line break, as a typed one does. */
    @Test
    void aWordComposedInAnEmptiedFileKeepsItsLastLineBreak() {
        input.type("ggdG");
        await("an empty text", () -> document.get().isEmpty());
        input.type("i");
        await("Eclipse typing", session::isEclipseTypingReady);
        input.japanese();
        input.type("ka");
        await("か in the text", () -> document.get().equals("か\n"));
        input.keep();
        await("か committed", () -> !composing());
        expectText("か\n");
        input.direct();
        input.press("Escape");
        await("Normal mode", () -> "n".equals(session.getMode()));
        expectNeovimText(document.get());
    }

    /** {@code Ctrl-W} while composing: it deletes the typed word, not か, and the insert goes on, composing too. */
    @Test
    void aCtrlKeyOfNeovimsEndsTheCompositionNotTheInsert() {
        cursorTo("beta", 2);
        input.type("i");
        await("Eclipse typing", session::isEclipseTypingReady);
        input.type("xy");
        input.japanese();
        input.type("ka");
        await("か in the text", () -> document.get().equals("alpha\nbexyかta\ngamma\n"));
        EditorAttachManager.getInstance().activeControllerForTests().sendKey("<C-w>");
        expectText(text);
        await("Eclipse typing again", session::isEclipseTypingReady);
        assertEquals("i", session.getMode());
        composeInTheText("ki", "き");
        input.keep();
        expectText("alpha\nbeきta\ngamma\n");
        input.direct();
        input.press("Escape");
        await("Normal mode", () -> "n".equals(session.getMode()));
        expectNeovimText(document.get());
        input.type("u"); // Neovim's own mapping of Ctrl-W (<C-g>u<C-w>) begins a new undo step
        expectText("alpha\nbexyta\ngamma\n"); // xy as typed, no か
        input.type("u");
        expectText(text);
    }

    /**
     * A word composed right behind a {@code Ctrl} key, before Neovim's text for that key has reached the
     * editor, is Neovim's, as a letter typed then is. The widget
     * once composed it into the document, and Neovim's text then replaced it: き was lost.
     */
    @Test
    void wordsComposedWhileNeovimTakesACtrlKeyAreKept() {
        CountDownLatch busy = ctrlWHeldBackWhileTypingXy();
        try {
            for (String[] word : new String[][] { { "ki", "き" }, { "ku", "く" } }) {
                composedMeanwhile(word[0], word[1]);
                input.keep();
                waitUntil(word[1] + " committed", TIMEOUT_MS, () -> !composing());
            }
        } finally {
            busy.countDown();
        }
        expectText("alpha\nbeきくta\ngamma\n");
        expectNeovimText(document.get());
        await("Eclipse typing again", () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
        composeInTheTextOf(document.get(), "ke", "け"); // the widget's again
        input.keep();
        expectText("alpha\nbeきくけta\ngamma\n");
        input.direct();
        input.press("Escape");
        await("Normal mode", () -> "n".equals(session.getMode()));
        expectNeovimText(document.get());
    }

    /** The same, still composing when Neovim's text arrives: the word goes on, and its commit goes to Neovim. */
    @Test
    void aWordBegunWhileNeovimTakesACtrlKeyGoesOnAfterIt() {
        CountDownLatch busy = ctrlWHeldBackWhileTypingXy();
        try {
            composedMeanwhile("ki", "き");
        } finally {
            busy.countDown();
        }
        expectText(text);
        await("Eclipse's turn put off", () -> session.isEclipseTypingReady() && session.isNeovimDrivenInsert());
        input.type("ku");
        String word = shown("one word", "きく");
        assertTrue(composing(), "drawn at the cursor");
        assertEquals(text, document.get());
        input.keep();
        expectText("alpha\nbe" + word + "ta\ngamma\n");
        expectNeovimText(document.get());
        await("Eclipse typing again", () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
    }

    /** An insert begins while a word is composed in Normal mode ({@code i} typed just before it): the word goes on, into the insert. */
    @Test
    void aWordBegunJustBeforeAnInsertGoesIntoIt() {
        cursorTo("beta", 2);
        input.japanese();
        compose("ka", "か");
        SessionProbe.lua(session, "vim.cmd.startinsert()");
        await("the insert", () -> "i".equals(session.getMode()));
        input.type("ki");
        String word = shown("one word", "かき");
        assertTrue(composing(), "drawn at the cursor");
        assertEquals(text, document.get());
        input.keep();
        expectText("alpha\nbe" + word + "ta\ngamma\n");
        expectNeovimText(document.get());
    }

    /**
     * A linked edit (a template, a completion's arguments) is accepted while composing, and the caret goes
     * to its exit, after the word: Neovim's cursor too. It once went one character per composed one too
     * far, here to the next line.
     */
    @Test
    void aLinkedEditAcceptedWhileComposingLeavesTheCursorAtItsExit() throws Exception {
        LinkedPositionGroup group = new LinkedPositionGroup();
        group.addPosition(new LinkedPosition(document, text.indexOf("beta"), 4));
        LinkedModeModel model = new LinkedModeModel();
        model.addGroup(group);
        model.forceInstall();
        cursorTo("beta", 2);
        input.type("i");
        await("the insert", session::isEclipseTypingReady);
        input.japanese();
        input.type("ka");
        await("か in the text", () -> document.get().equals("alpha\nbeかta\ngamma\n"));
        widget.setCaretOffset(document.get().indexOf("ta\n") + 2); // as LinkedModeUI does before it leaves
        model.exit(ILinkedModeListener.UPDATE_CARET);
        await("Normal mode", () -> "n".equals(session.getMode()));
        expectText(text);
        input.direct();
        input.type("x"); // at the exit, the end of the line: on its last letter
        expectText("alpha\nbet\ngamma\n");
        expectNeovimText(document.get());
    }

    /** Neovim is attached while Eclipse composes in the text: the half word leaves it, and the next is Neovim's. */
    @Test
    void attachingWhileComposingTakesEclipsesCompositionOut() throws Exception {
        cursorTo("beta", 2);
        EditorAttachManager.getInstance().detach();
        try {
            input.japanese();
            input.type("ka");
            waitUntil("か in the text", TIMEOUT_MS, () -> {
                settle();
                return document.get().equals("alpha\nbeかta\ngamma\n");
            });
        } finally {
            EditorAttachManager.getInstance().attach(editor, true);
            waitForAttach(editor, "test.txt attached again");
        }
        expectText(text);
        expectNeovimText(text);
        compose("ki", "き"); // a new one, not かき
    }

    /** The command-line window ({@code q:}) has the keyboard itself: a commit reaches it as typed keys. */
    @Test
    void theCommandLineWindowTakesTheCommit() {
        SessionProbe.lua(session, "vim.api.nvim_feedkeys('q:i', 'n', false)");
        waitUntil("an insert in the command-line window", TIMEOUT_MS, () -> ":i".equals(
                SessionProbe.lua(session, "return vim.fn.getcmdwintype() .. vim.fn.mode()")));
        try {
            if (PlatformUtil.isMac()) {
                GridCanvas window = (GridCanvas) widget.getDisplay().getFocusControl();
                aWordIsShownAndListedOver(widget, () -> widget.getDisplay().map(window, widget, window.cursorCell()));
            }
            input.japanese();
            input.type("ka"); // composed out of the editor's sight: the window has the keyboard
            input.keep();
            waitUntil("か typed there", TIMEOUT_MS, () -> "か".equals(
                    SessionProbe.lua(session, "return vim.api.nvim_get_current_line()")),
                    () -> "; the line is \"" + SessionProbe.lua(session, "return vim.api.nvim_get_current_line()") + "\"");
            assertEquals(text, document.get(), "not into the file");
        } finally {
            input.direct();
            session.closeCommandWindowAsync();
            waitUntil("the command-line window closed", TIMEOUT_MS, () -> "".equals(
                    SessionProbe.lua(session, "return vim.fn.getcmdwintype()")));
        }
    }

    /**
     * macOS: a plug-in ends the insert in the command-line window while something is composed there. The
     * composition goes with it: its commit would be keys in Normal mode, and {@code dd} deleted a line.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void anInsertThatEndsInTheCommandLineWindowTakesItsCompositionAlong() {
        SessionProbe.lua(session, "vim.api.nvim_feedkeys('q:i', 'n', false)");
        waitUntil("an insert in the command-line window", TIMEOUT_MS, () -> ":i".equals(
                SessionProbe.lua(session, "return vim.fn.getcmdwintype() .. vim.fn.mode()")));
        try {
            settle();
            overWithTheCompositionIn(widget, "vim.cmd.stopinsert()");
            assertEquals(":n", SessionProbe.lua(session, "return vim.fn.getcmdwintype() .. vim.fn.mode()"), "the window stays open");
        } finally {
            input.direct();
            session.closeCommandWindowAsync();
            waitUntil("the command-line window closed", TIMEOUT_MS, () -> "".equals(
                    SessionProbe.lua(session, "return vim.fn.getcmdwintype()")));
        }
    }

    /** macOS: the same for a page's {@code :} line that Neovim closes. */
    @Test
    @EnabledOnOs(OS.MAC)
    void aPagesLineThatClosesTakesItsCompositionAlong() {
        onTheMessagesPage(page -> {
            input.type(":");
            expectCommandLine(":");
            overWithTheCompositionIn(page, "vim.api.nvim_input('<C-c>')");
            expectCommandLine("");
        });
    }

    /** A page editor ({@code :messages}) has the keyboard itself too: a line typed in it takes the commit once. */
    @Test
    void aPageEditorTakesTheCommit() {
        onTheMessagesPage(page -> {
            input.type(":");
            expectCommandLine(":");
            if (PlatformUtil.isMac()) {
                // Behind the :, on the page's last row, which ends at its bottom edge.
                aWordIsShownAndListedOver(page, () -> new Rectangle(page.cellX(1), page.getSize().y - page.cellHeight(),
                        page.metrics().cellWidth(1), page.cellHeight()));
                expectCommandLine(":");
            }
            input.japanese();
            input.type("ka");
            input.keep();
            expectCommandLine(":か");
            input.direct();
            input.press("Escape");
            expectCommandLine("");
            assertEquals(text, document.get(), "not into the file");
        });
    }

    // --- the steps -----------------------------------------------------------------------------

    /** Does {@code work} on the {@code :messages} page, which has the keyboard, and closes it. */
    private void onTheMessagesPage(Consumer<GridCanvas> work) {
        SessionProbe.lua(session, "vim.cmd.echomsg(\"'for the page'\") return 0");
        openCommandLine(widget, "messages");
        pressEnter(widget);
        NeovimPageEditor[] opened = new NeovimPageEditor[1];
        waitUntil("the messages page", TIMEOUT_MS, () -> {
            settle();
            return page().findEditor(new NeovimPageInput(PageKind.MESSAGES)) instanceof NeovimPageEditor found
                    && (opened[0] = found).canvasForTests().grid() != null;
        });
        try {
            requireKeyboardFocus(opened[0].canvasForTests(), TIMEOUT_MS);
            work.accept(opened[0].canvasForTests());
        } finally {
            input.direct();
            page().closeEditor(opened[0], false);
            settle();
            KeyboardHandBack.stopAllForTests();
        }
    }

    /**
     * か is composed in the window of Neovim's that has the keyboard, and {@code closing} (Lua) ends the line or
     * the insert it is for: it is drawn no more, and nothing of it is sent.
     */
    private void overWithTheCompositionIn(Canvas host, String closing) {
        IME ime = ((Canvas) widget.getDisplay().getFocusControl()).getIME();
        input.japanese();
        input.type("ka");
        Control[] box = new Control[1];
        waitUntil("か composed and drawn", TIMEOUT_MS, () -> {
            settle();
            box[0] = host.getChildren()[0];
            return "か".equals(ime.getText()) && !(box[0] instanceof GridCanvas) && box[0].getVisible();
        }, () -> "; composing \"" + ime.getText() + "\"");
        countKeysSent();
        SessionProbe.lua(session, closing);
        waitUntil("the composition over", TIMEOUT_MS, () -> {
            settle();
            return !box[0].getVisible() && ime.getCompositionOffset() == -1;
        });
        settle();
        assertEquals(0L, keysSent(), "nothing of the composition was sent");
        assertEquals(text, document.get());
    }

    /**
     * macOS, where the plug-in draws what is composed in a window of Neovim's that has the keyboard: きょう
     * (or the word macOS makes of it) stands at Neovim's cursor, over everything there, and the candidate list
     * opens under it. Dropped again, nothing of it stays.
     *
     * @param cursor Neovim's cell in {@code host}
     */
    private void aWordIsShownAndListedOver(Canvas host, Supplier<Rectangle> cursor) {
        input.japanese();
        input.type("kyou");
        Canvas[] box = new Canvas[1];
        waitUntil("the composing text at Neovim's cursor", TIMEOUT_MS, () -> {
            settle();
            return host.getChildren()[0] instanceof Canvas top && !(top instanceof GridCanvas) && top.getVisible()
                    && at(cursor.get()).equals(at((box[0] = top).getBounds()));
        }, () -> "; the cursor at " + cursor.get() + ", on top " + host.getChildren()[0].getBounds());
        input.press("space", "space");
        waitUntil("the candidate list under it", TIMEOUT_MS, () -> {
            settle();
            return input.listIsAt(box[0]);
        }, () -> "; " + input.describeList(box[0]));
        input.drop();
        waitUntil("the composing text gone, and its list", TIMEOUT_MS, () -> {
            settle();
            return !box[0].getVisible() && !input.listIsOpen(box[0]);
        });
        input.direct();
    }

    private static Point at(Rectangle bounds) {
        return new Point(bounds.x, bounds.y);
    }

    /** Puts Neovim's cursor, and with it the editor's caret, on a character of {@code word}, counted from 0. */
    private void cursorTo(String word, int character) {
        int offset = text.indexOf(word) + character;
        SessionProbe.lua(session, "vim.fn.search('" + word + "', 'cw') vim.cmd('normal! 0" + character + "l')");
        await("the caret on " + word, () -> widget.getCaretOffset() == offset);
    }

    /** From now on counts the kana Neovim gets as keys: one sent by mistake does nothing in Normal mode, so nothing else tells. */
    private void countKeysSent() {
        SessionProbe.lua(session, "vim.g.n4e_sent = 0 vim.on_key(function(key)"
                + " if key:byte() and key:byte() > 0x80 then vim.g.n4e_sent = vim.g.n4e_sent + 1 end end, "
                + "vim.api.nvim_create_namespace('n4e_sent'))");
    }

    /** How many came since {@link #countKeysSent}; counts no more. */
    private Object keysSent() {
        return SessionProbe.lua(session, "vim.on_key(nil, vim.api.nvim_create_namespace('n4e_sent')) return vim.g.n4e_sent");
    }

    /** Neovim puts {@code stamp} in place of the first line; scheduled, as a timer's work is. */
    private void stampFirstLine(String stamp) {
        SessionProbe.lua(session, "vim.schedule(function() vim.api.nvim_buf_set_lines(0, 0, 1, false, { '" + stamp + "' }) end)");
        await("the stamp " + stamp, () -> document.get().startsWith(stamp + "\n"));
    }

    private void expectNeovimText(String expected) {
        await("Neovim's text", () -> expected.equals(SessionProbe.lua(session,
                "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), '\\n') .. '\\n'")));
    }

    /** Types {@code r}: Neovim now waits for the character to put in place of the cursor's. */
    private void waitForACharacter() {
        input.type("r");
        await("Neovim waiting for r's character", session::isWaitingForArgument);
    }

    /** Clicks on the character at {@code offset} of the text. */
    private void clickAt(int offset) {
        Point place = widget.getLocationAtOffset(offset);
        input.click(widget.toDisplay(place.x + 1, place.y + widget.getLineHeight() / 2));
    }

    /** Another application takes the keyboard, then goes, and the editor has it back. */
    private void leaveForAnotherApplication() {
        Process other = input.startAnotherApplication();
        try {
            await("Eclipse without the keyboard", () -> widget.getDisplay().getActiveShell() == null);
        } finally {
            other.destroy();
        }
        requireKeyboardFocus(widget, TIMEOUT_MS);
    }

    /** Opens a line by typing it, with the input method on direct input: {@code :abc}. */
    private void openLine(String line) {
        input.type(line.substring(0, 1));
        expectCommandLine(line.substring(0, 1));
        if (line.length() > 1) {
            input.type(line.substring(1));
            expectCommandLine(line);
        }
    }

    /**
     * Types {@code keys} and waits until the input method shows them as {@code kana}, the document unchanged.
     * Answers what it shows, which on macOS may be a word already ({@link InputMethodDriver#shows}).
     */
    private String compose(String keys, String kana) {
        input.type(keys);
        await("the composition " + kana, () -> input.shows(kana, composition()) && composing());
        assertEquals(text, document.get());
        return composition();
    }

    /** Waits until the input method shows what was typed for {@code kana}; what it shows, as {@link #compose}. */
    private String shown(String what, String kana) {
        await(what, () -> input.shows(kana, composition()));
        return composition();
    }

    /** The same where Eclipse types: the input method composes into the text itself, at the caret. */
    private void composeInTheText(String keys, String kana) {
        composeInTheTextOf(text, keys, kana);
    }

    /** {@link #composeInTheText} in a document that reads {@code before} now. */
    private void composeInTheTextOf(String before, String keys, String kana) {
        int caret = widget.getCaretOffset();
        input.type(keys);
        await("the composition " + kana + " in the text", () -> composition().equals(kana));
        assertEquals(before.substring(0, caret) + kana + before.substring(caret), document.get());
    }

    /**
     * {@code xy} typed into beta, Japanese on, and a {@code Ctrl-W} Neovim does not get before the test counts the
     * latch down: what is composed until then comes before its answer, on a machine of any speed. Until then no
     * {@code await} or {@code expectText}, which wait for Neovim: {@link #composedMeanwhile}.
     */
    private CountDownLatch ctrlWHeldBackWhileTypingXy() {
        cursorTo("beta", 2);
        input.type("i");
        await("Eclipse typing", session::isEclipseTypingReady);
        input.type("xy");
        expectText("alpha\nbexyta\ngamma\n");
        input.japanese();
        CountDownLatch busy = keepNeovimBusy();
        EditorAttachManager.getInstance().activeControllerForTests().sendKey("<C-w>");
        return busy;
    }

    /** Types {@code keys} while Neovim is busy, until {@code kana} is composed, over the text and not in it. */
    private void composedMeanwhile(String keys, String kana) {
        input.type(keys);
        waitUntil(kana + " composed while Neovim is busy", TIMEOUT_MS, () -> composition().equals(kana) && composing());
        assertEquals("alpha\nbexyta\ngamma\n", document.get());
    }

    /**
     * Converts the composition {@code kana} and opens the candidate list: Space, and once the word
     * is converted a second Space. Both at once would race the input method: the Microsoft IME shows
     * its suggestions as a list before any Space, so the list could be found, and the chosen word
     * read, before the second Space was handled; it then moved the choice on.
     */
    private void openTheList(String kana, String what) {
        input.press("space");
        await("the word converted", () -> converted(kana));
        input.press("space");
        await(what, this::listIsAtTheComposition);
    }

    /**
     * The candidate chosen in the open list, the next one if it is {@code kana} itself, which the list
     * offers too: a converted word shows more, and the input method learns what is committed. After
     * a committed きょう its first conversion of {@code kyou} would be きょう, in every later test. Nor one with
     * ASCII in it: macOS offers today's date for きょう, and in Normal mode the {@code /} of 12/29 is a search.
     */
    private String anotherWordThan(String kana) {
        for (int i = 0; i < 9 && (composition().equals(kana) || composition().chars().anyMatch(c -> c < 0x80)); i++) {
            String before = composition();
            input.press("space");
            await("another candidate than " + before, () -> !composition().isEmpty() && !composition().equals(before));
        }
        return composition();
    }

    /**
     * The text being composed, as SWT got it from the input method; {@code ""} when there is none. Whether there
     * is one, SWT says with the place it holds: on Windows its {@code IME} keeps the text of a composition that
     * the input method ended without emptying it first, as the Microsoft IME does when told to drop one.
     */
    private String composition() {
        IME ime = widget.getIME();
        return ime == null || ime.getCompositionOffset() == -1 ? "" : ime.getText();
    }

    /**
     * SWT's underline, on Windows, for the clause being converted ({@code TF_ATTR_TARGET_CONVERTED}):
     * {@code IME.UNDERLINE_IME_THICK}, which SWT does not make public.
     */
    private static final int UNDERLINE_IME_THICK = 3 << 16;

    /**
     * Whether {@code kana} was converted: the text is another word now, or, where the input method
     * offers {@code kana} itself first, its clause is marked as converted. The Microsoft IME learns
     * across runs (Windows has no session of its own for the tests): once it has kept きょう, the
     * first conversion of {@code kyou} is きょう, only underlined thick.
     */
    private boolean converted(String kana) {
        if (composition().isEmpty()) {
            return false;
        }
        if (!composition().equals(kana)) {
            return true;
        }
        for (org.eclipse.swt.graphics.TextStyle style : widget.getIME().getStyles()) {
            if (style != null && style.underline && style.underlineStyle == UNDERLINE_IME_THICK) {
                return true;
            }
        }
        return input.converted(kana, box());
    }

    /** Whether the composing text is drawn at the cursor. */
    private boolean composing() {
        Canvas box = box();
        return box != null && box.getVisible();
    }

    /** For a failure's message, also while Neovim is detached. */
    private String drawn() {
        return EditorAttachManager.getInstance().activeControllerForTests() == null ? "Neovim detached"
                : composing() ? "drawn at " + box().toDisplay(0, 0) : "not drawn";
    }

    /** The candidate list, for a failure's message. */
    private String list() {
        return EditorAttachManager.getInstance().activeControllerForTests() == null || box() == null ? "-" : input.describeList(box());
    }

    private Canvas box() {
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        assertNotNull(controller, "Neovim attached to the editor");
        return controller.lineInputForTests().boxForTests();
    }

    /**
     * Whether the candidate list is open at the composing text ({@link InputMethodDriver#listIsAt}).
     * That the composing text is itself at Neovim's cursor is checked in {@code FloatingWindowsTest}
     * (the cursor's cell).
     */
    private boolean listIsAtTheComposition() {
        return composing() && input.listIsAt(box());
    }

    /**
     * As {@link #listIsAtTheComposition}, and the caret there too: IBus moves an open list only with the
     * next key, so the list alone would hide a caret that went back to the text; other input methods
     * follow the caret at once.
     */
    private boolean caretAndListAreAtTheComposition() {
        return listIsAtTheComposition() && widget.getCaret().getLocation().equals(box().getLocation());
    }

    private void await(String what, BooleanSupplier condition) {
        waitUntil(what, TIMEOUT_MS, () -> {
            settle();
            return condition.getAsBoolean();
        }, () -> "; composition \"" + composition() + "\", " + drawn()
                + ", list " + list() + ", line \"" + commandLine() + "\"");
    }
}
