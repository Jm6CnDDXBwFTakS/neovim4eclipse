// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.PinnedPlugins;

/**
 * File trees in their own float mode, as README and USER_GUIDE recommend in Eclipse: nvim-tree.lua
 * ({@code view.float.enable}) and neo-tree.nvim ({@code window.position = 'float'}), at the
 * releases pinned and vetted in {@code releng/test-plugins.properties}. Their default window, a
 * split on the left that holds no file, is closed in Eclipse like any such split; their float is
 * drawn over the editor like any floating window that takes the keyboard (Neovim's cursor in it,
 * the editor's caret hidden). Enter on a file opens that file's editor and the tree's float goes
 * (no window of Neovim's shows the tree, and nothing is drawn over the new editor); {@code q}
 * closes the float and leaves the editor as it was. The Enter tests open the tree as a user
 * would, with its command typed on the {@code :} line, on the editor's working folder (the
 * project's, window-local): {@code :NvimTreeOpen}, and {@code :Neotree dir=.}, as USER_GUIDE
 * says, since a bare {@code :Neotree} opens the tab's folder, Neovim's global one; the {@code q}
 * tests through the Lua API, on the project's folder. The trees run with git off. Neither starts a program, also not
 * by the time the test's editors closed ({@link PinnedPlugins#REFUSE_ALL_PROGRAMS}). Skipped
 * without the plug-ins ({@link PinnedPlugins#HOW}).
 *
 * <p>A tree's setup acts on the whole Neovim, which the UI tests share (its autocommands, its
 * commands, netrw's place), so each test ends with <em>Restart Neovim</em>
 * ({@code restartNeovimAfterThisTest}), after closing the editors it opened.
 */
class FileTreesEndToEndTest extends EndToEndTestBase {

    /** Whether this test loaded a tree, so that its Neovim is replaced afterwards. */
    private boolean loaded;

    /** The {@code filetype} of the tree's buffer: {@code NvimTree} or {@code neo-tree}. */
    private String filetype;

    @BeforeEach
    void createFile() throws CoreException {
        project.getFile("open-me.txt").create(new ByteArrayInputStream("one\ntwo\n".getBytes(StandardCharsets.UTF_8)),
                true, null);
    }

    /**
     * Closes the test's editors, reads which programs the tree asked for until then (a debounced
     * event or the editors closing may come after the test's own check), and restarts Neovim
     * whatever happened, so that neither the tree nor the refusal reaches the next test.
     */
    @AfterEach
    void restartNeovim() {
        if (!loaded) {
            return; // skipped: nothing was loaded
        }
        Object refused = null;
        NeovimSession fresh;
        try {
            closeEditorsButTestTxt();
            settle();
            refused = SessionProbe.lua(session, PinnedPlugins.PROGRAMS_REFUSED);
        } finally {
            fresh = restartNeovimAfterThisTest();
        }
        assertEquals("", refused, "the tree asked to start no program, up to its editors closed");
        assertEquals(true, SessionProbe.lua(fresh,
                "return package.loaded['nvim-tree'] == nil and package.loaded['neo-tree'] == nil"),
                "the next test's Neovim never loaded a tree");
    }

    /** nvim-tree's float: Enter on open-me.txt opens its editor, and the float goes. */
    @Test
    void enterInNvimTreesFloatOpensTheFilesEditor() {
        openNvimTree(true);
        enterOnOpenMe();
    }

    /** nvim-tree's float: {@code q} closes it, and the editor keeps its text and gets its caret back. */
    @Test
    void qClosesNvimTreesFloat() {
        openNvimTree(false);
        qCloses();
    }

    /** neo-tree's float: Enter on open-me.txt opens its editor, and the float goes. */
    @Test
    void enterInNeoTreesFloatOpensTheFilesEditor() {
        openNeoTree(true);
        enterOnOpenMe();
    }

    /** neo-tree's float: {@code q} closes it, and the editor keeps its text and gets its caret back. */
    @Test
    void qClosesNeoTreesFloat() {
        openNeoTree(false);
        qCloses();
    }

    /**
     * Loads nvim-tree in its float mode and opens it on the project's folder: {@code typed}, with
     * {@code :NvimTreeOpen} on the {@code :} line (the editor's working folder), else through its API.
     */
    private void openNvimTree(boolean typed) {
        Optional<Path> tree = PinnedPlugins.find("nvim-tree");
        assumeTrue(tree.isPresent(), "nvim-tree is not fetched at its pinned commit: " + PinnedPlugins.HOW);
        loaded = true;
        SessionProbe.lua(session, PinnedPlugins.loadNvimTree(tree.get()) + " return 0");
        if (typed) {
            runCommandLine(widget, "NvimTreeOpen");
        } else {
            SessionProbe.lua(session, PinnedPlugins.openNvimTree(folder()) + " return 0");
        }
        waitForTree("NvimTree");
    }

