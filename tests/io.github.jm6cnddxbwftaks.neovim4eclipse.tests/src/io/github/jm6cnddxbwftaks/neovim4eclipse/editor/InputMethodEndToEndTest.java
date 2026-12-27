// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.requireKeyboardFocus;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;

/**
 * Japanese typed through a real input method, on Neovim's {@code :} line, in a plug-in's float and in
 * Normal mode in the text: real keys, a real candidate list, a real Neovim. {@code LineInputMethodTest} sends the same
 * widget events of its own making; only an input method shows which events come, in which order,
 * and where the list opens.
 *
 * <p><b>Words used here.</b> While you type {@code kyou}, the input method shows きょう underlined and
 * keeps it to itself: the <em>composition</em>. Space <em>converts</em> it (今日); a second Space opens
 * the <em>candidate list</em>, a window of the input method's own. Enter <em>commits</em>: only now
 * does the program get the text.
 *
 * <p><b>Where it runs.</b> Only on Linux and only inside {@code releng/input-method-session.sh},
 * which starts IBus with the Japanese input method Anthy on a screen of its own; hence the tag
 * {@code inputMethod}, which {@code -Pui} and {@code -PbeforePush} leave out and {@code LikeCi} runs in a
 * Maven run of its own (CONTRIBUTING.md, "The input method tests"). Outside that session the class
 * fails at once: the keys below go to whatever window has the keyboard.
 *
 * <p><b>How a key is sent.</b> By {@code xdotool}, which gives it to the X server as a keyboard
 * would. {@link RealInput}'s keys start in SWT, behind the input method, which would never see them.
 *
 * <p>These tests are the Linux side of the cards {@code ime-quick}, {@code ime-compose} and {@code
 * ime-keys} (docs/MANUAL_CHECKS.md); macOS and Windows have input methods of their own.
 */
@Tag("inputMethod")
class InputMethodEndToEndTest extends EndToEndTestBase {

    /** IBus's names for the Japanese input method and for plain keys (what a person calls "direct input"). */
    private static final String JAPANESE = "anthy";
    private static final String DIRECT = "xkb:us::eng";

    /** Another application: a window with the keyboard, in a process of its own. */
    private static final String OTHER_TITLE = "Another application";
    private static final String OTHER_APPLICATION = """
            import gi
            gi.require_version('Gtk', '3.0')
            from gi.repository import Gtk
            window = Gtk.Window(title='%s')
            window.show()
            Gtk.main()
            """.formatted(OTHER_TITLE);

    /** The document as the test found it: no key typed on the line or in the float may reach it. */
    private String text;

    @BeforeAll
    static void onlyInTheSession() {
        assertEquals("1", System.getenv("N4E_INPUT_METHOD_SESSION"), "these tests press real keys, so they run only"
                + " in a session of their own: releng/input-method-session.sh ./mvnw verify -PinputMethod"
                + " -pl '!tests/unit,!tests/text,!tests/swt' -Dnvim.path=...");
    }

    @BeforeEach
    void focusTheText() {
        text = document.get();
        requireKeyboardFocus(widget, TIMEOUT_MS);
        inputMethod(DIRECT);
    }

    /** Whatever a failed test left open is closed, so that the next one does not fail for it. */
    @AfterEach
    void closeTheLine() {
        output("ibus", "engine", DIRECT); // not waited for: the rest runs also when it did not switch
        for (int i = 0; i < 5 && (composing() || !commandLine().isEmpty() || session.isWaitingForArgument()); i++) {
            press("Escape");
            settle();
        }
        SessionProbe.lua(session, "vim.cmd.stopinsert() pcall(vim.api.nvim_win_close, vim.g.n4e_float or -1, true) vim.g.n4e_float = nil");
        settle();
    }

