// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.editors.text.EditorsUI;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditorPreferenceConstants;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.gallery.GalleryCamera;
import io.github.jm6cnddxbwftaks.neovim4eclipse.gallery.PairsPage;

/**
 * The status rows', the sideways scroll's and the line numbers' pictures of the manual checks' gallery, for card
 * {@code sl-pictures}: on each platform a person looks at {@code status.html} instead of setting
 * up two editors and a box by hand. What they judge
 * is how the plug-in's rows and floats sit beside Eclipse's own frame, with the platform's own
 * fonts and widgets, which no assertion can say; where the rows are and what they hold is tested
 * ({@code StatusBarEndToEndTest}, {@code FloatingWindowsEndToEndTest}, and the unit tests the cards
 * name). Cards {@code sl-layout} and {@code sl-sideways} keep what a picture cannot show: another
 * application taking the keyboard, and a real touchpad's sideways scroll.
 * <p>
 * Like {@code SearchGalleryTest}, not a test though named like one: it asserts only what it needs
 * to reach each state, and the {@code gallery} profile runs it in a light and a dark test Eclipse
 * ({@code gallery.theme}). Each run writes {@code status-<theme>-<picture>.png} and
 * {@code status.html} ({@link PairsPage}), each picture in both themes side by side.
 * <p>
 * Two pictures are enlarged (nearest neighbor, so each pixel stays a block): the rows twice, and
 * the caret's neighborhood four times, where "the box's left edge is under the caret's character"
 * is judged to the pixel. A widget's own drawing ({@link GalleryCamera#save}) may leave out the
 * blinking caret, so the caret's character is marked by Neovim ({@code :match Error} on column 90,
 * drawn by SWT at that character), and the page says the marked cell is the caret's. Where the
 * block caret is in the picture (seen on Windows), it inverts the mark's red: {@code #FFC0B9}
 * becomes the teal {@code #003F46} in the light theme, {@code #590008} the pale cyan
 * {@code #A6FFF7} in the dark one. The cell is the same either way, so the page names each color.
 */
@Tag("gallery")
@Tag("galleryDark")
class StatusGalleryTest extends EndToEndTestBase {

    /** A picture: its name in the file names, its title, and what the person checks in it. */
    record Picture(String name, String title, String lookFor) {
    }

    static final List<Picture> PICTURES = List.of(
            new Picture("layout", "Two editors side by side",
                    "notes.txt (right, the active one) and wide.txt (left), after :vsplit. Each editor shows a status "
                            + "line under its text naming its own file, and an empty row under that (notes.txt's "
                            + "holds the :vsplit just run). notes.txt's line is in Neovim's StatusLine colors, "
                            + "wide.txt's in the dimmer StatusLineNC; each reaches its editor's right edge, with the "
                            + "ruler at the end. Nothing of Eclipse's frame (tabs, scroll bars, rulers) covers a row "
                            + "or is covered. (On Linux GTK's scroll bars lie over the text by design and show only "
                            + "while the mouse is near, so the picture has none.)"),
            new Picture("rows", "The same rows, twice as large",
                    "The bottom of both editors: the status lines and the row under them, each the height of a "
                            + "text line, lined up with the editor's text columns, with no gap or overlap at either "
                            + "edge."),
            new Picture("sideways", "A box under the caret, scrolled sideways",
                    "wide.txt's first line is 100 characters, wide and narrow ones mixed (where columns counted "
                            + "from one average width would drift). The caret is on column 90 (90|), so the editor "
                            + "is scrolled sideways; a 6 by 1 box with a border is opened under the cursor "
                            + "(relative = 'cursor'). The box sits right under the caret's line, not above it."),
            new Picture("sideways-zoom", "Around the caret, four times as large",
                    "The marked cell is the caret's character (column 90, marked with :match Error, since a "
                            + "picture may leave out the blinking caret). It is red, or the inverse of that red "
                            + "where the picture has the block caret over it: dark teal in the light theme, pale "
                            + "cyan in the dark one. The box's left edge, where its border starts, is right under "
                            + "that cell's left edge: not a character to its left or right."),
            new Picture("numbers", "Neovim's line numbers",
                    "lines.txt with :set number relativenumber and the cursor on line 7: 7 at the column's left "
                            + "edge beside the cursor's line, and 1, 2, 3 away from it above and below, at the "
                            + "right. Each number stands on its line's baseline, in the text's font, dimmer than "
                            + "the text but readable. No number beside the two rows under the text."),
            new Picture("numbers-beside", "The same beside Eclipse's own line numbers",
                    "With Eclipse's Show line numbers on as well: its numbers at the left, as without "
                            + "the plug-in, and the distances in a column of their own between them and the text, 0 "
                            + "beside the cursor's line. (Eclipse's go on beside the rows under the text, where "
                            + "the lines they belong to are covered.)"));