    /**
     * Loads neo-tree, with nui and plenary, in its float mode and opens it on the project's folder:
     * {@code typed}, with {@code :Neotree dir=.} on the {@code :} line (the editor's working
     * folder; a bare {@code :Neotree} would open the tab's), else through its API.
     */
    private void openNeoTree(boolean typed) {
        Optional<Path> nui = PinnedPlugins.find("nui");
        Optional<Path> plenary = PinnedPlugins.find("plenary");
        Optional<Path> tree = PinnedPlugins.find("neo-tree");
        assumeTrue(nui.isPresent() && plenary.isPresent() && tree.isPresent(),
                "neo-tree, nui or plenary is not fetched at its pinned commit: " + PinnedPlugins.HOW);
        loaded = true;
        SessionProbe.lua(session, PinnedPlugins.loadNeoTree(nui.get(), plenary.get(), tree.get()) + " return 0");
        if (typed) {
            runCommandLine(widget, "Neotree dir=.");
        } else {
            SessionProbe.lua(session, PinnedPlugins.openNeoTree(folder()) + " return 0");
        }
        waitForTree("neo-tree");
    }

    /**
     * Waits until the tree's float is drawn over the editor listing open-me.txt, with Neovim's
     * cursor in it and the editor's caret hidden, and checks that the keyboard is the tree's (its
     * buffer's {@code filetype} is {@code filetype}).
     */
    private void waitForTree(String filetype) {
        this.filetype = filetype;
        waitUntil("the tree's float drawn listing open-me.txt, with Neovim's cursor, the caret hidden", TIMEOUT_MS,
                () -> {
                    settle();
                    return pluginFloats().stream()
                            .anyMatch(c -> rowsOf(c.grid()).contains("open-me.txt") && c.grid().cursorRow() >= 0)
                            && widget.getCaret() == null;
                }, () -> "; filetype " + SessionProbe.lua(session, "return vim.bo.filetype") + "; cwd "
                        + SessionProbe.lua(session, "return vim.fn.getcwd()") + "; refused '"
                        + SessionProbe.lua(session, PinnedPlugins.PROGRAMS_REFUSED) + "'; buffer "
                        + SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines(0, 0, 5, false), '|')")
                        + "; messages " + SessionProbe.lua(session, "return vim.fn.execute('messages')") + "; drawn "
                        + drawn());
        assertEquals(filetype, SessionProbe.lua(session, "return vim.bo.filetype"), "the tree has the keyboard");
    }

    /**
     * Puts Neovim's cursor on the tree's line of open-me.txt, types Enter on the editor, and waits
     * for open-me.txt's editor in front, with the file's text, the tree's float gone.
     */
    private void enterOnOpenMe() {
        String text = document.get();
        assertEquals(true, SessionProbe.lua(session, "return vim.fn.search('open-me\\\\.txt') > 0"),
                "the tree has a line of open-me.txt");
        settle();
        type(widget, "\r");
        waitUntil("open-me.txt's editor in front, the tree's float gone", TIMEOUT_MS, () -> {
            settle();
            return page().getActiveEditor() instanceof ITextEditor active && active != editor
                    && "open-me.txt".equals(active.getEditorInput().getName()) && pluginFloats().isEmpty()
                    && !treeShown();
        }, () -> "; editors " + editors() + "; drawn " + drawn());
        ITextEditor opened = (ITextEditor) page().getActiveEditor();
        waitForAttach(opened, "open-me.txt");
        assertEquals(List.of(), pluginFloats(widgetOf(opened)), "nothing drawn over open-me.txt's editor");
        assertEquals("one\ntwo\n", documentOf(opened).get(), "the file's text");
        assertEquals(text, document.get(), "the editor the tree was opened over kept its text");
        assertEquals("", SessionProbe.lua(session, PinnedPlugins.PROGRAMS_REFUSED), "the tree asked to start no program");
    }

    /** Types {@code q} on the editor and waits for the tree's float gone and the caret back. */
    private void qCloses() {
        String text = document.get();
        type(widget, "q");
        waitUntil("the tree's float gone, the caret back", TIMEOUT_MS, () -> {
            settle();
            return pluginFloats().isEmpty() && widget.getCaret() != null && !treeShown();
        }, () -> "; drawn " + drawn());
        assertEquals(text, document.get(), "the editor kept its text");
        assertEquals("", SessionProbe.lua(session, PinnedPlugins.PROGRAMS_REFUSED), "the tree asked to start no program");
    }

    /**
     * Whether a window of Neovim's shows the tree's buffer: asked of Neovim itself, since the
     * editor's drawing shows only the windows over one editor.
     */
    private boolean treeShown() {
        return Boolean.TRUE.equals(SessionProbe.lua(session, "for _, w in ipairs(vim.api.nvim_list_wins()) do"
                + " if vim.bo[vim.api.nvim_win_get_buf(w)].filetype == '" + filetype + "' then return true end"
                + " end return false"));
    }

    private Path folder() {
        return project.getLocation().toFile().toPath();
    }

    /** The open editors' names: for a failure's message. */
    private static List<String> editors() {
        List<String> names = new ArrayList<>();
        for (IEditorReference reference : page().getEditorReferences()) {
            names.add(reference.getName());
        }
        return names;
    }

    /** The rows of every plug-in float drawn over the editor: for a failure's message. */
    private String drawn() {
        StringBuilder all = new StringBuilder();
        pluginFloats().forEach(c -> all.append(rowsOf(c.grid())).append("---\n"));
        return all.toString();
    }
}
