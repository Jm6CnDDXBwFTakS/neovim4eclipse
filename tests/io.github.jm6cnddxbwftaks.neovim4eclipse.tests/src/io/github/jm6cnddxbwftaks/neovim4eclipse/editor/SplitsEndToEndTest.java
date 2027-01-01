// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.pressInDialogs;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.e4.ui.model.application.ui.advanced.MArea;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.workbench.IPresentationEngine;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPreferenceConstants;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.prefs.PreferenceConstants;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WindowLayout;

/**
 * Vim's splits as Eclipse editor stacks (docs/design/SPLITS.md): {@code :split} and {@code :vsplit}
 * put an editor into a new stack beside this one, {@code Ctrl-W} moves between them and sizes them,
 * {@code :only} gathers them into one stack again, and Eclipse's Toggle Split Editor makes the same
 * split, or Eclipse's two halves with the hidden preference. Which words Neovim sends for each
 * command is windows_spec.lua's; this is what Eclipse makes of them.
 */
class SplitsEndToEndTest extends EndToEndTestBase {

    @AfterEach
    void closeTheSplits() {
        Activator.getDefault().getPreferenceStore().setToDefault(PreferenceConstants.ECLIPSE_SPLITS);
        // Every editor but test.txt's own: their stacks go with them, as an emptied stack does.
        List<IEditorReference> others = new ArrayList<>();
        for (IEditorReference reference : page().getEditorReferences()) {
            if (reference.getEditor(false) != editor) {
                others.add(reference);
            }
        }
        page().closeEditors(others.toArray(IEditorReference[]::new), false);
        if (session != null) {
            ex("set nosplitbelow nosplitright"); // one Neovim serves every test
        }
    }

    /** Runs {@code :line} in Neovim, through its command line, as typed, and waits for the result. */
    private void ex(String line) {
        session.commandAsync(line);
        settle();
    }

    /** Sends keys to Neovim, in its notation ({@code "<C-w>l"}), as if typed in the attached editor. */
    private void keys(String keys) {
        session.inputAsync(keys);
        settle();
    }

    /**
     * A cloned repository's link to a device or a kernel file: {@code :e} and {@code :split} say so
     * and open nothing, since an editor would try to read all of it on the UI thread
     * ({@code EditPath.whyNotOpened}). {@code /proc/version} stands in for an endless kernel file:
     * should the check fail, the test fails instead of hanging.
     */
    @Test
    void aLinkToADeviceIsNotOpened() throws Exception {
        List<Path> targets = Stream.of("/dev/null", "/proc/version").map(Path::of).filter(Files::exists).toList();
        assumeTrue(!targets.isEmpty(), "a system with /dev/null");
        int editors = page().getEditorReferences().length;
        for (Path target : targets) {
            for (String command : List.of("edit", "vsplit", "tabedit")) {
                // A name for each case, so that each waits for its own message.
                String name = command + "-" + target.getFileName() + ".txt";
                Path link = Files.createSymbolicLink(Path.of(project.getLocation().toOSString(), name), target);
                try {
                    ex(command + " " + name);
                    expectShown(name + "\" is not a file"); // the name as EditPath.shown spells it
                    assertSame(editor, page().getActiveEditor(), name);
                    assertEquals(editors, page().getEditorReferences().length, name + " opened no editor");
                } finally {
                    Files.delete(link);
                }
            }
        }
    }