    /** The whole way of a word: composed, converted, kept with an Enter that does not run the line, run. */
    @Test
    void aWordIsComposedConvertedAndCommittedOnce() {
        openLine(":echo \"");
        inputMethod(JAPANESE);
        compose("kyou", "きょう");
        expectCommandLine(":echo \""); // Neovim has none of it yet
        press("space");
        await("the word converted", () -> !composition().isEmpty() && !composition().equals("きょう"));
        press("space");
        await("the candidate list at the line's cursor", this::listIsAtTheComposition);
        String chosen = anotherWordThan("きょう");
        press("Return");
        expectCommandLine(":echo \"" + chosen);
        await("the composition over", () -> !composing());

        inputMethod(DIRECT);
        typeKeys("\"");
        expectCommandLine(":echo \"" + chosen + "\""); // once, and the Enter before did not run the line
        press("Return");
        expectCommandLine("");
        expectShown(chosen);
        assertEquals(text, document.get());
    }

    /** Kana kept as they are: each once, with no Latin letter of the keys that made them. */
    @Test
    void kanaAreCommittedWithoutTheirKeys() {
        openLine(":");
        inputMethod(JAPANESE);
        compose("konnnichiha", "こんにちは"); // nn is ん, then ni
        press("Return");
        expectCommandLine(":こんにちは");
        inputMethod(DIRECT);
        press("Escape");
        expectCommandLine("");
        assertEquals(text, document.get());
    }

    /** Esc belongs to the input method while it composes; only the next one is Neovim's. */
    @Test
    void escDropsTheCompositionAndKeepsTheLine() {
        openLine(":abc");
        inputMethod(JAPANESE);
        compose("ka", "か");
        press("Escape");
        await("the composition dropped", () -> !composing());
        expectCommandLine(":abc");
        inputMethod(DIRECT);
        press("Escape");
        expectCommandLine("");
        assertEquals(text, document.get());
    }

