// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.core.resources.IFile;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotationModel;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;

/**
 * Folding with Neovim's {@code z} commands in an editor that folds (docs/design/FOLDING.md), here
 * {@link TestFoldingEditor}, so that no Java tooling is needed: Neovim's {@code zc} and {@code zo}
 * collapse and expand Eclipse's folds, a fold collapsed in Eclipse is closed in Neovim, {@code j}
 * steps over a closed fold, and an editor that cannot fold turns Neovim's folding off. The parts are
 * tested on their own in {@code FoldRegionsTest}, the fold specs ({@code folds_spec.lua} and beside
 * it) and {@code FoldMirrorTest}.
 */
class FoldingEndToEndTest extends EndToEndTestBase {

    /** Folds: 1-9 (the class), 2-5 (m) and 6-8 (n). */
    private static final String SOURCE = """
            class A {
              void m() {
                one
                two
              }
              void n() {
                three
              }
            }
            after
            """;

    private ITextEditor foldEditor;
    private StyledText foldWidget;

    @BeforeEach
    void openFoldingEditor() throws Exception {
        IFile file = project.getFile("A.fold");
        file.create(new ByteArrayInputStream(SOURCE.getBytes(StandardCharsets.UTF_8)), true, null);
        foldEditor = (ITextEditor) IDE.openEditor(page(), file, "io.github.jm6cnddxbwftaks.neovim4eclipse.tests.foldingEditor", true);
        foldWidget = widgetOf(foldEditor);
        waitUntil("Neovim to attach to the folding editor", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == foldEditor && !c.isClosed();
        });
        waitUntil("the folds in Neovim", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.b.neovim4eclipse_folds == true")));
        settle();
    }

    @AfterEach
    void closeFoldingEditor() {
        if (foldEditor != null) {
            foldEditor.getSite().getPage().closeEditor(foldEditor, false);
        }
    }

    /** The fold annotation starting on {@code line1} (1-based). */
    private ProjectionAnnotation foldOn(int line1) {
        return foldOn(foldEditor, line1);
    }