    /**
     * A Windows device name: Java calls it a missing file, so without the check {@code :e NUL}
     * would open a blank new file whose save goes to the device. Each case has its own spelling,
     * so that each waits for its own message.
     */
    @Test
    void aWindowsDeviceNameIsNotOpened() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "Windows");
        int editors = page().getEditorReferences().length;
        for (Map.Entry<String, List<String>> command : Map.of(
                "edit", List.of("NUL", "CON", "CONIN$"),
                "vsplit", List.of("nul", "con", "conin$"),
                "tabedit", List.of("Nul", "Con", "Conin$")).entrySet()) {
            for (String name : command.getValue()) {
                ex(command.getKey() + " " + name);
                expectShown(name + "\" is not a file");
                assertSame(editor, page().getActiveEditor(), name);
                assertEquals(editors, page().getEditorReferences().length, name + " opened no editor");
            }
        }
    }

    /**
     * A cloned repository's link to a Windows device name is dangling to Java, and would open as a
     * new file whose {@code :w!} goes to the device ({@code NewFiles.open}).
     */
    @Test
    void aLinkToAWindowsDeviceNameIsNotOpened() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "Windows");
        Path link = Path.of(project.getLocation().toOSString(), "device-link.txt");
        try {
            Files.createSymbolicLink(link, Path.of("COM1"));
        } catch (FileSystemException e) {
            assumeTrue(false, "this account may create symbolic links");
        }
        try {
            int editors = page().getEditorReferences().length;
            ex("edit device-link.txt");
            expectShown("device-link.txt\" is not a file");
            assertSame(editor, page().getActiveEditor());
            assertEquals(editors, page().getEditorReferences().length, "no editor opened");
        } finally {
            Files.deleteIfExists(link);
        }
    }

    /**
     * The same link reached by Neovim's own {@code :edit}, as {@code gf} or a picker's Enter does:
     * Eclipse opens no editor on it, and Neovim goes back to the editor's file.
     */
    @Test
    void aJumpToALinkToADeviceStaysInTheEditor() throws Exception {
        Path device = Path.of("/dev/null");
        assumeTrue(Files.exists(device), "a system with /dev/null");
        Path link = Files.createSymbolicLink(Path.of(project.getLocation().toOSString(), "jump-device.txt"), device);
        Path kernelLink = Path.of(project.getLocation().toOSString(), "jump-kernel.txt");
        Path kernel = Path.of("/proc/version");
        List<Path> jumps = new ArrayList<>(List.of(link));
        if (Files.exists(kernel)) {
            jumps.add(Files.createSymbolicLink(kernelLink, kernel)); // a project's link
            jumps.add(kernel); // in no project: the route of a file outside the workspace
        }
        try {
            int editors = page().getEditorReferences().length;
            for (Path jump : jumps) {
                SessionProbe.lua(session, "vim.cmd.edit(vim.fn.fnameescape([[" + jump + "]]))");
                waitUntil("Neovim back in the editor's file from " + jump.getFileName(), TIMEOUT_MS,
                        () -> "test.txt".equals(SessionProbe.lua(session, "return vim.fn.expand('%:t')")));
                assertSame(editor, page().getActiveEditor(), jump.toString());
                assertEquals(editors, page().getEditorReferences().length, "no editor opened");
            }
        } finally {
            Files.delete(link);
            Files.deleteIfExists(kernelLink);
        }
    }

    /**
     * A command half typed when the user switches editors stays in its own window, as Neovim keeps
     * it: the next key finishes it there, and only then Neovim moves to the new editor, whose
     * document it has before the key after that. Example: {@code r} in one editor, a switch,
     * {@code Q} replaces the character in the first editor, {@code x} deletes one in the second.
     */
    @Test
    void aCommandPendingAtASwitchFinishesInItsOwnEditorThenKeysGoToTheNewOne() throws Exception {
        String first = document.get();
        try (ExpectedLog log = ExpectedLog.of(io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush.class)) {
            keys("gg0");
            type(widget, "r");
            settle();
            ITextEditor second = openFile("switch.txt", "alpha beta\n");
            StyledText secondText = (StyledText) second.getAdapter(org.eclipse.swt.widgets.Control.class);
            type(secondText, "Q");
            waitUntil("r finished in the first editor", TIMEOUT_MS,
                    () -> ("Q" + first.substring(1)).equals(document.get()), () -> "; first: " + document.get());
            type(secondText, "x");
            waitUntil("x ran in the second editor", TIMEOUT_MS, () -> "lpha beta\n".equals(
                    second.getDocumentProvider().getDocument(second.getEditorInput()).get()),
                    () -> "; second: " + second.getDocumentProvider().getDocument(second.getEditorInput()).get());
            assertEquals("Q" + first.substring(1), document.get(), "the x did not reach the first editor");
            log.assertNothingAtOrAbove(Level.WARNING);
        }
    }

    /**
     * A wait can end with no key: {@code <Space>} of a mapping, a switch, {@code 'timeoutlen'} passes.
     * The next key then belongs to the new editor, so the held switch runs before it.
     */
    @Test
    void aWaitEndingWithNoKeyMovesToTheNewEditorBeforeTheNextKey() throws Exception {
        String first = document.get();
        // Long enough for the switch to come first; on a machine too slow for that the test just
        // has no wait to end, and still holds.
        SessionProbe.lua(session, "vim.o.timeoutlen = 1500 vim.keymap.set('n', '<Space>w', '<Nop>')");
        try {
            keys("gg0");
            type(widget, " ");
            settle();
            ITextEditor second = openFile("switch-timeout.txt", "alpha beta\n");
            StyledText secondText = (StyledText) second.getAdapter(org.eclipse.swt.widgets.Control.class);
            SessionProbe.lua(session, "return 1"); // answered once the mapping has timed out
            type(secondText, "x");
            waitUntil("x ran in the new editor", TIMEOUT_MS, () -> "lpha beta\n".equals(
                    second.getDocumentProvider().getDocument(second.getEditorInput()).get()));
            assertEquals(first, document.get(), "the key did not reach the first editor");
        } finally {
            SessionProbe.lua(session, "vim.o.timeoutlen = 1000 pcall(vim.keymap.del, 'n', '<Space>w')");
        }
    }

    /** Away and back during the wait: the key that finishes the command keeps its edit. */
    @Test
    void aCommandFinishedAfterASwitchAndBackKeepsItsEdit() throws Exception {
        String first = document.get();
        keys("gg0");
        type(widget, "r");
        settle();
        openFile("switch-back.txt", "alpha beta\n");
        page().activate(editor);
        waitForAttach(editor, "the first editor again");
        UiTestSupport.requireKeyboardFocus(widget, TIMEOUT_MS);
        type(widget, "Q");
        waitUntil("r finished in this editor", TIMEOUT_MS, () -> {
            settle();
            return ("Q" + first.substring(1)).equals(document.get());
        }, () -> "; document: " + document.get());
        assertEquals("Q" + first.substring(1), document.get(), "the held push kept the key's edit");
    }

    /**
     * Eclipse changes the document while a command is half typed: Neovim's change has the old line
     * numbers, so it is not applied to whatever line is there now, and the push restores Neovim.
     */
    @Test
    void anEclipseChangeDuringACommandIsNotOverwrittenByItsStaleLineNumbers() throws Exception {
        String first = document.get();
        keys("gg0");
        type(widget, "r");
        settle();
        document.replace(0, 0, "new\n");
        settle();
        type(widget, "Q");
        waitUntil("Neovim has Eclipse's text again", TIMEOUT_MS, () -> {
            settle();
            return ("new\n" + first).equals(document.get()) && String.valueOf(SessionProbe.lua(session,
                    "return vim.api.nvim_buf_get_lines(0, 0, 1, false)[1]")).equals("new");
        }, () -> "; document: " + document.get());
        assertEquals("new\n" + first, document.get());
    }

    /** The editor stacks of the editor area that show something. */
    private static List<MPartStack> stacks(ITextEditor in) {
        MPart part = in.getSite().getService(MPart.class);
        MArea area = EditorSplits.areaOf(part);
        EModelService models = in.getSite().getService(EModelService.class);
        return models.findElements(area, null, MPartStack.class, null).stream()
                .filter(s -> s.isToBeRendered() && s.isVisible() && !s.getChildren().isEmpty()).toList();
    }

    /** Waits until Neovim is attached to a new text editor other than {@code before}, and returns it. */
    private ITextEditor waitForNewEditor(IEditorPart before, String what) {
        waitUntil(what, TIMEOUT_MS, () -> page().getActiveEditor() != before
                && page().getActiveEditor() instanceof ITextEditor);
        ITextEditor opened = (ITextEditor) page().getActiveEditor();
        waitForAttach(opened, what);
        settle();
        return opened;
    }

    private void waitForActive(ITextEditor wanted, String what) {
        waitUntil(what, TIMEOUT_MS, () -> page().getActiveEditor() == wanted);
        waitForAttach(wanted, what);
        settle();
    }

    /** Where Ctrl-W sees the editor on screen: its model part, as EditorSplits draws its picture. */
    private static WindowLayout.Rect partBounds(ITextEditor target) {
        return EditorSplits.onScreen(target.getSite().getService(MPart.class));
    }

    /**
     * The editor's part on screen, in display pixels ({@link #partBounds}, the picture Ctrl-W
     * reads), or an empty rectangle while it is not drawn. Its control, rulers included; not its
     * text widget: where the text starts depends on the editor's rulers, so two editors one above
     * the other started 9 px apart once the Generic Editor drew a folding column (Eclipse 2025-06
     * and newer) beside a Text Editor that has none.
     */
    private static Rectangle onScreen(ITextEditor target) {
        WindowLayout.Rect r = partBounds(target);
        return r == null ? new Rectangle(0, 0, 0, 0) : new Rectangle(r.x(), r.y(), r.width(), r.height());
    }

    /** Runs Eclipse's Toggle Split Editor, as Ctrl+_ ({@code oneAboveTheOther}) or Ctrl+{ does. */
    private static void toggleSplitEditor(boolean oneAboveTheOther) throws Exception {
        Command command = PlatformUI.getWorkbench().getService(ICommandService.class)
                .getCommand("org.eclipse.ui.window.splitEditor");
        ParameterizedCommand withSide = ParameterizedCommand.generateCommand(command,
                Map.of(SplitEditorHandler.HORIZONTAL_PARAMETER, String.valueOf(oneAboveTheOther)));
        page().getActivePart().getSite().getService(IHandlerService.class).executeCommand(withSide, null);
    }

    /**
     * {@code :vsplit}: a second editor on test.txt, in a new stack to the left (Vim's default side),
     * with the caret where it was; Neovim drives it, and an edit shows in both. {@code :q} in it
     * closes that editor, and its stack goes with it.
     */
    @Test
    void vsplitPutsACloneInANewStackToTheLeft() throws Exception {
        type(widget, "j");
        settle();
        ex("vsplit");
        ITextEditor clone = waitForNewEditor(editor, "the clone of :vsplit");
        assertNotSame(editor, clone);
        assertEquals(editor.getEditorInput(), clone.getEditorInput(), "the same file");
        assertEquals(2, stacks(editor).size(), "a stack of its own");
        assertTrue(onScreen(clone).x < onScreen(editor).x, "to the left: " + onScreen(clone) + " " + onScreen(editor));
        assertEquals(onScreen(clone).y, onScreen(editor).y, "side by side");
        waitUntil("the caret on line 2 in the clone too", TIMEOUT_MS, () -> cursorLine() == 2,
                () -> "; Neovim is on line " + cursorLine());

        type(widgetOf(clone), "x");
        expectText("alpha\neta\ngamma\n");

        ex("q");
        waitForActive(editor, "test.txt again");
        assertEquals(1, stacks(editor).size(), "the emptied stack went away");
    }

    /**
     * A stack a split makes is one of Eclipse's editor stacks, as one made by dragging a tab to the
     * edge of the editor area: the same tags ({@link #kindTags}), so Eclipse's styling (the tags are CSS classes) and
     * its drag and drop (which reads the tags and the area) treat it as theirs. What the styling
     * gives is compared too, each stack while the other is the active one, since the active stack
     * is drawn apart.
     */
    @Test
    void aSplitsStackIsOneOfEclipsesEditorStacksAndLooksLikeTheFirst() throws Exception {
        MPartStack first = stacks(editor).get(0);
        ex("vsplit");
        ITextEditor clone = waitForNewEditor(editor, "the clone of :vsplit");
        MPartStack made = EditorSplits.stackOf(clone.getSite().getService(MPart.class));
        assertNotSame(first, made);
        assertEquals(kindTags(first), kindTags(made), "the tags of Eclipse's editor stacks");

        // The active stack is drawn apart, and Eclipse restyles the first one when it stops being it.
        waitUntil("the first stack no longer the active one", TIMEOUT_MS, () -> !first.getTags().contains("active"));
        settle();
        String firstLook = look(first); // while the new stack is the active one
        keys("<C-w>l");
        waitForActive(editor, "test.txt, on the right");
        waitUntil("the new stack drawn as the first one", TIMEOUT_MS, () -> look(made).equals(firstLook),
                () -> "\n  first: " + firstLook + "\n  made:  " + look(made));
    }

    /**
     * A stack's tags that say what kind of stack it is: not {@code active} (the active stack's,
     * which moves) nor the editor area's first stack's {@code org.eclipse.e4.primaryDataStack}.
     */
    private static Set<String> kindTags(MPartStack stack) {
        Set<String> tags = new TreeSet<>(stack.getTags());
        tags.removeAll(Set.of("active", "org.eclipse.e4.primaryDataStack"));
        return tags;
    }

    /** What Eclipse's styling sets on a stack's tab folder, as one line, to compare two stacks. */
    private static String look(MPartStack stack) {
        CTabFolder folder = (CTabFolder) stack.getWidget();
        return String.join(" ", folder.getClass().getSimpleName(), folder.getRenderer().getClass().getSimpleName(),
                // No getSimple(): deprecated for removal in SWT 2026-06; the renderer and style cover it.
                "style=" + folder.getStyle(), "tabHeight=" + folder.getTabHeight(),
                "font=" + folder.getFont().getFontData()[0], "bg=" + rgb(folder.getBackground()),
                "fg=" + rgb(folder.getForeground()), "selectionBg=" + rgb(folder.getSelectionBackground()),
                "selectionFg=" + rgb(folder.getSelectionForeground()), "minimize=" + folder.getMinimizeVisible(),
                "maximize=" + folder.getMaximizeVisible(), "closeUnselected=" + folder.getUnselectedCloseVisible());
    }

    private static String rgb(Color color) {
        return color == null ? "none" : color.getRGB().toString();
    }

    /**
     * {@code :split other.txt} with {@code 'splitbelow'}: other.txt below; {@code Ctrl-W k} and
     * {@code Ctrl-W j} go between the two, and {@code Ctrl-W p} back to the one before.
     */
    @Test
    void ctrlWMovesBetweenTheSplitsByWhereTheyAre() throws Exception {
        createFile("other.txt", "other\n");
        ex("set splitbelow");
        ex("split other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt below");
        assertEquals("other.txt", other.getEditorInput().getName());
        assertTrue(onScreen(other).y > onScreen(editor).y, "below: " + onScreen(other) + " " + onScreen(editor));

        keys("<C-w>k");
        waitForActive(editor, "Ctrl-W k: test.txt above");
        keys("<C-w>j");
        waitForActive(other, "Ctrl-W j: other.txt below");
        keys("<C-w>p");
        waitForActive(editor, "Ctrl-W p: the one before");
        keys("<C-w>w");
        waitForActive(other, "Ctrl-W w: the next one");
    }

    /**
     * Typed on Neovim's command line, as a person types them: {@code :vsplit}, then
     * {@code :split other.txt}. The new editor keeps the focus each time, so the second split is
     * made from the clone: the clone on the left with other.txt above it, test.txt on the right, and
     * Neovim in other.txt. Once Neovim's line has closed, the focus must still be on the new editor:
     * when Eclipse's own {@code :} box closed after the command had moved the focus, it gave the
     * focus back to the editor it was typed in, which then made the second split on the right.
     */
    @Test
    void splitsTypedOnTheCommandLineLeaveTheNewEditorActive() throws Exception {
        createFile("other.txt", "other\n");
        runCommandLine(widget, "vsplit");
        ITextEditor clone = waitForNewEditor(editor, "the clone of :vsplit");
        stillActiveOnceTheLineCloses(clone, widget, "the clone of :vsplit");

        runCommandLine(widgetOf(clone), "split other.txt");
        ITextEditor other = waitForNewEditor(clone, "other.txt of :split");
        assertEquals("other.txt", other.getEditorInput().getName());
        stillActiveOnceTheLineCloses(other, widgetOf(clone), "other.txt of :split");

        assertTrue(onScreen(clone).x < onScreen(editor).x, "the clone on the left");
        assertEquals(onScreen(clone).x, onScreen(other).x, "other.txt over the clone");
        assertTrue(onScreen(other).y < onScreen(clone).y, "other.txt above the clone");
    }

    /**
     * Once Neovim's command line, typed in {@code typedIn}, has closed, {@code opened} is still
     * active and has the focus.
     */
    private void stillActiveOnceTheLineCloses(ITextEditor opened, StyledText typedIn, String what) {
        expectCommandLine("");
        settle();
        assertSame(opened, page().getActiveEditor(), what + " still the active editor");
        waitUntil(what + " with the focus", TIMEOUT_MS, () -> widgetOf(opened).isFocusControl(),
                () -> "; the focus is on " + UiTestSupport.focusReport(widgetOf(opened)));
        waitForAttach(opened, what);
    }

    /** {@code :only} keeps every editor: the other stack's become tabs of this one. */
    @Test
    void onlyGathersTheEditorsIntoOneStackAndClosesNone() throws Exception {
        createFile("other.txt", "other\n");
        ex("vsplit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt to the left");
        assertEquals(2, stacks(editor).size());

        ex("only");
        waitUntil("one stack", TIMEOUT_MS, () -> stacks(editor).size() == 1);
        assertEquals(2, page().getEditorReferences().length, "both editors still open");
        assertSame(other, page().getActiveEditor(), "the editor :only was typed in stays in front");
        assertSame(stacks(editor).get(0), EditorSplits.stackOf(other.getSite().getService(MPart.class)));
    }

    /** {@code 10 Ctrl-W >}: ten characters wider, the other editor narrower; {@code Ctrl-W =} evens them. */
    @Test
    void ctrlWSizesTheSplits() throws Exception {
        ex("vsplit");
        ITextEditor clone = waitForNewEditor(editor, "the clone");
        int before = onScreen(clone).width;
        int otherBefore = onScreen(editor).width;
        keys("10<C-w>>");
        waitUntil("the clone to grow", TIMEOUT_MS, () -> onScreen(clone).width > before + 20,
                () -> "; it is " + onScreen(clone).width + " wide, was " + before);
        assertTrue(onScreen(editor).width < otherBefore, "the other gave the space");

        keys("<C-w>=");
        waitUntil("the two to be as wide", TIMEOUT_MS,
                () -> Math.abs(onScreen(clone).width - onScreen(editor).width) <= 2,
                () -> "; they are " + onScreen(clone).width + " and " + onScreen(editor).width);
    }

    /**
     * {@code N Ctrl-W |}: Neovim's window gets N columns, as in Vim, on every system (on macOS the
     * font's advance is fractional, and Eclipse's layout may make the width a pixel off). Below 12
     * it gets 12: Neovim's screen is never narrower (Vim's least {@code 'columns'}), however narrow
     * the editor is made. Without a number or sign column, so the window's columns are its text's.
     *
     * <p>The counts come from the room the test finds, not from fixed numbers: {@code 999 Ctrl-W |}
     * makes the editor as wide as the workbench lets it (W columns, read from the editor itself,
     * as {@code ViewportFollower} counts them), then W−1, half of W, 10 and half of W plus one are
     * asked. Fixed counts broke on a smaller room: 80 in a workbench of 1024 pixels with the
     * Project Explorer open (about 74 columns of 8 pixels fit), 60 there at Windows' 150 % (about
     * 54 of 11 pixels). Counts below W still land between whole pixels at a fractional advance
     * (macOS's 7.2246), the case the middle of the widths ({@code CellMetrics.aimingAt}) is for;
     * {@code CellMetricsTest} proves that rule for given counts and advances.
     */
    @Test
    void barGivesNeovimsWindowThatManyColumns() throws Exception {
        ex("vsplit");
        ITextEditor clone = waitForNewEditor(editor, "the clone");
        StyledText text = (StyledText) clone.getAdapter(org.eclipse.swt.widgets.Control.class);
        ex("setlocal nonumber norelativenumber signcolumn=no foldcolumn=0");
        long before = winwidth();
        keys("999<C-w>|");
        // The widest: Neovim's window grew and has the columns the editor shows.
        waitUntil("999 Ctrl-W |: the editor as wide as it gets", TIMEOUT_MS,
                () -> winwidth() > before && winwidth() == editorColumns(text),
                () -> "; Neovim's window is " + winwidth() + " columns, the editor shows " + editorColumns(text)
                        + ", was " + before);
        int widest = editorColumns(text);
        int half = widest / 2;
        for (int[] asked : new int[][] { { widest - 1, widest - 1 }, { half, half }, { 10, 12 }, { half + 1, half + 1 } }) {
            keys(asked[0] + "<C-w>|");
            waitUntil(asked[0] + " Ctrl-W | (the widest is " + widest + ")", TIMEOUT_MS,
                    () -> winwidth() == asked[1],
                    () -> "; Neovim's window is " + winwidth() + " columns");
        }
    }

    /** Neovim's current window's width in columns. */
    private long winwidth() {
        return ((Number) SessionProbe.lua(session, "return vim.fn.winwidth(0)")).longValue();
    }

    /** The columns {@code text} shows, as the plug-in counts them for Neovim's window ({@link ViewportFollower#cells}). */
    private static int editorColumns(StyledText text) {
        return ViewportFollower.cells(text, ViewportFollower.cellAdvance(text))[0]; // the test runs on the UI thread
    }

    /**
     * {@code Ctrl-W x}: the two editors change places, and the cursor stays where it was on screen,
     * so the editor that came there is the active one, as in Vim.
     */
    @Test
    void ctrlWXSwapsTheEditorsOfTwoStacks() throws Exception {
        createFile("other.txt", "other\n");
        ex("vsplit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt to the left");
        int left = onScreen(other).x;

        keys("<C-w>x");
        waitForActive(editor, "test.txt, now on the left");
        assertEquals(left, onScreen(editor).x, "test.txt where other.txt was");
        assertTrue(onScreen(other).x > left, "other.txt on the right");
    }

    /**
     * Eclipse's Toggle Split Editor in an editor Neovim drives: a Vim split (a new stack, not two
     * halves), one above the other for Ctrl+_; pressed again, {@code :only}.
     */
    @Test
    void toggleSplitEditorMakesAVimSplitAndThenOnly() throws Exception {
        toggleSplitEditor(true);
        ITextEditor clone = waitForNewEditor(editor, "the Vim split");
        assertEquals(2, stacks(editor).size(), "a new stack");
        assertEquals(onScreen(clone).x, onScreen(editor).x, "one above the other");
        assertTrue(onScreen(clone).y < onScreen(editor).y, "above, as :split has it by default");

        toggleSplitEditor(true);
        waitUntil("one stack again", TIMEOUT_MS, () -> stacks(editor).size() == 1);
        assertEquals(2, page().getEditorReferences().length, "the clone is a tab now; nothing closed");
    }

    /** {@code :bd N} and {@code :%bd} close every editor of a file, as Vim every window on the buffer. */
    @Test
    void deletingABufferByNumberClosesBothEditorsOfASplit() throws Exception {
        ITextEditor split = openFile("bufdelete.txt", "one\n");
        ex("split");
        waitUntil("the split", TIMEOUT_MS, () -> page().getEditorReferences().length == 3);
        documentOf(split).set("two\n"); // unsaved: one question for both, not one each
        List<String> dialogs = closeModalDialogsWhile(widgetOf(split));
        ex("%bd");
        waitUntil("one question", TIMEOUT_MS, () -> dialogs.size() == 1, () -> "; " + dialogs);
        assertEquals(2, page().getEditorReferences().length, "test.txt closed; Cancel keeps both of the split");
        ex("%bd!");
        waitUntil("no editor", TIMEOUT_MS, () -> page().getEditorReferences().length == 0,
                () -> "; " + page().getEditorReferences().length + " left");
    }

    /**
     * The same with the file open in two Eclipse windows: the one question's <i>Cancel</i> keeps both editors. It
     * comes also with <i>Do not prompt to save on close when still open elsewhere</i>: the other one closes too.
     */
    @Test
    void deletingABufferAsksOnceForTwoWindows() throws Exception {
        ITextEditor here = openFile("both.txt", "one\n");
        IWorkbenchPage first = page();
        IWorkbenchWindow second = PlatformUI.getWorkbench().openWorkbenchWindow(null);
        try {
            IWorkbenchPage there = second.getActivePage();
            waitForAttach((ITextEditor) IDE.openEditor(there, project.getFile("both.txt"), here.getSite().getId(), true), "both.txt");
            documentOf(here).set("two\n");
            PlatformUI.getPreferenceStore().setValue(IWorkbenchPreferenceConstants.PROMPT_WHEN_SAVEABLE_STILL_OPEN, false);
            List<String> dialogs = closeModalDialogsWhile(widgetOf(here));
            String delete = "vim.api.nvim_input(':bd%s ' .. vim.fn.bufnr('both.txt') .. '<CR>')"; // as if typed
            SessionProbe.lua(session, delete.formatted(""));
            waitUntil("the question", TIMEOUT_MS, () -> !dialogs.isEmpty());
            settle();
            assertEquals(1, dialogs.size(), dialogs.toString());
            assertEquals(List.of(2, 1), List.of(first.getEditorReferences().length, there.getEditorReferences().length));
            SessionProbe.lua(session, delete.formatted("!"));
            waitUntil("both editors closed", TIMEOUT_MS,
                    () -> first.getEditorReferences().length == 1 && there.getEditorReferences().length == 0);
        } finally {
            PlatformUI.getPreferenceStore().setToDefault(IWorkbenchPreferenceConstants.PROMPT_WHEN_SAVEABLE_STILL_OPEN);
            second.close();
        }
    }

    /** That question is Eclipse's usual one, and its <i>Save</i> writes the file before both editors close. */
    @Test
    void deletingABufferSavesForTwoWindows() throws Exception {
        ITextEditor here = openFile("both.txt", "one\n");
        IWorkbenchPage first = page();
        IWorkbenchWindow second = PlatformUI.getWorkbench().openWorkbenchWindow(null);
        boolean[] pressed = { false };
        Runnable stop = pressInDialogs(first.getWorkbenchWindow().getShell(), "&Save", pressed);
        try {
            IWorkbenchPage there = second.getActivePage();
            waitForAttach((ITextEditor) IDE.openEditor(there, project.getFile("both.txt"), here.getSite().getId(), true), "both.txt");
            documentOf(here).set("two\n");
            SessionProbe.lua(session, "vim.api.nvim_input(':bd ' .. vim.fn.bufnr('both.txt') .. '<CR>')"); // as if typed
            waitUntil("both editors closed", TIMEOUT_MS,
                    () -> first.getEditorReferences().length == 1 && there.getEditorReferences().length == 0);
            assertTrue(pressed[0], "Eclipse asked");
            assertEquals("two\n", fileText("both.txt"));
        } finally {
            stop.run();
            second.close();
        }
    }

    /** A change only the second window's editor has, on another page of it, is asked about, and <i>Cancel</i> keeps both. */
    @Test
    void deletingABufferAsksAboutAnotherPagesChanges() throws Exception {
        IFile file = createFile("both.mpage", "one\n");
        ITextEditor here = (ITextEditor) page().openEditor(new FileEditorInput(file), TEXT_EDITOR, true);
        waitForAttach(here, "both.mpage");
        IWorkbenchPage first = page();
        IWorkbenchWindow second = PlatformUI.getWorkbench().openWorkbenchWindow(null);
        try {
            IWorkbenchPage there = second.getActivePage();
            TestMultiPageEditor pages = (TestMultiPageEditor) IDE.openEditor(there, file, true);
            waitForAttach(EditorAttachManager.textEditorOf(pages), "both.mpage with pages");
            pages.changeOverview();
            List<String> dialogs = closeModalDialogsWhile(second.getShell());
            SessionProbe.lua(session, "vim.api.nvim_input(':bd ' .. vim.fn.bufnr('both.mpage') .. '<CR>')"); // as if typed
            waitUntil("the question", TIMEOUT_MS, () -> !dialogs.isEmpty());
            settle();
            assertEquals(1, dialogs.size(), dialogs.toString());
            assertTrue(pages.isDirty(), "kept by Cancel");
            assertEquals(List.of(2, 1), List.of(first.getEditorReferences().length, there.getEditorReferences().length));
        } finally {
            second.getActivePage().closeAllEditors(false);
            second.close();
        }
    }

    /**
     * The hidden preference gives Toggle Split Editor back to Eclipse: two halves in one stack, one
     * above the other for Ctrl+_. Neovim stays in the half Eclipse leaves active (on macOS the first
     * half: the new one only opens), and that half has the keyboard focus, so typing needs no click
     * first. {@code Ctrl-W j} and {@code k} still go between them; pressed again in the second half,
     * the command joins them, and the editor that stays has the focus.
     */
    @Test
    void withTheHiddenPreferenceToggleSplitEditorMakesEclipsesHalves() throws Exception {
        Activator.getDefault().getPreferenceStore().setValue(PreferenceConstants.ECLIPSE_SPLITS, true);
        toggleSplitEditor(true);
        waitUntil("Eclipse's second half", TIMEOUT_MS, () -> page().getEditorReferences().length == 2);
        assertEquals(1, stacks(editor).size(), "halves of one editor, in one stack");
        ITextEditor half = null;
        for (IEditorReference reference : page().getEditorReferences()) {
            if (reference.getEditor(false) != editor) {
                half = (ITextEditor) reference.getEditor(false);
            }
        }
        ITextEditor other = half;
        waitUntil("the halves to be drawn", TIMEOUT_MS, () -> onScreen(other).height > 0);
        assertEquals(onScreen(other).x, onScreen(editor).x, "one above the other");
        ITextEditor upper = onScreen(other).y < onScreen(editor).y ? other : editor;
        ITextEditor lower = upper == other ? editor : other;
        settle();
        NeovimEditorController attached = EditorAttachManager.getInstance().activeControllerForTests();
        assertSame(page().getActiveEditor(), attached == null ? null : attached.getEditor(),
                "Neovim in the half Eclipse made active");
        ITextEditor active = (ITextEditor) page().getActiveEditor();
        waitUntil("the focus in the active half", TIMEOUT_MS, () -> widgetOf(active).isFocusControl(),
                () -> "; the focus is on " + UiTestSupport.focusReport(widgetOf(active)));

        page().activate(upper);
        waitForActive(upper, "the upper half");
        try (ExpectedLog steps = ExpectedLog.of(EditorSplits.class, Level.FINE)) {
            keys("<C-w>j");
            waitUntil("Ctrl-W j: the lower half", TIMEOUT_MS, () -> page().getActiveEditor() == lower,
                    () -> "; upper " + upper + " at " + partBounds(upper) + ", lower " + lower + " at "
                            + partBounds(lower) + "; active: " + page().getActiveEditor() + "; EditorSplits: "
                            + steps.records().stream().map(r -> r.getMessage()).toList());
        }
        waitForAttach(lower, "Ctrl-W j: the lower half");
        keys("<C-w>k");
        waitForActive(upper, "Ctrl-W k: the upper half");

        // To gt the two halves are one tab: it goes on to the next one, and comes back to a half.
        ITextEditor next = openFile("next-tab.txt", "n\n");
        for (ITextEditor left : List.of(upper, lower)) {
            page().activate(left);
            waitForAttach(left, "a half, before gt");
            keys("gt");
            waitForActive(next, "gt: the tab after the halves");
            waitForAttach(next, "gt: the tab after the halves");
            keys("gt");
            waitUntil("gt: back to a half", TIMEOUT_MS,
                    () -> page().getActiveEditor() == upper || page().getActiveEditor() == lower);
        }
        page().closeEditor(next, false);

        // Joined from the second half, which closes: the focus must not go with it.
        page().activate(other);
        waitForActive(other, "test.txt's second half");
        toggleSplitEditor(true);
        waitUntil("the halves joined", TIMEOUT_MS, () -> page().getEditorReferences().length == 1);
        ITextEditor joined = (ITextEditor) page().getEditorReferences()[0].getEditor(false);
        waitUntil("the focus in the joined editor", TIMEOUT_MS, () -> widgetOf(joined).isFocusControl(),
                () -> "; the focus is on " + UiTestSupport.focusReport(widgetOf(joined)));
    }

    /**
     * Halves made without this plug-in's handler, here by setting the split tag on the editor's
     * model part as Eclipse's own handler (or another plug-in) does, also leave the active half
     * with the keyboard focus (EditorSplits.opened): on macOS no control had it.
     */
    @Test
    void halvesMadeWithoutThisHandlerLeaveTheActiveHalfWithTheFocus() {
        MPart part = editor.getSite().getService(MPart.class);
        EModelService models = editor.getSite().getService(EModelService.class);
        MArea area = EditorSplits.areaOf(part);
        part.getTags().add(IPresentationEngine.SPLIT_HORIZONTAL);
        try {
            waitUntil("Eclipse's second half", TIMEOUT_MS, () -> page().getEditorReferences().length == 2);
            ITextEditor active = (ITextEditor) page().getActiveEditor();
            waitUntil("the focus in the active half", TIMEOUT_MS, () -> widgetOf(active).isFocusControl(),
                    () -> "; the focus is on " + UiTestSupport.focusReport(widgetOf(active)));
        } finally {
            // Joined as Eclipse's handler and :only do it: by the tags.
            for (MPart tagged : models.findElements(area, null, MPart.class,
                    List.of(IPresentationEngine.SPLIT_HORIZONTAL))) {
                tagged.getTags().remove(IPresentationEngine.SPLIT_HORIZONTAL);
            }
        }
        waitUntil("the halves joined", TIMEOUT_MS, () -> page().getEditorReferences().length == 1);
    }

    /**
     * {@code :q} in one of Eclipse's halves closes that half; the focus goes back to the half that
     * stays, so the next key reaches Neovim there.
     */
    @Test
    void quitInOneOfEclipsesHalvesLeavesTheOtherWithTheFocus() throws Exception {
        Activator.getDefault().getPreferenceStore().setValue(PreferenceConstants.ECLIPSE_SPLITS, true);
        toggleSplitEditor(false);
        waitUntil("Eclipse's second half", TIMEOUT_MS, () -> page().getEditorReferences().length == 2);
        ITextEditor half = null;
        for (IEditorReference reference : page().getEditorReferences()) {
            if (reference.getEditor(false) != editor) {
                half = (ITextEditor) reference.getEditor(false);
            }
        }
        ITextEditor other = half;
        page().activate(other);
        waitForActive(other, "the second half");

        ex("q");
        waitUntil("one editor again", TIMEOUT_MS, () -> page().getEditorReferences().length == 1);
        ITextEditor left = (ITextEditor) page().getEditorReferences()[0].getEditor(false);
        waitForActive(left, "the half that stays");
        waitUntil("the focus in it", TIMEOUT_MS, () -> widgetOf(left).isFocusControl(),
                () -> "; the focus is on " + UiTestSupport.focusReport(widgetOf(left)));
        type(widgetOf(left), "x");
        expectText(left, "lpha\nbeta\ngamma\n");
    }

    /** {@code :tabedit other.txt} and {@code :tab split}: new editor tabs in this stack, no new stack. */
    @Test
    void tabeditAndTabSplitOpenEditorTabsInThisStack() throws Exception {
        createFile("other.txt", "other\n");
        ex("tabedit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt as a tab");
        assertEquals("other.txt", other.getEditorInput().getName());
        ex("tab split");
        ITextEditor clone = waitForNewEditor(other, "a second other.txt as a tab");
        assertEquals(other.getEditorInput(), clone.getEditorInput());
        assertEquals(1, stacks(editor).size(), "tabs of one stack");
        assertEquals(3, page().getEditorReferences().length);
    }

    /** {@code Ctrl-W T}: the editor leaves its split, as a tab of the other stack, and keeps the cursor. */
    @Test
    void ctrlWTMovesTheEditorOutOfItsSplitAsATab() throws Exception {
        createFile("other.txt", "other\n");
        ex("vsplit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt to the left");
        assertEquals(2, stacks(editor).size());

        keys("<C-w>T");
        waitUntil("one stack", TIMEOUT_MS, () -> stacks(editor).size() == 1);
        waitForActive(other, "other.txt, still the active one");
        assertSame(EditorSplits.stackOf(editor.getSite().getService(MPart.class)),
                EditorSplits.stackOf(other.getSite().getService(MPart.class)));
    }

    /**
     * {@code :tabclose 2} closes the second editor tab: with changes Eclipse asks first (answered
     * Cancel here, so it stays), {@code :tabclose! 2} discards them.
     */
    @Test
    void tabcloseNClosesThatEditorTabAskingAboutChangesUnlessBang() throws Exception {
        createFile("other.txt", "other\n");
        createFile("third.txt", "third\n");
        ex("tabedit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt as tab 2");
        type(widgetOf(other), "x");
        expectText(other, "ther\n");
        ex("tabedit third.txt");
        ITextEditor third = waitForNewEditor(other, "third.txt as tab 3");

        List<String> dialogs = closeModalDialogsWhile(widgetOf(third));
        ex("tabclose 2");
        waitUntil("Eclipse's question about other.txt's changes", TIMEOUT_MS, () -> !dialogs.isEmpty());
        settle();
        assertEquals(3, page().getEditorReferences().length, "Cancel: other.txt stays");

        ex("tabclose! 2");
        waitUntil("other.txt to close", TIMEOUT_MS, () -> page().getEditorReferences().length == 2);
        assertSame(third, page().getActiveEditor(), "the tab :tabclose was typed in stays in front");
        assertEquals(1, dialogs.size(), "no question for the !");
    }

    /**
     * {@code :tabonly}: the other editor tabs of this stack close. Eclipse asks once about the
     * changes it would lose (two clones of other.txt keep nothing when both close; answered Cancel
     * here, so they stay), but not about a clone of the tab that stays, whose changes stay there.
     */
    @Test
    void tabonlyClosesTheOtherTabsAskingOnceAboutChangesThatWouldBeLost() throws Exception {
        createFile("other.txt", "other\n");
        ex("tab split");
        ITextEditor clone = waitForNewEditor(editor, "a clone of test.txt as a tab");
        type(widgetOf(clone), "x");
        expectText(clone, "lpha\nbeta\ngamma\n");
        ex("tabedit other.txt");
        ITextEditor other = waitForNewEditor(clone, "other.txt as a tab");
        ex("tab split");
        ITextEditor otherClone = waitForNewEditor(other, "a clone of other.txt as a tab");
        type(widgetOf(otherClone), "x");
        expectText(otherClone, "ther\n");
        page().activate(editor);
        waitForActive(editor, "test.txt's first editor");
        assertEquals(4, page().getEditorReferences().length);

        List<String> dialogs = closeModalDialogsWhile(widget);
        ex("tabonly");
        waitUntil("Eclipse's question about other.txt's changes", TIMEOUT_MS, () -> !dialogs.isEmpty());
        settle();
        waitUntil("the clone of test.txt to close, unasked", TIMEOUT_MS, () -> page().getEditorReferences().length == 3);
        assertEquals(1, dialogs.size(), "one question for all");
        assertTrue(editor.isDirty(), "test.txt's change stays, in the tab that stays");
        waitForActive(editor, "test.txt in front");
    }

    /**
     * Tabs whose editors Eclipse has not made yet (as after a restart: {@code openEditors} makes
     * only the one it activates) close with {@code :tabclose N} and {@code :tabonly} without being
     * made: they hold no changes.
     */
    @Test
    void tabsNeverShownCloseWithoutBeingMade() throws Exception {
        IEditorInput[] inputs = new IEditorInput[3];
        String[] ids = new String[3];
        for (int i = 0; i < 3; i++) {
            inputs[i] = new FileEditorInput(createFile("lazy" + i + ".txt", "lazy\n"));
            ids[i] = TEXT_EDITOR;
        }
        // In test.txt's stack; only the first is made, as activated.
        IEditorReference[] lazy = page().openEditors(inputs, ids, null, IWorkbenchPage.MATCH_NONE, 0);
        ITextEditor first = (ITextEditor) lazy[0].getEditor(false);
        waitForActive(first, "lazy0.txt");
        assertNull(lazy[2].getEditor(false), "lazy2.txt's editor not made yet");
        int before = page().getEditorReferences().length;

        ex("tabclose $"); // lazy2.txt, the last tab
        waitUntil("lazy2.txt to close", TIMEOUT_MS, () -> page().getEditorReferences().length == before - 1);
        assertNull(lazy[1].getEditor(false), "lazy1.txt still not made");

        ex("tabonly");
        waitUntil("only lazy0.txt left in the stack", TIMEOUT_MS, () -> page().getEditorReferences().length == 1,
                () -> "; open: " + page().getEditorReferences().length);
        assertSame(first, page().getActiveEditor());
        editor = null; // test.txt closed with the others
    }

    /**
     * {@code :tabonly 2} keeps tab 2 and closes the others, the editor it was typed in too; tab 2
     * is then in front, with Neovim attached.
     */
    @Test
    void tabonlyNKeepsThatTabAndClosesThisOne() throws Exception {
        createFile("other.txt", "other\n");
        createFile("third.txt", "third\n");
        ex("tabedit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt as tab 2");
        ex("tabedit third.txt");
        waitForNewEditor(other, "third.txt as tab 3");

        ex("tabonly 2");
        waitUntil("only other.txt left", TIMEOUT_MS, () -> page().getEditorReferences().length == 1);
        waitForActive(other, "other.txt in front");
        type(widgetOf(other), "x");
        expectText(other, "ther\n");
        editor = null; // test.txt closed with the others
    }

    /** {@code :tabclose 2} of a tab that holds Eclipse's split halves closes both halves. */
    @Test
    void tabcloseOfATabWithEclipsesHalvesClosesBothHalves() throws Exception {
        createFile("other.txt", "other\n");
        ex("tabedit other.txt");
        ITextEditor other = waitForNewEditor(editor, "other.txt as tab 2");
        Activator.getDefault().getPreferenceStore().setValue(PreferenceConstants.ECLIPSE_SPLITS, true);
        toggleSplitEditor(true);
        waitUntil("other.txt's second half", TIMEOUT_MS, () -> page().getEditorReferences().length == 3);
        page().activate(editor);
        waitForActive(editor, "test.txt, tab 1");

        ex("tabclose 2");
        waitUntil("both halves of other.txt to close", TIMEOUT_MS, () -> page().getEditorReferences().length == 1,
                () -> "; open: " + page().getEditorReferences().length);
        assertSame(editor, page().getActiveEditor());
        assertNull(page().findEditor(other.getEditorInput()), "no half of other.txt left");
    }
}