    /** The second editor's text: column 90 lies past the editor's right edge at the test window's width. */
    private static final String WIDE = "Wil1.".repeat(20) + "\n"
            + "The line above is 100 characters, wide and narrow letters mixed.\n";

    private static final String NOTES = """
            alphabet alpine alpaca alpha
            foo bar baz
            """;

    private final Path out = Path.of(System.getProperty("gallery.dir", "target/gallery"));
    private final String theme = System.getProperty("gallery.theme", "light");

    /** Like {@code SearchGalleryTest}: the pictures need no keyboard focus from the system. */
    @Override
    protected boolean takesTheFront() {
        return false;
    }

    @AfterEach
    void closeEveryEditorAndLetTheJobsFinish() {
        page().closeAllEditors(false);
        editor = null; // closed too: the base must not close it again
        UiTestSupport.waitUntilOrGiveUp(TIMEOUT_MS, Job.getJobManager()::isIdle);
    }

    @Test
    void takeTheStatusPictures() throws Exception {
        // As SearchGalleryTest: the light run (the first) clears both themes, the dark run its own.
        GalleryCamera.clear(out, theme.equals("light") ? "status-.*" : "status-" + theme + "-.*",
                theme.equals("light") ? "status.html" : null);
        Files.createDirectories(out);
        try {
            ITextEditor notes = openFile("notes.txt", NOTES);
            createFile("wide.txt", WIDE);
            page().closeEditor(editor, false); // the base's own file: not in the picture
            editor = notes;
            widget = widgetOf(notes);
            document = documentOf(notes);
            if (theme.equals("dark")) {
                RGB bg = widget.getBackground().getRGB();
                assertTrue(0.299 * bg.red + 0.587 * bg.green + 0.114 * bg.blue < 128,
                        "the dark run's editor is light (" + bg + "): the dark theme did not apply (-cssTheme)");
            }
            UiTestSupport.focusWithoutTakingTheFront(widget, TIMEOUT_MS);
            settle();
            waitForNeovimIn(project.getFile("notes.txt"));
            int notesWindow = currentWindow();

            session.inputAsync(":vsplit %:h/wide.txt<CR>");
            settle();
            IWorkbenchPage page = page();
            waitUntil("wide.txt's editor", TIMEOUT_MS, () -> page.getActiveEditor() instanceof ITextEditor t
                    && t != notes && t.getTitle().equals("wide.txt"));
            ITextEditor wide = (ITextEditor) page.getActiveEditor();
            waitForAttach(wide, "wide.txt");
            StyledText wideText = widgetOf(wide);
            int wideWindow = currentWindow();
            // As the card: notes.txt the active editor again, wide.txt beside it.
            page.activate(notes);
            UiTestSupport.focusWithoutTakingTheFront(widget, TIMEOUT_MS);
            settle();
            waitForNeovimIn(project.getFile("notes.txt"));
            waitUntil("both status rows", TIMEOUT_MS, () -> {
                settle();
                String a = statusRowText(widget, notesWindow);
                String b = statusRowText(wideText, wideWindow);
                return a != null && a.contains("notes.txt") && b != null && b.contains("wide.txt");
            }, () -> "; notes " + statusRowText(widget, notesWindow) + ", wide " + statusRowText(wideText, wideWindow));
            takeLayout(widget, wideText);

            page.activate(wide);
            UiTestSupport.focusWithoutTakingTheFront(wideText, TIMEOUT_MS);
            settle();
            waitForNeovimIn(project.getFile("wide.txt"));
            takeSideways(wideText);
            page.closeEditor(wide, false); // the editors side by side leave the numbers little room
            takeNumbers();
        } finally {
            writePage();
        }
    }

