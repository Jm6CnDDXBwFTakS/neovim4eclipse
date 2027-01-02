// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.ui.editors.text.EditorsUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditorPreferenceConstants;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * Neovim's {@code 'number'} and {@code 'relativenumber'} beside the text of real editors
 * (docs/ARCHITECTURE.md, "Neovim's line numbers"): the column follows the options, the cursor and the
 * mode, and leaves Eclipse's own numbers alone. What stands beside a line and which editor has a
 * column are {@code LineNumbersTest} and {@code LineNumberColumnsTest}.
 */
class LineNumbersEndToEndTest extends EndToEndTestBase {

    private static final String ECLIPSE_NUMBERS = AbstractDecoratedTextEditorPreferenceConstants.EDITOR_LINE_NUMBER_RULER;
    private static final String NONE = "no column";

    private static IPreferenceStore preferences() {
        return EditorsUI.getPreferenceStore();
    }

    private boolean eclipseNumbersBefore;

    /** Off, as in Eclipse without its IDE packages; a test that wants them on says so. */
    @BeforeEach
    void withoutEclipsesNumbers() {
        eclipseNumbersBefore = preferences().getBoolean(ECLIPSE_NUMBERS);
        preferences().setValue(ECLIPSE_NUMBERS, false);
    }

    @AfterEach
    void restore() {
        preferences().setValue(ECLIPSE_NUMBERS, eclipseNumbersBefore);
        UiTestSupport.escape(widget);
        // Every window's own value and the global one: the next test's editors start without numbers.
        SessionProbe.lua(session, "for _, w in ipairs(vim.api.nvim_list_wins()) do vim.wo[w].number = false; "
                + "vim.wo[w].relativenumber = false end vim.go.number = false vim.go.relativenumber = false return 0");
    }

    /** What stands beside the first lines of {@code text}, or {@link #NONE}. */
    private static String numbers(StyledText text, int lines) {
        LineNumberColumn column = NeovimEditorController.lineNumberColumnForTests(text);
        return column == null ? NONE : IntStream.range(0, lines).mapToObj(column::labelAt).collect(Collectors.joining(" "));
    }

    private void expectNumbers(StyledText text, String expected) {
        int lines = expected.equals(NONE) ? 0 : expected.split(" ").length;
        waitUntil("the numbers " + expected, TIMEOUT_MS, () -> expected.equals(numbers(text, lines)),
                () -> "; they are " + numbers(text, lines));
    }

    private void tenLines() {
        document.set(IntStream.rangeClosed(1, 10).mapToObj(n -> "line " + n).collect(Collectors.joining("\n")));
        settle();
    }

    @Test
    void theColumnFollowsTheOptionsAndTheCursor() {
        tenLines();
        expectNumbers(widget, NONE);
        typeSlowly(":set number\r");
        expectNumbers(widget, "1 2 3 4 5");
        typeSlowly("3G");
        typeSlowly(":set relativenumber\r");
        expectNumbers(widget, "2 1 3 1 2");
        typeSlowly("j");
        expectNumbers(widget, "3 2 1 4 1");
        typeSlowly(":set nonumber\r");
        expectNumbers(widget, "3 2 1 0 1");
        typeSlowly("ione\rtwo"); // Eclipse types it: Neovim's own cursor is still on line 4
        expectNumbers(widget, "4 3 2 1 0 1");
        UiTestSupport.escape(widget);
        typeSlowly(":set norelativenumber\r");
        expectNumbers(widget, NONE);
    }

    /** In Visual mode too, where Eclipse's caret stands at an end of the selection, not on Neovim's cursor. */
    @Test
    void theDistancesInVisualModeCountFromNeovimsCursor() {
        document.set("one\ntwo\nthree\nfour\n\nsix\n\n"); // lines 5 and 7 are empty
        settle();
        typeSlowly(":set relativenumber\r");
        for (String keys : List.of("3GVj", "4GVk", "3Gvj", "3Gvj$", "4Gvk", "3Gvjo", "3G\u0016jl", "4G\u0016kl", "3Gv$", "3GV",
                "4GVj", "3GV2j", "5GV", "5Gv", "4Gvj", "6GVj", "6GVk", "7GV", "6Gv$")) {
            expectDistancesFromTheCursorAfter(keys);
        }
        SessionProbe.lua(session, "vim.o.selection = 'exclusive' return 0"); // the end is before the cursor then
        try {
            for (String keys : List.of("3Gvj0", "4Gvj", "3Gvj$", "4Gvk", "3GVj")) {
                expectDistancesFromTheCursorAfter(keys);
            }
        } finally {
            SessionProbe.lua(session, "vim.o.selection = 'inclusive' return 0");
        }
    }