    /** The fold annotation starting on {@code line1} (1-based) in {@code target}. */
    private static ProjectionAnnotation foldOn(ITextEditor target, int line1) {
        ProjectionAnnotationModel model = model(target);
        try {
            int offset = documentOf(target).getLineOffset(line1 - 1);
            for (Iterator<Annotation> it = model.getAnnotationIterator(); it.hasNext();) {
                Annotation annotation = it.next();
                Position position = model.getPosition(annotation);
                if (annotation instanceof ProjectionAnnotation fold && position != null && position.getOffset() == offset) {
                    return fold;
                }
            }
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("no fold on line " + line1);
    }

    private ProjectionAnnotationModel model() {
        return model(foldEditor);
    }

    private static ProjectionAnnotationModel model(ITextEditor target) {
        ISourceViewer viewer = (ISourceViewer) target.getAdapter(org.eclipse.jface.text.ITextOperationTarget.class);
        return ((ProjectionViewer) viewer).getProjectionAnnotationModel();
    }

    /** Eclipse's caret line, 1-based. */
    private int caretLine() {
        return ((ITextSelection) foldEditor.getSelectionProvider().getSelection()).getStartLine() + 1;
    }

    private boolean closedInNeovim(int line1) {
        Object start = SessionProbe.lua(session, "return vim.fn.foldclosed(" + line1 + ")");
        return start instanceof Number n && n.intValue() == line1;
    }

    /** The number of the fold list Neovim keeps for the folding editor's buffer. */
    private Object foldListInNeovim() {
        return SessionProbe.lua(session, "for _, b in ipairs(vim.api.nvim_list_bufs()) do "
                + "if vim.fs.basename(vim.api.nvim_buf_get_name(b)) == 'A.fold' then "
                + "return vim.b[b].neovim4eclipse_folds_list end end");
    }

    /**
     * A reconcile and {@code zc} in the same UI turn: the reconcile's list, sent after the keys,
     * names the method open, and the report of the {@code zc} names the list before and is dropped.
     * The method was not changed in Eclipse, so the list keeps Neovim's state: it stays closed in
     * Neovim, and Eclipse, told at once, collapses it too.
     */
    @Test
    void aZcTypedAsEclipseReconcilesStaysClosed() {
        typeSlowly(foldWidget, "2G");
        settle();
        model().removeAnnotation(foldOn(6)); // the reconcile's change: its send waits for this UI turn
        UiTestSupport.type(foldWidget, "zc"); // the keys go first
        settle();
        waitUntil("Eclipse to follow the zc", TIMEOUT_MS, () -> foldOn(2).isCollapsed());
        assertEquals(true, closedInNeovim(2), "the zc stays");
    }

    /**
     * Folds Eclipse changes while the command-line window ({@code q:}) is open do not reach Neovim,
     * whose window shows that window's buffer then; Neovim keeps the list before. The first report
     * about it once {@code q:} is closed has the folds sent again, so Eclipse follows {@code zc}
     * again. Example: {@code 3dd} then {@code q:} in the Generic Editor, whose reconcile comes a
     * moment later.
     */
    @Test
    void foldsChangedWhileQColonIsOpenReachNeovimOnceItIsClosed() {
        typeSlowly(foldWidget, "2G");
        typeSlowly(foldWidget, "q:");
        waitUntil("q: open", TIMEOUT_MS, session::isCommandWindowOpen);
        settle();
        Object listBefore = foldListInNeovim();
        model().removeAnnotation(foldOn(6)); // as a reconcile would: the fold of n is gone
        settle();
        assertEquals(listBefore, foldListInNeovim(), "Neovim skipped the new list while q: was open");
        session.closeCommandWindowAsync();
        waitUntil("q: closed", TIMEOUT_MS, () -> !session.isCommandWindowOpen());
        settle();

        typeSlowly(foldWidget, "zc");
        waitUntil("m collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(2).isCollapsed(),
                () -> "; Neovim: " + (closedInNeovim(2) ? "closed" : "open"));
        assertEquals(true, closedInNeovim(2), "and still closed in Neovim");
    }

    @Test
    void zcCollapsesTheFoldInEclipseAndJStepsOverIt() {
        typeSlowly(foldWidget, "2Gzc");
        waitUntil("m collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(2).isCollapsed());

        typeSlowly(foldWidget, "j");
        waitUntil("the caret after the fold", TIMEOUT_MS, () -> caretLine() == 6, () -> "; it is on line " + caretLine());
    }

    /**
     * {@code V} onto a closed fold: Neovim selects the whole fold, and the editor's selection, which
     * its commands (Toggle Comment, Copy, Shift Right) act on, takes in the same lines, the fold still
     * collapsed (FoldMirror.afterFoldOffset).
     */
    @Test
    void aVisualSelectionOntoAClosedFoldTakesInItsLines() {
        typeSlowly(foldWidget, "6Gzc");
        waitUntil("n collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(6).isCollapsed());

        typeSlowly(foldWidget, "5GVj");
        try {
            waitUntil("lines 5-8 selected in Eclipse", TIMEOUT_MS, () -> {
                ITextSelection selection = (ITextSelection) foldEditor.getSelectionProvider().getSelection();
                return selection.getStartLine() == 4 && selection.getEndLine() == 7;
            }, () -> {
                ITextSelection selection = (ITextSelection) foldEditor.getSelectionProvider().getSelection();
                return "; Eclipse selects lines " + (selection.getStartLine() + 1) + "-" + (selection.getEndLine() + 1)
                        + ", Neovim " + SessionProbe.lua(session, "return vim.fn.line('v') .. '-' .. vim.fn.line('.')");
            });
            assertEquals(true, foldOn(6).isCollapsed(), "n still collapsed");
        } finally {
            UiTestSupport.escape(foldWidget); // out of visual mode, also when the selection was wrong
        }
    }

    /**
     * The top line comes from Neovim in document lines; the editor's viewer converts them to the
     * widget's, which leave out a collapsed fold's hidden lines (docs/design/VIEWPORT.md, 3.4).
     */
    @Test
    void ctrlEStepsTheEditorsTopLineOverAClosedFold() throws Exception {
        String text = SOURCE + IntStream.rangeClosed(1, 200).mapToObj(i -> "line " + i).collect(Collectors.joining("\n", "", "\n"));
        IFile file = project.getFile("Long.fold");
        file.create(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), true, null);
        ITextEditor longEditor = (ITextEditor) IDE.openEditor(page(), file, "io.github.jm6cnddxbwftaks.neovim4eclipse.tests.foldingEditor", true);
        try {
            StyledText longWidget = widgetOf(longEditor);
            waitForAttach(longEditor, "Long.fold");
            waitUntil("the folds in Neovim", TIMEOUT_MS,
                    () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.b.neovim4eclipse_folds == true")));
            typeSlowly(longWidget, "2Gzc");
            waitUntil("m closed in Neovim", TIMEOUT_MS, () -> closedInNeovim(2));
            ITextViewer viewer = longEditor.getAdapter(ITextViewer.class);
            typeSlowly(longWidget, "gg");
            session.inputAsync("<C-e>"); // top line 2, the closed fold m
            session.inputAsync("<C-e>"); // top line 6: Neovim steps over the fold's lines 3 to 5
            waitUntil("line 6 at the editor's top", TIMEOUT_MS, () -> viewer.getTopIndex() == 5,
                    () -> "; the editor's top line is " + (viewer.getTopIndex() + 1) + ", Neovim's "
                            + SessionProbe.lua(session, "return vim.fn.line('w0')"));
            assertEquals(2, longWidget.getTopIndex(), "the widget's line 3: lines 3 to 5 are hidden under line 2");
        } finally {
            longEditor.getSite().getPage().closeEditor(longEditor, false);
        }
    }

    /**
     * A fold closed in Neovim with no key, as a plug-in's timer closes one: the fold module's redraw
     * trigger tells Eclipse, which collapses it without waiting for the next key
     * (docs/design/FOLDING.md, 3.2).
     */
    @Test
    void aFoldATimerClosesCollapsesInEclipseWithoutAKey() {
        typeSlowly(foldWidget, "1G");
        SessionProbe.lua(session, "vim.defer_fn(function() vim.cmd('6foldclose') end, 50) return true");
        waitUntil("n collapsed in Eclipse, no key typed", TIMEOUT_MS, () -> foldOn(6).isCollapsed(),
                () -> "; Neovim: " + (closedInNeovim(6) ? "closed" : "open"));
    }

    /**
     * A fold collapsed with the ruler and {@code V} typed in the same moment: the keys reach Neovim
     * before the fold, so Neovim's selection grows to the fold's end once the fold arrives, with no
     * key after it. The redraw trigger brings that selection to Eclipse.
     */
    @Test
    void aSelectionThatGrowsWhenAFoldArrivesReachesEclipseWithoutAKey() {
        typeSlowly(foldWidget, "1G");
        model().collapse(foldOn(2)); // as the ruler's minus does
        session.inputAsync("Vj");
        try {
            waitUntil("lines 1-5 selected in Eclipse", TIMEOUT_MS, () -> {
                ITextSelection selection = (ITextSelection) foldEditor.getSelectionProvider().getSelection();
                return selection.getStartLine() == 0 && selection.getEndLine() == 4;
            }, () -> {
                ITextSelection selection = (ITextSelection) foldEditor.getSelectionProvider().getSelection();
                return "; Eclipse selects lines " + (selection.getStartLine() + 1) + "-" + (selection.getEndLine() + 1)
                        + ", Neovim " + SessionProbe.lua(session, "return vim.fn.line('v') .. '-' .. vim.fn.line('.')");
            });
        } finally {
            UiTestSupport.escape(foldWidget);
        }
    }

    @Test
    void zoExpandsItAgain() {
        typeSlowly(foldWidget, "2Gzc");
        waitUntil("m collapsed", TIMEOUT_MS, () -> foldOn(2).isCollapsed());
        typeSlowly(foldWidget, "zo");
        waitUntil("m expanded", TIMEOUT_MS, () -> !foldOn(2).isCollapsed());
        typeSlowly(foldWidget, "j");
        waitUntil("the caret inside m", TIMEOUT_MS, () -> caretLine() == 3, () -> "; it is on line " + caretLine());
    }

    @Test
    void aFoldCollapsedInEclipseIsClosedInNeovimAndJStepsOverIt() throws Exception {
        typeSlowly(foldWidget, "6G");
        model().collapse(foldOn(2)); // as the ruler's minus does
        waitUntil("m closed in Neovim", TIMEOUT_MS, () -> closedInNeovim(2));

        typeSlowly(foldWidget, "gg");
        typeSlowly(foldWidget, "jj");
        waitUntil("the caret on n, past the closed m", TIMEOUT_MS, () -> caretLine() == 6,
                () -> "; it is on line " + caretLine());
    }

    @Test
    void zMCollapsesTheClassAndZoShowsTheMethodsAsTheyWere() {
        model().collapse(foldOn(6)); // n collapsed in Eclipse, m open
        waitUntil("n closed in Neovim", TIMEOUT_MS, () -> closedInNeovim(6));
        typeSlowly(foldWidget, "zM");
        waitUntil("the class collapsed", TIMEOUT_MS, () -> foldOn(1).isCollapsed());
        typeSlowly(foldWidget, "ggzo");
        waitUntil("the class expanded", TIMEOUT_MS, () -> !foldOn(1).isCollapsed());
        // zM closed every fold in Neovim, the methods too: Neovim reports them after zo.
        waitUntil("both methods collapsed", TIMEOUT_MS, () -> foldOn(2).isCollapsed() && foldOn(6).isCollapsed());
    }

    /**
     * The Generic Editor (where {@code .txt} files open since Eclipse 4.36) ignores a collapse of a
     * fold its ruler has not painted (FoldMirror, "Folds Eclipse refuses"), and the ruler never paints
     * a fold far below the screen. {@code zM} in a long file closes both folds in Neovim, and the
     * plug-in collapses both in Eclipse too, the far one through its paint gate ({@link FoldPaintGate}).
     */
    @Test
    void zMInTheGenericEditorCollapsesEveryFold() throws Exception {
        String text = "near\n  a\n  b\n"
                + IntStream.rangeClosed(1, 400).mapToObj(i -> "x " + i).collect(Collectors.joining("\n", "", "\n"))
                + "far\n  c\n  d\nend\n";
        int far = 404;
        IFile file = project.getFile("indent.txt");
        file.create(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), true, null);
        ITextEditor generic = (ITextEditor) IDE.openEditor(page(), file, "org.eclipse.ui.genericeditor.GenericEditor", true);
        try {
            waitForAttach(generic, "indent.txt");
            waitUntil("both folds in Neovim", TIMEOUT_MS, () -> Boolean.TRUE.equals(SessionProbe.lua(session,
                    "return vim.fn.foldlevel(2) > 0 and vim.fn.foldlevel(" + (far + 1) + ") > 0")));
            // Neovim's own record of zM: the closed folds it reports, as the User autocommand sees them.
            SessionProbe.lua(session, """
                    _G.zm_seen = false
                    vim.api.nvim_create_autocmd('User', { pattern = 'Neovim4EclipseFolds',
                      callback = function(ev)
                        if #ev.data.closed == 2 then
                          _G.zm_seen = true
                          return true -- deletes the autocommand
                        end
                      end })
                    return true
                    """);

            typeSlowly(widgetOf(generic), "zM");
            waitUntil("zM closing both folds in Neovim", TIMEOUT_MS,
                    () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return _G.zm_seen")));
            for (int line : new int[] { 1, far }) {
                waitUntil("the fold on line " + line + " closed in both", TIMEOUT_MS,
                        () -> closedInNeovim(line) && foldOn(generic, line).isCollapsed(),
                        () -> "; Neovim: " + (closedInNeovim(line) ? "closed" : "open") + ", Eclipse: "
                                + (foldOn(generic, line).isCollapsed() ? "collapsed" : "expanded"));
            }
        } finally {
            generic.getSite().getPage().closeEditor(generic, false);
        }
    }

    /**
     * {@code dd} on a fold's last line shrinks the fold in both, and the Generic Editor's reconcile
     * sends nothing new: its folds moved with the text. The fold's mark in Neovim still ends at the
     * old last line, so a {@code zc} there was taken as no fold closed, and Eclipse stayed expanded.
     * Neovim's fold on the mark's first line now decides.
     */
    @Test
    void zcOnAFoldWhoseLastLineWasDeletedCollapsesItInEclipse() throws Exception {
        IFile file = project.getFile("shrink.txt");
        file.create(new ByteArrayInputStream("alpha\n  a1\n  a2\n  a3\nbeta\n  b1\nend\n".getBytes(StandardCharsets.UTF_8)),
                true, null);
        ITextEditor generic = (ITextEditor) IDE.openEditor(page(), file, "org.eclipse.ui.genericeditor.GenericEditor", true);
        try {
            waitForAttach(generic, "shrink.txt");
            waitUntil("the fold in Neovim", TIMEOUT_MS,
                    () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.fn.foldlevel(2) > 0")));
            StyledText widget = widgetOf(generic);
            typeSlowly(widget, "4Gdd");
            waitUntil("the line gone in Eclipse", TIMEOUT_MS, () -> !documentOf(generic).get().contains("a3"));
            typeSlowly(widget, "1Gzc");
            waitUntil("the fold collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(generic, 1).isCollapsed(),
                    () -> "; Neovim: " + (closedInNeovim(1) ? "closed" : "open"));
        } finally {
            generic.getSite().getPage().closeEditor(generic, false);
        }
    }

    /**
     * A line Eclipse replaces at a fold's start or end (Find/Replace, a refactoring) reaches Neovim
     * as a replaced line, which moves Neovim's fold its own way: the start moved the fold's mark to
     * the next line, the end shrank the fold (1-4 became 1-3). The Generic Editor sends no new folds
     * after it, so the plug-in sends them again after the push: the fold is 1-4 in both, and
     * {@code zc} collapses it in Eclipse too.
     */
    @Test
    void aFoldWhoseFirstOrLastLineEclipseReplacedStaysTheSameInNeovim() throws Exception {
        IFile file = project.getFile("edges.txt");
        file.create(new ByteArrayInputStream("alpha\n  a1\n  a2\n  a3\nbeta\n  b1\nend\n".getBytes(StandardCharsets.UTF_8)),
                true, null);
        ITextEditor generic = (ITextEditor) IDE.openEditor(page(), file, "org.eclipse.ui.genericeditor.GenericEditor", true);
        try {
            waitForAttach(generic, "edges.txt");
            StyledText widget = widgetOf(generic);
            String fold14 = " and vim.fn.foldlevel(4) == 1 and vim.fn.foldlevel(5) == 1 and vim.fn.foldlevel(1) == 1";
            waitUntil("the fold 1-4 in Neovim", TIMEOUT_MS,
                    () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return true" + fold14)));
            for (int line : new int[] { 1, 4 }) {
                IDocument document = documentOf(generic);
                IRegion region = document.getLineInformation(line - 1);
                String text = document.get(region.getOffset(), region.getLength()).toUpperCase(Locale.ROOT);
                document.replace(region.getOffset(), region.getLength(), text);
                waitUntil("line " + line + " replaced, and the fold 1-4 again in Neovim", TIMEOUT_MS,
                        () -> Boolean.TRUE.equals(SessionProbe.lua(session,
                                "return vim.fn.getline(" + line + ") == '" + text + "'" + fold14)));
                typeSlowly(widget, "1Gzc");
                waitUntil("the fold collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(generic, 1).isCollapsed(),
                        () -> "; Neovim: " + (closedInNeovim(1) ? "closed" : "open"));
                typeSlowly(widget, "zo");
                waitUntil("the fold expanded in Eclipse", TIMEOUT_MS, () -> !foldOn(generic, 1).isCollapsed());
            }
        } finally {
            generic.getSite().getPage().closeEditor(generic, false);
        }
    }

    /**
     * A plug-in's {@code :edit!} (one that reloads files after a {@code git checkout}) keeps the text
     * but deletes every manual fold in the window and moves the fold marks past the buffer's end:
     * the method collapsed in Eclipse showed open in Neovim, and {@code zc} found no fold. The folds
     * go again after the reload, with Eclipse's states. Run from a key, as a plug-in's mapping
     * runs it: the key's report, read after the reload, opened the method in Eclipse too.
     */
    @Test
    void aPluginsEditBangKeepsTheFoldsInNeovim() {
        typeSlowly(foldWidget, "2Gzc");
        waitUntil("m collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(2).isCollapsed());
        SessionProbe.lua(session, "vim.keymap.set('n', ',e', '<Cmd>edit!<CR>', { buf = 0 }) return true");
        typeSlowly(foldWidget, ",e");
        // The re-attach after the reload sends the whole buffer, which the document takes on the UI
        // thread: let it run before this thread waits on Neovim again.
        settle();
        waitUntil("the folds back in Neovim, m closed", TIMEOUT_MS, () -> Boolean.TRUE.equals(SessionProbe.lua(session,
                "return vim.fn.foldclosed(2) == 2 and vim.fn.foldclosedend(2) == 5 and vim.fn.foldlevel(7) == 2")));
        assertEquals(true, foldOn(2).isCollapsed(), "m still collapsed in Eclipse");
        typeSlowly(foldWidget, "6Gzc");
        waitUntil("n collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(6).isCollapsed(),
                () -> "; Neovim: " + (closedInNeovim(6) ? "closed" : "open"));
    }

    /**
     * A plug-in that reloads every buffer (after a {@code git checkout}) reloads this one while
     * another editor is in front: Neovim's folds in its window are gone and the fold marks moved
     * past the buffer's end, and no send follows (it is not the editor's buffer). When this editor
     * is in front again, its new fold mirror's first send carries Eclipse's states, so m is closed
     * in Neovim again and stays collapsed in Eclipse.
     */
    @Test
    void aFoldCollapsedInAnEditorReloadedBehindAnotherStaysCollapsed() {
        typeSlowly(foldWidget, "2Gzc");
        waitUntil("m collapsed in Eclipse", TIMEOUT_MS, () -> foldOn(2).isCollapsed());
        Object bufnr = SessionProbe.lua(session, "return vim.api.nvim_get_current_buf()");
        page().activate(editor);
        waitUntil("Neovim in test.txt", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == editor && !c.isClosed();
        });
        waitUntil("Neovim's window on test.txt", TIMEOUT_MS, () -> Boolean.TRUE.equals(
                SessionProbe.lua(session, "return vim.api.nvim_get_current_buf() ~= " + bufnr)));
        SessionProbe.lua(session, "vim.api.nvim_buf_call(" + bufnr + ", function() vim.cmd('edit!') end) return true");
        settle();
        assertEquals("-1 0", SessionProbe.lua(session, "local w = vim.fn.win_findbuf(" + bufnr + ")[1]"
                + " return vim.api.nvim_win_call(w, function() return vim.fn.foldclosed(2) .. ' ' .. vim.fn.foldlevel(7) end)"),
                "the reload took the folds in A.fold's window");
        page().activate(foldEditor);
        waitUntil("Neovim back in A.fold", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == foldEditor && !c.isClosed();
        });
        waitUntil("m closed in Neovim again", TIMEOUT_MS, () -> closedInNeovim(2),
                () -> "; Eclipse: " + (foldOn(2).isCollapsed() ? "collapsed" : "expanded"));
        settle();
        assertEquals(true, foldOn(2).isCollapsed(), "m still collapsed in Eclipse");
        assertEquals(2, ((Number) SessionProbe.lua(session, "return vim.fn.foldlevel(7)")).intValue(), "n is there too");
    }

    /** Whether a fold made by hand starts on {@code line1}. */
    private boolean handFoldOn(int line1) {
        try {
            return foldOn(line1) instanceof FoldMirror.HandFold;
        } catch (AssertionError none) {
            return false;
        }
    }

    /**
     * {@code zf} makes a fold in Eclipse, collapsed, which Neovim closes too, with Eclipse's caret on
     * it; {@code zd} deletes it in both; {@code zd} on a fold the editor made deletes nothing and says
     * why in Neovim's line (docs/design/FOLDING.md, 3.5).
     */
    @Test
    void zfMakesAFoldInBothAndZdDeletesItButNotTheEditorsOwn() {
        typeSlowly(foldWidget, "3Gzfj"); // "one" and "two", inside m
        waitUntil("a hand fold on lines 3-4, collapsed in Eclipse and closed in Neovim", TIMEOUT_MS,
                () -> handFoldOn(3) && foldOn(3).isCollapsed() && closedInNeovim(3),
                () -> "; Eclipse: " + (handFoldOn(3) ? "a hand fold" : "none") + ", Neovim: "
                        + SessionProbe.lua(session, "return vim.fn.foldclosed(3) .. '-' .. vim.fn.foldclosedend(3)"));
        assertEquals(4, ((Number) SessionProbe.lua(session, "return vim.fn.foldclosedend(3)")).intValue());
        waitUntil("Eclipse's caret on the fold's line", TIMEOUT_MS, () -> caretLine() == 3, () -> "; caret on " + caretLine());

        typeSlowly(foldWidget, "zd");
        waitUntil("the hand fold gone from both", TIMEOUT_MS,
                () -> !handFoldOn(3) && ((Number) SessionProbe.lua(session, "return vim.fn.foldlevel(3)")).intValue() == 2,
                () -> "; Neovim's level on line 3: " + SessionProbe.lua(session, "return vim.fn.foldlevel(3)"));

        typeSlowly(foldWidget, "2Gzd");
        waitUntil("the reason in Neovim's line", TIMEOUT_MS,
                () -> shownText().contains("zd: " + HandFolds.ECLIPSE_FOLD), () -> "; Neovim shows " + shownText());
        assertEquals(2, ((Number) SessionProbe.lua(session, "return vim.fn.foldlevel(3)")).intValue(), "m is still a fold");
    }

    /**
     * A hand fold collapsed around Neovim's cursor: the cursor's line is hidden in both, and Eclipse's
     * caret comes to the fold's line, as Neovim shows its cursor there. The redraw after the fold
     * arrives in Neovim tells Eclipse, whose read brings the cursor (docs/design/FOLDING.md, 3.1).
     */
    @Test
    void aHandFoldAroundTheCursorPutsTheCaretOnItsLine() {
        typeSlowly(foldWidget, "4G:3,4fold\r");
        waitUntil("a hand fold on lines 3-4, collapsed in Eclipse and closed in Neovim", TIMEOUT_MS,
                () -> handFoldOn(3) && foldOn(3).isCollapsed() && closedInNeovim(3),
                () -> "; Eclipse: " + (handFoldOn(3) ? "hand fold, collapsed " + foldOn(3).isCollapsed() : "none")
                        + ", caret " + caretLine() + "; Neovim: " + SessionProbe.lua(session, "return vim.fn.foldclosed(3) .. ' ' .. vim.v.errmsg .. ' | '"
                        + " .. vim.fn.execute('messages') .. ' | ' .. vim.fn.histget(':', -1)"));
        waitUntil("Eclipse's caret on the fold's line", TIMEOUT_MS, () -> caretLine() == 3, () -> "; caret on " + caretLine());
        assertEquals(4, ((Number) SessionProbe.lua(session, "return vim.fn.line('.')")).intValue(), "Neovim's cursor stays");
    }

    /**
     * {@code :fold} during {@code zn} keeps folding off, as Vim's does: the new fold shows open in
     * Eclipse too (Eclipse makes it collapsed, and Neovim's answer expands it), and {@code zi} shows
     * it closed in both, with the fold closed before {@code zn} (docs/design/FOLDING.md, 3.5).
     */
    @Test
    void aFoldMadeWithColonFoldDuringZnShowsOpenUntilZi() {
        typeSlowly(foldWidget, "6Gzc");
        waitUntil("n collapsed", TIMEOUT_MS, () -> foldOn(6).isCollapsed());
        typeSlowly(foldWidget, "zn");
        waitUntil("every fold expanded in Eclipse", TIMEOUT_MS, () -> !foldOn(6).isCollapsed());
        typeSlowly(foldWidget, ":3,4fold\r");
        // Made collapsed, so a hand fold seen expanded is one Neovim's answer expanded.
        waitUntil("the hand fold, expanded in Eclipse as Neovim shows it", TIMEOUT_MS,
                () -> handFoldOn(3) && !foldOn(3).isCollapsed(), () -> "; hand fold " + handFoldOn(3));
        assertEquals(false, SessionProbe.lua(session, "return vim.wo.foldenable"), "zn stays");
        typeSlowly(foldWidget, "zi");
        waitUntil("the hand fold and n collapsed in Eclipse and closed in Neovim", TIMEOUT_MS,
                () -> foldOn(3).isCollapsed() && foldOn(6).isCollapsed() && closedInNeovim(3) && closedInNeovim(6));
    }

    /**
     * During {@code zn} Eclipse shows every fold expanded, as Neovim does: a fold collapsed with the
     * ruler is expanded again, and Neovim, which keeps its own state, shows it open after {@code zi}.
     */
    @Test
    void aRulerCollapseDuringZnIsUndone() {
        typeSlowly(foldWidget, "zn");
        waitUntil("zn in Neovim", TIMEOUT_MS, () -> Boolean.FALSE.equals(SessionProbe.lua(session, "return vim.wo.foldenable")));
        model().collapse(foldOn(2)); // as the ruler's minus does
        waitUntil("m expanded again in Eclipse", TIMEOUT_MS, () -> !foldOn(2).isCollapsed());
        typeSlowly(foldWidget, "zi");
        waitUntil("zi in Neovim", TIMEOUT_MS, () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.wo.foldenable")));
        settle();
        assertFalse(foldOn(2).isCollapsed(), "m open after zi");
        assertFalse(closedInNeovim(2), "m open in Neovim");
    }

    /** {@code zf} during {@code zn} turns folding on, as Vim's does: the new fold and n are collapsed in both. */
    @Test
    void zfDuringZnTurnsFoldingOnAsInVim() {
        typeSlowly(foldWidget, "6Gzc");
        waitUntil("n collapsed", TIMEOUT_MS, () -> foldOn(6).isCollapsed());
        typeSlowly(foldWidget, "zn");
        waitUntil("every fold expanded in Eclipse", TIMEOUT_MS, () -> !foldOn(6).isCollapsed());
        typeSlowly(foldWidget, "3Gzfj");
        waitUntil("folding on: the hand fold and n collapsed in Eclipse and closed in Neovim", TIMEOUT_MS,
                () -> handFoldOn(3) && foldOn(3).isCollapsed() && foldOn(6).isCollapsed() && closedInNeovim(3)
                        && closedInNeovim(6),
                () -> "; Neovim foldenable " + SessionProbe.lua(session, "return vim.wo.foldenable"));
    }

    @Test
    void anEditorThatCannotFoldTurnsNeovimsFoldingOff() {
        // The plain Text Editor of test.txt: no folds, so Neovim's window gets 'nofoldenable' there,
        // and a 'foldmethod' of the user's cannot hide lines Eclipse shows.
        foldEditor.getSite().getPage().closeEditor(foldEditor, false);
        foldEditor = null;
        page().activate(editor);
        waitUntil("Neovim back in test.txt", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == editor && !c.isClosed();
        });
        waitUntil("folding off in Neovim's window", TIMEOUT_MS,
                () -> Boolean.FALSE.equals(SessionProbe.lua(session, "return vim.wo.foldenable")));
        assertEquals(null, SessionProbe.lua(session, "return vim.b.neovim4eclipse_folds"));
    }
}