    private int currentWindow() {
        return ((Number) SessionProbe.lua(session, "return vim.api.nvim_get_current_win()")).intValue();
    }

    /** The editor area holding both editors, with their tabs; then its bottom rows, twice as large. */
    private void takeLayout(StyledText one, StyledText two) throws IOException {
        Composite area = commonAncestor(one, two);
        GalleryCamera.drain(area.getDisplay());
        Rectangle a = area.getClientArea();
        GalleryCamera.save(area, new Rectangle(0, 0, a.width, a.height), out.resolve(file(theme, "layout")),
                "layout (" + theme + ")");
        Point bottom = area.toControl(one.toDisplay(0, one.getClientArea().height));
        int line = one.getLineHeight();
        int y = Math.max(0, bottom.y - 5 * line);
        Path rows = out.resolve("status-" + theme + "-rows-taken.png");
        GalleryCamera.save(area, new Rectangle(0, y, a.width, Math.min(a.height - y, 7 * line)), rows,
                "rows (" + theme + ")");
        enlarge(rows, 2, out.resolve(file(theme, "rows")));
    }

    /** The cursor on column 90 of wide.txt's first line, a bordered box under it; the line, then the caret's neighborhood. */
    private void takeSideways(StyledText wideText) throws IOException {
        SessionProbe.lua(session, "vim.fn.matchadd('Error', [[\\%90v.]])");
        session.inputAsync("gg090|");
        waitUntil("the cursor on column 90", TIMEOUT_MS,
                () -> Long.valueOf(90).equals(SessionProbe.lua(session, "return vim.fn.virtcol('.')")));
        waitUntil("the caret at 89", TIMEOUT_MS, () -> {
            settle();
            return wideText.getCaretOffset() == 89;
        });
        assertTrue(wideText.getHorizontalPixel() > 0, "the editor scrolled sideways (narrow enough for column 90 to lie past its edge)");
        SessionProbe.lua(session, "vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), false,"
                + " { relative = 'cursor', row = 1, col = 0, width = 6, height = 1, border = 'single' })");
        waitUntil("the box drawn", TIMEOUT_MS, () -> {
            settle();
            for (Control c : wideText.getChildren()) {
                if (c instanceof GridCanvas g && !StatusLineRow.isRow(g) && g.isVisible() && g.grid() != null
                        && g.grid().height() == 3 && g.grid().width() == 8) {
                    return true;
                }
            }
            return false;
        });
        GalleryCamera.drain(wideText.getDisplay());
        Rectangle area = wideText.getClientArea();
        int line = wideText.getLineHeight();
        GalleryCamera.save(wideText, new Rectangle(0, 0, Math.min(area.width, 720), Math.min(area.height, 6 * line)),
                out.resolve(file(theme, "sideways")), "sideways (" + theme + ")");
        // Twelve cells to the caret's left and fourteen to its right, the line and the box.
        Point caret = wideText.getLocationAtOffset(89);
        int cell = Math.max(1, wideText.getLocationAtOffset(90).x - caret.x);
        int x0 = Math.max(0, caret.x - 12 * cell);
        int x1 = Math.min(area.width, caret.x + 14 * cell);
        Path taken = out.resolve("status-" + theme + "-sideways-zoom-taken.png");
        GalleryCamera.save(wideText, new Rectangle(x0, Math.max(0, caret.y - line / 2), x1 - x0, 4 * line + line / 2), taken,
                "sideways zoom (" + theme + ")");
        enlarge(taken, 4, out.resolve(file(theme, "sideways-zoom")));
    }