    /**
     * Eclipse's Move Lines on a visual selection takes Neovim's along ({@code CursorPort.followSelection}),
     * its cursor too: the distances count from where it is now, and not from the line it was on.
     */
    @Test
    void theDistancesFollowASelectionEclipseMoves() throws Exception {
        tenLines();
        typeSlowly(":set relativenumber\r");
        moveAndExpect("5GV", "moveLineDown", 6);
        // Eclipse puts its caret at the start of the lines it moved, and so Neovim's cursor: 4 here, not 5.
        moveAndExpect("5GVj", "moveLineUp", 4);
        moveAndExpect("5GVk", "moveLineUp", 3);
        moveAndExpect("5GVk", "moveLineDown", 5);
    }

    private void moveAndExpect(String keys, String command, int cursorLine) throws Exception {
        typeSlowly(keys);
        settle();
        runCommand("org.eclipse.ui.edit.text." + command);
        waitUntil(keys + " " + command + ": Neovim's cursor on line " + cursorLine, TIMEOUT_MS,
                () -> SessionProbe.lua(session, "return vim.fn.line('.')") instanceof Number line && line.intValue() == cursorLine);
        expectNumbers(widget, IntStream.rangeClosed(1, 8).mapToObj(line -> String.valueOf(Math.abs(line - cursorLine)))
                .collect(Collectors.joining(" ")));
        UiTestSupport.escape(widget);
        settle();
    }

    private void expectDistancesFromTheCursorAfter(String keys) {
        typeSlowly(keys);
        int cursor = ((Number) SessionProbe.lua(session, "return vim.fn.line('.')")).intValue();
        expectNumbers(widget, IntStream.rangeClosed(1, 7).mapToObj(line -> String.valueOf(Math.abs(line - cursor)))
                .collect(Collectors.joining(" ")));
        UiTestSupport.escape(widget);
        settle();
    }

    /** A config many use: distances in Normal mode, plain numbers while typing. Its autocommands fire no OptionSet. */
    @Test
    void anAutocommandThatTogglesTheDistances() {
        tenLines();
        typeSlowly(":set number relativenumber\r");
        SessionProbe.lua(session, "local g = vim.api.nvim_create_augroup('NumberToggle', {}) "
                + "vim.api.nvim_create_autocmd('InsertEnter', { group = g, command = 'set norelativenumber' }) "
                + "vim.api.nvim_create_autocmd('InsertLeave', { group = g, command = 'set relativenumber' }) return 0");
        try {
            typeSlowly("2G");
            expectNumbers(widget, "1 2 1 2");
            typeSlowly("i");
            expectNumbers(widget, "1 2 3 4");
            UiTestSupport.escape(widget);
            expectNumbers(widget, "1 2 1 2");
        } finally {
            SessionProbe.lua(session, "vim.api.nvim_del_augroup_by_name('NumberToggle') return 0");
        }
    }

    /** Neovim's window has as many columns for text as the editor: lines wrap and scroll at the same place. */
    @Test
    void neovimsTextIsAsWideAsTheEditors() {
        typeSlowly(":set number numberwidth=8\r");
        expectNumbers(widget, "1 2 3");
        waitUntil("the widths to agree", TIMEOUT_MS, () -> editorColumns() == neovimColumns(),
                () -> "; the editor " + editorColumns() + ", Neovim " + neovimColumns());
    }

    private int editorColumns() {
        return ViewportFollower.cells(widget, ViewportFollower.cellAdvance(widget))[0];
    }

    private int neovimColumns() {
        return ((Number) SessionProbe.lua(session, "local w = vim.fn.getwininfo(vim.api.nvim_get_current_win())[1] "
                + "return w.width - w.textoff")).intValue();
    }

    /** Eclipse's numbers stay as the user's preference says; beside them, only the distances are added. */
    @Test
    void besideEclipsesOwnNumbers() {
        tenLines();
        preferences().setValue(ECLIPSE_NUMBERS, true);
        typeSlowly(":set number\r");
        typeSlowly(":set relativenumber\r");
        expectNumbers(widget, "0 1 2 3"); // had 'number' been shown: 1 1 2 3
        typeSlowly(":set norelativenumber\r");
        expectNumbers(widget, NONE);
        assertTrue(preferences().getBoolean(ECLIPSE_NUMBERS));
        preferences().setValue(ECLIPSE_NUMBERS, false);
        expectNumbers(widget, "1 2 3 4");
        assertFalse(preferences().getBoolean(ECLIPSE_NUMBERS));
    }

    /**
     * The column stands right beside the text, also when Eclipse adds its own later. Without its Quick Diff
     * (the marks of changed lines, in the column of its line numbers) Eclipse has no such column until the
     * numbers are turned on, and would put it last, between ours and the text.
     */
    @Test
    void theColumnStaysBesideTheText() throws Exception {
        String quickDiff = AbstractDecoratedTextEditorPreferenceConstants.QUICK_DIFF_ALWAYS_ON;
        boolean before = preferences().getBoolean(quickDiff);
        preferences().setValue(quickDiff, false); // read as an editor opens
        try {
            ITextEditor plain = openFile("plain.txt", "one\ntwo\nthree\n");
            StyledText text = widgetOf(plain);
            typeSlowly(text, ":set relativenumber\r");
            expectNumbers(text, "0 1 2");
            int alone = gapToTheText(text);
            int left = columnsLeft(text);
            preferences().setValue(ECLIPSE_NUMBERS, true);
            waitUntil("Eclipse's numbers left of ours", TIMEOUT_MS,
                    () -> columnsLeft(text) > left && Math.abs(gapToTheText(text) - alone) <= 1, // a scaled screen rounds
                    () -> "; ours starts at " + columnsLeft(text) + ", before " + left + "; to the text "
                            + gapToTheText(text) + ", before " + alone);
            expectNumbers(text, "0 1 2");
            page().closeEditor(plain, false);
        } finally {
            preferences().setValue(quickDiff, before);
        }
    }