    /** A plug-in's prompt in a float: the composition and the list are at its cursor, the text goes there. */
    @Test
    void aFloatsPromptTakesTheWord() {
        SessionProbe.lua(session, FloatingWindowsEndToEndTest.OPEN_PROMPT);
        await("the prompt with the cursor", () -> widget.getCaret() == null);
        inputMethod(JAPANESE);
        compose("kyou", "きょう");
        press("space", "space");
        await("the candidate list at the prompt's cursor", this::listIsAtTheComposition);
        String chosen = anotherWordThan("きょう");
        press("Return");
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
        inputMethod(JAPANESE);
        compose("kyou", "きょう");
        press("space", "space");
        await("the candidate list at the line's cursor", this::listIsAtTheComposition);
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
     * run, for when you come back.
     */
    @Test
    void anotherApplicationEndsTheCompositionNotTheLine() throws IOException {
        openLine(":abc");
        inputMethod(JAPANESE);
        compose("ka", "か");
        toAnotherApplicationAndBack();
        await("the composition over", () -> !composing());
        inputMethod(DIRECT);
        typeKeys("d");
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
        inputMethod(JAPANESE);
        compose("ka", "か");
        press("space", "space");
        await("the candidate list", this::listIsAtTheComposition);
        clickAt(document.get().indexOf("gamma") + 2);
        expectCommandLine("");
        await("the composition over and its list closed", () -> !composing() && candidateList() == null);
        await("the cursor at the click", () -> cursorLine() == 3);
        inputMethod(DIRECT);
        openLine(":");
        typeKeys("x");
        expectCommandLine(":x"); // a か kept somewhere would come before the x
        assertEquals(text, document.get());
    }

    /** Eclipse's Paste goes to the line after a committed word, with the input method still on. */
    @Test
    void pasteFollowsACommittedWord() {
        SystemClipboard.INSTANCE.copy(ClipboardPort.Selection.CLIPBOARD, "src");
        openLine(":");
        inputMethod(JAPANESE);
        compose("kaka", "かか");
        press("Return");
        expectCommandLine(":かか");
        press("shift+Insert");
        expectCommandLine(":かかsrc");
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
        inputMethod(JAPANESE);
        compose("kyou", "きょう");
        assertEquals(widget.getLocationAtOffset(widget.getCaretOffset()), box().getLocation(), "drawn at the cursor");
        press("space", "space");
        await("the candidate list at the cursor", this::listIsAtTheComposition);
        anotherWordThan("きょう");
        assertEquals(text, document.get(), "nor does converting change the text");
        press("Return");
        await("the composition over", () -> !composing());
        assertEquals(text, document.get());
        assertFalse(editor.isDirty(), "not marked changed");

        inputMethod(DIRECT);
        typeKeys("ux");
        expectText("alpha\nbea\ngamma\n");
        assertEquals(1L, SessionProbe.lua(session, "return vim.fn.undotree().seq_last"), "the x alone is an undo step");
    }

    /** After {@code r} the committed character is the one it waits for: one change, which {@code u} takes back. */
    @Test
    void aCommittedCharacterIsTheOneRWaitsFor() {
        cursorTo("beta", 2);
        waitForACharacter();
        inputMethod(JAPANESE);
        compose("ka", "か");
        press("Return");
        expectText("alpha\nbeかa\ngamma\n");
        inputMethod(DIRECT);
        typeKeys("u");
        expectText(text);
    }

    /** Another application takes the keyboard while {@code r} waits: nothing is sent, and {@code r} waits on. */
    @Test
    void anotherApplicationEndsTheCompositionNotTheWait() throws IOException {
        cursorTo("beta", 2);
        waitForACharacter();
        inputMethod(JAPANESE);
        compose("ka", "か");
        toAnotherApplicationAndBack();
        await("the composition over", () -> !composing());
        assertEquals(text, document.get());
        inputMethod(DIRECT);
        typeKeys("x");
        expectText("alpha\nbexa\ngamma\n");
    }

    /** A click in the text drops the composition and moves the cursor; the next key is a command there. */
    @Test
    void aClickInNormalModeDropsTheComposition() {
        cursorTo("beta", 2);
        inputMethod(JAPANESE);
        compose("ka", "か");
        press("space", "space");
        await("the candidate list", this::listIsAtTheComposition);
        // Counted, since a character sent by mistake does nothing in Normal mode, so nothing else tells.
        SessionProbe.lua(session, "vim.g.n4e_sent = 0 vim.on_key(function(key)"
                + " if key:byte() and key:byte() > 0x80 then vim.g.n4e_sent = vim.g.n4e_sent + 1 end end, "
                + "vim.api.nvim_create_namespace('n4e_sent'))");
        clickAt(document.get().indexOf("alpha") + 2);
        await("the composition over and its list closed", () -> !composing() && candidateList() == null);
        await("the cursor at the click", () -> cursorLine() == 1);
        inputMethod(DIRECT);
        typeKeys("x");
        expectText("alha\nbeta\ngamma\n");
        assertEquals(0L, SessionProbe.lua(session, "vim.on_key(nil, vim.api.nvim_create_namespace('n4e_sent'))"
                + " return vim.g.n4e_sent"), "nothing of the composition was sent");
    }

    /**
     * Eclipse mode, switched on while something is composed (the tool bar's button takes no focus): the
     * keys are Eclipse's from now on, and the composition does not follow them into the text. Its
     * events say "replace the document's start", so いま typed next would stand there.
     */
    @Test
    void switchingToEclipseModeDropsTheComposition() {
        cursorTo("beta", 2);
        inputMethod(JAPANESE);
        compose("ka", "か");
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        controller.setNeovimModeActive(false);
        try {
            await("the composition over", () -> !composing());
            typeKeys("ima");
            await("Eclipse's own composition", () -> composition().equals("いま"));
            press("Return");
            expectText("alpha\nbeいまta\ngamma\n");
        } finally {
            inputMethod(DIRECT);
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
        inputMethod(JAPANESE);
        compose("ka", "か");
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        controller.setNeovimModeActive(false);
        try {
            await("the composition over", () -> !composing());
            inputMethod(DIRECT);
            typeKeys("xy");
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
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        controller.setNeovimModeActive(false);
        try {
            inputMethod(JAPANESE);
            composeInTheText("ka", "か");
            controller.setNeovimModeActive(true);
            assertEquals(text, document.get(), "at once, whenever the input method answers");
            compose("ki", "き"); // Neovim's: a new one, not かき
            press("Escape");
            await("the composition dropped", () -> !composing());
            inputMethod(DIRECT);
            typeKeys("x");
            expectText("alpha\nbea\ngamma\n"); // at the place the composition had, in Neovim as here
        } finally {
            inputMethod(DIRECT);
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
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        try {
            for (String between : List.of("", "kiku")) {
                cursorTo("beta", 2);
                controller.setNeovimModeActive(false);
                inputMethod(JAPANESE);
                composeInTheText("ka", "か");
                controller.setNeovimModeActive(true);
                if (!between.isEmpty()) {
                    typeKeys(between);
                    await("composed for Neovim", () -> composition().equals("きく"));
                }
                controller.setNeovimModeActive(false);
                typeKeys("ke");
                await("Eclipse's new composition", () -> composition().equals("け"));
                press("Return");
                expectText("alpha\nbeけta\ngamma\n");
                press("BackSpace");
                expectText(text);
                inputMethod(DIRECT);
                controller.setNeovimModeActive(true);
            }
        } finally {
            inputMethod(DIRECT);
            controller.setNeovimModeActive(true);
        }
    }

    /** Neovim ends an insert Eclipse types while something is composed there (a plug-in's timer): the same. */
    @Test
    void anInsertNeovimEndsTakesTheCompositionOut() {
        cursorTo("beta", 2);
        typeKeys("i");
        await("the insert", () -> "i".equals(session.getMode()));
        inputMethod(JAPANESE);
        composeInTheText("ka", "か");
        SessionProbe.lua(session, "vim.cmd.stopinsert()");
        expectText(text);
        typeKeys("ki");
        await("a composition of Neovim's", () -> composing() && composition().equals("き"));
        press("Return"); // き is no command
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
        typeKeys("i");
        await("the insert", () -> "i".equals(session.getMode()));
        inputMethod(JAPANESE);
        composeInTheText("ka", "か");
        stampFirstLine("one");
        typeKeys("ki");
        await("it goes on", () -> composition().equals("かき"));
        assertEquals("one\n書いかきたか、と\ngamma\n", document.get());
        press("BackSpace");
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
        inputMethod(JAPANESE);
        compose("ka", "か");
        openOtherFile();
        page().activate(editor);
        waitForAttach(editor, "test.txt again");
        requireKeyboardFocus(widget, TIMEOUT_MS);
        inputMethod(DIRECT);
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        controller.setNeovimModeActive(false);
        try {
            widget.setCaretOffset(text.indexOf("beta") + 2);
            typeKeys("xy");
            expectText("alpha\nbexyta\ngamma\n");
        } finally {
            controller.setNeovimModeActive(true);
        }
    }

    /** Neovim is detached from the editor while something is composed for it: the text stays, and so does its start. */
    @Test
    void detachingWhileComposingKeepsTheText() throws Exception {
        cursorTo("beta", 2);
        inputMethod(JAPANESE);
        compose("ka", "か");
        EditorAttachManager.getInstance().detach();
        try {
            await("the input method's answer", () -> composition().isEmpty());
            assertEquals(text, document.get());
            inputMethod(DIRECT);
            typeKeys("xy");
            expectText("alpha\nbexyta\ngamma\n");
        } finally {
            EditorAttachManager.getInstance().attach(editor, true);
            waitForAttach(editor, "test.txt attached again");
        }
    }

    /** The command-line window ({@code q:}) has the keyboard itself: a commit reaches it as typed keys. */
    @Test
    void theCommandLineWindowTakesTheCommit() {
        SessionProbe.lua(session, "vim.api.nvim_feedkeys('q:i', 'n', false)");
        waitUntil("an insert in the command-line window", TIMEOUT_MS, () -> ":i".equals(
                SessionProbe.lua(session, "return vim.fn.getcmdwintype() .. vim.fn.mode()")));
        try {
            inputMethod(JAPANESE);
            typeKeys("ka"); // composed out of the editor's sight: the window has the keyboard
            press("Return");
            waitUntil("か typed there", TIMEOUT_MS, () -> "か".equals(
                    SessionProbe.lua(session, "return vim.api.nvim_get_current_line()")));
            assertEquals(text, document.get(), "not into the file");
        } finally {
            inputMethod(DIRECT);
            session.closeCommandWindowAsync();
            waitUntil("the command-line window closed", TIMEOUT_MS, () -> "".equals(
                    SessionProbe.lua(session, "return vim.fn.getcmdwintype()")));
        }
    }

    // --- the keyboard and the input method -----------------------------------------------------

    /** Puts Neovim's cursor, and with it the editor's caret, on a character of {@code word}, counted from 0. */
    private void cursorTo(String word, int character) {
        int offset = text.indexOf(word) + character;
        SessionProbe.lua(session, "vim.fn.search('" + word + "', 'cw') vim.cmd('normal! 0" + character + "l')");
        await("the caret on " + word, () -> widget.getCaretOffset() == offset);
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
        typeKeys("r");
        await("Neovim waiting for r's character", session::isWaitingForArgument);
    }

    /** Clicks on the character at {@code offset} of the text. */
    private void clickAt(int offset) {
        Point place = widget.getLocationAtOffset(offset);
        Point at = widget.toDisplay(place.x + 1, place.y + widget.getLineHeight() / 2);
        run("xdotool", "mousemove", String.valueOf(at.x), String.valueOf(at.y), "click", "1");
    }

    /** Another application's window comes to the front with the keyboard, then the editor again. */
    private void toAnotherApplicationAndBack() throws IOException {
        Process other = new ProcessBuilder("python3", "-I", "-c", OTHER_APPLICATION)
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            List<String> windows = new ArrayList<>();
            await("the other application's window", () -> {
                windows.clear();
                windows.addAll(windowsNamed(OTHER_TITLE));
                return !windows.isEmpty();
            });
            run("xdotool", "windowactivate", windows.get(0));
            await("Eclipse without the keyboard", () -> widget.getDisplay().getActiveShell() == null);
        } finally {
            other.destroy();
        }
        requireKeyboardFocus(widget, TIMEOUT_MS);
    }

    /** Opens a line by typing it, with the input method on direct input: {@code :abc}. */
    private void openLine(String line) {
        typeKeys(line.substring(0, 1));
        expectCommandLine(line.substring(0, 1));
        if (line.length() > 1) {
            typeKeys(line.substring(1));
            expectCommandLine(line);
        }
    }

    /** Types {@code keys} and waits until the input method shows them as {@code kana}, the document unchanged. */
    private void compose(String keys, String kana) {
        typeKeys(keys);
        await("the composition " + kana, () -> composition().equals(kana) && composing());
        assertEquals(text, document.get());
    }

    /** The same where Eclipse types: the input method composes into the text itself, at the caret. */
    private void composeInTheText(String keys, String kana) {
        int caret = widget.getCaretOffset();
        typeKeys(keys);
        await("the composition " + kana + " in the text", () -> composition().equals(kana));
        assertEquals(text.substring(0, caret) + kana + text.substring(caret), document.get());
    }

    /**
     * The candidate chosen in the open list, the next one if it is {@code kana} itself, which the list
     * offers too: a converted word shows more, and Anthy learns what is committed. After a committed
     * きょう its first conversion of {@code kyou} would be きょう, in every later test of the session.
     */
    private String anotherWordThan(String kana) {
        if (composition().equals(kana)) {
            press("space");
            await("another candidate than " + kana, () -> !composition().isEmpty() && !composition().equals(kana));
        }
        return composition();
    }

    /** Switches the input method, as its key or menu does. */
    private void inputMethod(String engine) {
        // The status says nothing: ibus ends with 1 also when it did switch. So ask what is on.
        output("ibus", "engine", engine);
        await("the input method " + engine, () -> output("ibus", "engine").equals(engine));
    }

    /** Presses each key by its X name, such as {@code Return} or {@code shift+Insert}. */
    private void press(String... keys) {
        List<String> command = new ArrayList<>(List.of("xdotool", "key"));
        command.addAll(List.of(keys));
        run(command.toArray(String[]::new));
    }

    /** Presses the keys of {@code characters}, Shift where one needs it ({@code ":"}). */
    private void typeKeys(String characters) {
        run("xdotool", "type", "--", characters);
    }

    /** The text being composed, as SWT got it from the input method; {@code ""} when there is none. */
    private String composition() {
        return widget.getIME() == null ? "" : widget.getIME().getText();
    }

    /** Whether the composing text is drawn at the cursor. */
    private boolean composing() {
        Canvas box = box();
        return box != null && box.getVisible();
    }

    /** For a failure's message, also while Neovim is detached. */
    private String drawn() {
        return EditorAttachManager.getInstance().getActiveController() == null ? "Neovim detached"
                : composing() ? "drawn at " + box().toDisplay(0, 0) : "not drawn";
    }

    private Canvas box() {
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        assertNotNull(controller, "Neovim attached to the editor");
        return controller.lineInputForTests().boxForTests();
    }

    /**
     * Whether the candidate list is open right under the composing text, or right over it where the
     * screen has no room below. IBus places the list by the caret SWT reports, so this is the check
     * that the caret stood at the line's cursor and not in the text. That the composing text is itself
     * at Neovim's cursor is checked in {@code FloatingWindowsTest} (the cursor's cell).
     */
    private boolean listIsAtTheComposition() {
        if (!composing()) {
            return false;
        }
        Rectangle list = candidateList();
        if (list == null) {
            return false;
        }
        Canvas box = box();
        Point at = box.toDisplay(0, 0);
        int row = box.getSize().y; // the tolerance: less than one row of text either way
        boolean beside = Math.abs(list.x - at.x) < row;
        boolean under = Math.abs(list.y - (at.y + row)) < row;
        boolean over = Math.abs(list.y + list.height - at.y) < row;
        return beside && (under || over);
    }

    /**
     * As {@link #listIsAtTheComposition}, and the caret there too: IBus moves an open list only with the
     * next key, so the list alone would hide a caret that went back to the text; other input methods
     * follow the caret at once.
     */
    private boolean caretAndListAreAtTheComposition() {
        return listIsAtTheComposition() && widget.getCaret().getLocation().equals(box().getLocation());
    }

    /** The candidate list's window on the screen, or {@code null} when none is shown. */
    private Rectangle candidateList() {
        for (String window : windowsNamed("^ibus-ui-gtk3$")) {
            Matcher size = Pattern.compile("X=(-?\\d+)\\s+Y=(-?\\d+)\\s+WIDTH=(\\d+)\\s+HEIGHT=(\\d+)")
                    .matcher(output("xdotool", "getwindowgeometry", "--shell", window));
            if (size.find()) {
                return new Rectangle(Integer.parseInt(size.group(1)), Integer.parseInt(size.group(2)),
                        Integer.parseInt(size.group(3)), Integer.parseInt(size.group(4)));
            }
        }
        return null;
    }

    /** The ids of the visible windows whose title matches {@code pattern}, a regular expression. */
    private static List<String> windowsNamed(String pattern) {
        return output("xdotool", "search", "--onlyvisible", "--name", pattern).lines().filter(l -> l.matches("\\d+")).toList();
    }

    // --- waiting and running programs ----------------------------------------------------------

    private void await(String what, BooleanSupplier condition) {
        waitUntil(what, TIMEOUT_MS, () -> {
            settle();
            return condition.getAsBoolean();
        }, () -> "; composition \"" + composition() + "\", " + drawn()
                + ", list " + candidateList() + ", line \"" + commandLine() + "\"");
    }

    /** Runs a program that must succeed and say nothing. */
    private static void run(String... command) {
        Result result = result(command);
        assertTrue(result.status == 0 && result.output.isEmpty(), String.join(" ", command) + ": " + result);
    }

    private static String output(String... command) {
        return result(command).output;
    }

    private record Result(int status, String output) {
    }

    /**
     * Runs a program to its end with the event loop running: a key press reaches the input method
     * and comes back through GTK's loop. The output of these programs is a few lines, so it waits
     * in the pipe until then.
     */
    private static Result result(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!UiTestSupport.waitUntilOrGiveUp(TIMEOUT_MS, () -> !process.isAlive())) {
                process.destroyForcibly();
                return fail("did not end: " + String.join(" ", command));
            }
            return new Result(process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip());
        } catch (IOException e) {
            return fail("could not run " + command[0], e);
        }
    }
}