    /**
     * {@code 'number'} and {@code 'relativenumber'}, without and with Eclipse's own numbers. The file
     * has more lines than the editor shows, so that some lie behind the rows under the text, which
     * must have no number beside them.
     */
    private void takeNumbers() throws Exception {
        ITextEditor lines = openFile("lines.txt", IntStream.rangeClosed(1, 60).mapToObj(n -> "The text of line " + n)
                .collect(Collectors.joining("\n", "", "\n")));
        StyledText text = widgetOf(lines);
        UiTestSupport.focusWithoutTakingTheFront(text, TIMEOUT_MS);
        waitForNeovimIn(project.getFile("lines.txt"));
        IPreferenceStore eclipses = EditorsUI.getPreferenceStore();
        String key = AbstractDecoratedTextEditorPreferenceConstants.EDITOR_LINE_NUMBER_RULER;
        boolean before = eclipses.getBoolean(key);
        try {
            eclipses.setValue(key, false);
            session.inputAsync("7G");
            session.inputAsync(":set number relativenumber<CR>");
            takeNumbers(text, "7", "numbers");
            eclipses.setValue(key, true);
            takeNumbers(text, "0", "numbers-beside");
        } finally {
            eclipses.setValue(key, before);
            session.inputAsync(":set nonumber norelativenumber<CR>");
            settle();
        }
    }

    /** Takes picture {@code name} once the cursor's line, 7, has {@code label} beside it. */
    private void takeNumbers(StyledText text, String label, String name) throws IOException {
        waitUntil("line 7 numbered " + label, TIMEOUT_MS, () -> {
            settle();
            LineNumberColumn column = NeovimEditorController.lineNumberColumnForTests(text);
            return column != null && label.equals(column.labelAt(6)) && "1".equals(column.labelAt(5));
        });
        Composite area = text.getParent(); // the text and the ruler beside it
        GalleryCamera.drain(area.getDisplay());
        Rectangle a = area.getClientArea();
        GalleryCamera.save(area, new Rectangle(0, 0, Math.min(a.width, 460), a.height), out.resolve(file(theme, name)),
                name + " (" + theme + ")");
    }

    private static Composite commonAncestor(Control one, Control two) {
        for (Composite p = one.getParent(); p != null; p = p.getParent()) {
            for (Composite q = two.getParent(); q != null; q = q.getParent()) {
                if (p == q) {
                    return p;
                }
            }
        }
        throw new AssertionError("the two editors share no parent");
    }

    /**
     * Writes {@code taken} {@code times} as large to {@code to}, nearest neighbor, and deletes it with
     * its size file: the page shows the enlarged picture at its own pixels (it has no size file, which
     * would shrink it back to the window's points).
     */
    private static void enlarge(Path taken, int times, Path to) throws IOException {
        ImageData data = new ImageLoader().load(taken.toString())[0];
        ImageLoader saver = new ImageLoader();
        saver.data = new ImageData[] { data.scaledTo(data.width * times, data.height * times) };
        saver.save(to.toString(), SWT.IMAGE_PNG);
        Files.delete(taken);
        Files.deleteIfExists(taken.resolveSibling(taken.getFileName() + ".size"));
    }

    private static String file(String theme, String name) {
        return "status-" + theme + "-" + name + ".png";
    }

    /** Writes {@code status.html}: each picture in the themes taken so far, side by side. */
    private void writePage() throws IOException {
        List<PairsPage.Row> rows = new ArrayList<>();
        for (Picture p : PICTURES) {
            List<PairsPage.Cell> cells = new ArrayList<>();
            for (String t : List.of("light", "dark")) {
                Path png = out.resolve(file(t, p.name()));
                cells.add(new PairsPage.Cell(t, Files.exists(png)
                        ? GalleryCamera.img(png, PairsPage.escape(p.title()) + ", " + t + " theme")
                        : "<p class=\"missing\">not taken (the " + t + " run did not run or failed)</p>"));
            }
            rows.add(new PairsPage.Row(p.title(), p.lookFor(), cells));
        }
        PairsPage.write(out, "status.html", "Status Rows Gallery", "Status rows and the sideways scroll, light and dark",
                "Taken by StatusGalleryTest (-Pgallery), manual check sl-pictures. Back to the "
                        + "<a href=\"index.html\">gallery</a>.",
                rows);
    }
}