    /** Where our column starts, in the ruler. */
    private static int columnsLeft(StyledText text) {
        LineNumberColumn column = NeovimEditorController.lineNumberColumnForTests(text);
        return column == null ? -1 : column.getControl().getLocation().x;
    }

    /** From our column's right edge to the text. */
    private static int gapToTheText(StyledText text) {
        LineNumberColumn column = NeovimEditorController.lineNumberColumnForTests(text);
        return column == null ? -1
                : text.toDisplay(0, 0).x - column.getControl().toDisplay(column.getControl().getSize().x, 0).x;
    }

    /** Each window has its options, and an editor in the background keeps its column. */
    @Test
    void everyEditorHasItsWindowsNumbers() throws Exception {
        tenLines();
        typeSlowly(":set number\r");
        typeSlowly("2G");
        ITextEditor other = openOtherFile();
        StyledText otherWidget = widgetOf(other);
        expectNumbers(otherWidget, "1"); // a new window takes the options of the one before it
        typeSlowly(otherWidget, ":setlocal nonumber\r");
        expectNumbers(otherWidget, NONE);
        expectNumbers(widget, "1 2 3 4");
        // As a plug-in sets it, in windows that are not the current one (:windo stays in one tabpage).
        SessionProbe.lua(session, "for _, w in ipairs(vim.api.nvim_list_wins()) do vim.wo[w].relativenumber = true end return 0");
        expectNumbers(widget, "1 2 1 2");
        page().closeEditor(other, false);
        waitForAttach(editor, "test.txt again");
        expectNumbers(widget, "1 2 1 2");
    }

    /** As the status line under the text: keys that go to Eclipse do not change what Neovim's window shows. */
    @Test
    void theNumbersStayInEclipseMode() {
        tenLines();
        typeSlowly(":set relativenumber\r");
        expectNumbers(widget, "0 1 2 3");
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        controller.setNeovimModeActive(false);
        try {
            widget.setCaretOffset(widget.getOffsetAtLine(2));
            expectNumbers(widget, "2 1 0 1");
        } finally {
            controller.setNeovimModeActive(true);
            settle();
        }
        expectNumbers(widget, "2 1 0 1");
    }

    /** The lines in a closed fold are one, as they are for {@code j}. */
    @Test
    void aClosedFoldCountsAsOneLine() throws Exception {
        createFile("N.fold", "a {\n  b\n  c\n}\nd\ne\n");
        ITextEditor folding = (ITextEditor) IDE.openEditor(page(), project.getFile("N.fold"),
                "io.github.jm6cnddxbwftaks.neovim4eclipse.tests.foldingEditor", true);
        StyledText text = widgetOf(folding);
        waitForAttach(folding, "N.fold");
        waitUntil("the folds in Neovim", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.b.neovim4eclipse_folds == true")));
        typeSlowly(text, ":set number relativenumber\r");
        typeSlowly(text, "zc");
        waitUntil("the fold closed", TIMEOUT_MS, () -> text.getLineCount() == 4, () -> "; lines " + text.getLineCount());
        typeSlowly(text, "2j");
        expectNumbers(text, "2 1 6");
        // In Visual mode Neovim's cursor goes to the fold's last line, hidden here: still the fold's line.
        typeSlowly(text, "ggV");
        expectNumbers(text, "1 1 2");
        UiTestSupport.escape(text);
        typeSlowly(text, "5GVk"); // from below: the caret is at the selection's start
        expectNumbers(text, "1 1 2");
        UiTestSupport.escape(text);
        page().closeEditor(folding, false);
    }

    /** Neovim gone from the editor, its numbers are too; a Neovim started anew shows what its config says. */
    @Test
    void detachAndRestartTakeTheNumbersAway() {
        typeSlowly(":set number\r");
        expectNumbers(widget, "1 2 3");
        EditorAttachManager.getInstance().detach();
        expectNumbers(widget, NONE);
        EditorAttachManager.getInstance().attachActiveEditor();
        waitForAttach(editor, "test.txt again");
        expectNumbers(widget, "1 2 3");
        session = restartNeovimAfterThisTest();
        expectNumbers(widget, NONE);
        typeSlowly(":set relativenumber\r");
        expectNumbers(widget, "0 1 2");
    }
}
