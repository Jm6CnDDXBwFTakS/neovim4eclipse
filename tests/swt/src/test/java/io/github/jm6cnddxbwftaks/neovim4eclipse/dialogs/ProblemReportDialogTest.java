// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.dialogs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort.Selection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.LayoutCheck;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TextFields;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ProblemReport;

/**
 * The problem report's dialog: it shows the whole report, read-only, and fits on this platform's
 * fonts; Copy copies it and stays open; Copy and Open Issues copies it, closes and opens the issues.
 * Include recent warnings is ticked; unticked, the warnings are in neither the field nor a copy.
 */
class ProblemReportDialogTest {

    private static final String HOME = "/home/u";
    /** A warning that names a file, as a failed push does. */
    private static final String WARNING = "14:03:12 WARNING BufferSynchronizer: Could not push ~/work/secret.txt to Neovim";
    private static final ProblemReport FACTS = new ProblemReport("0.2.16", "4.41.0 (Eclipse IDE for Java Developers)",
            "workbench 3.140.0, text editor 3.20.200, jface.text 3.31.0, SWT 3.135.0",
            "21.0.5 (Eclipse Adoptium)", "Linux 6.12 aarch64, SWT gtk",
            "Found: dedicated Neovim 0.12.6, checked, /home/u/.local/share/neovim4eclipse-plugin/neovim/la/bin/nvim",
            "0.12.6", false, false, Map.of(), List.of(), "a .java file in the Java Editor, Neovim mode on",
            List.of(WARNING));
    private static final String REPORT = FACTS.text(HOME, true);

    private static ProblemReportDialog open(Runnable openIssues) {
        Display display = Display.getDefault(); // this thread becomes the UI thread, as JFace wants
        ProblemReportDialog dialog = new ProblemReportDialog(null, FACTS, HOME, openIssues);
        dialog.setBlockOnOpen(false);
        dialog.open();
        while (display.readAndDispatch()) {
            // let the layout settle
        }
        return dialog;
    }

    @Test
    void theDialogShowsTheWholeReportReadOnlyAndFits() {
        ProblemReportDialog dialog = open(() -> { });
        try {
            // The field gives its lines back with the platform's line break ("\r\n" on Windows),
            // so compare its text with "\n" restored; any other difference, an extra line break
            // at the end included, still fails.
            assertEquals(REPORT, TextFields.text(dialog.reportText()));
            assertTrue((dialog.reportText().getStyle() & SWT.READ_ONLY) != 0, "the report is not edited here");
            assertEquals(List.of(), LayoutCheck.problems(dialog.getShell()));
        } finally {
            dialog.close();
        }
    }

    @Test
    void copyPutsTheReportOnTheClipboardAndStaysOpen() {
        AtomicInteger opened = new AtomicInteger();
        ProblemReportDialog dialog = open(opened::incrementAndGet);
        try {
            dialog.buttonPressed(ProblemReportDialog.COPY_ID);
            assertEquals(REPORT, clipboardText());
            assertFalse(dialog.getShell() == null || dialog.getShell().isDisposed(), "still open");
            assertEquals(0, opened.get(), "the issues are not opened");
        } finally {
            dialog.close();
        }
    }

    @Test
    void copyAndOpenIssuesCopiesClosesAndOpens() {
        AtomicInteger opened = new AtomicInteger();
        ProblemReportDialog dialog = open(opened::incrementAndGet);
        dialog.buttonPressed(ProblemReportDialog.COPY_AND_OPEN_ID);
        assertEquals(REPORT, clipboardText());
        assertNull(dialog.getShell(), "closed");
        assertEquals(1, opened.get());
    }

    @Test
    void untickedTheWarningsAreInNeitherTheFieldNorTheCopy() {
        ProblemReportDialog dialog = open(() -> { });
        try {
            Button box = dialog.includeWarningsBox();
            assertTrue(box.getSelection(), "ticked at each opening");
            assertTrue(TextFields.text(dialog.reportText()).contains(WARNING), "shown while ticked");
            tick(box, false);
            String without = TextFields.text(dialog.reportText());
            assertEquals(FACTS.text(HOME, false), without);
            assertFalse(without.contains("secret.txt"), without);
            dialog.buttonPressed(ProblemReportDialog.COPY_ID);
            assertEquals(without, clipboardText(), "a copy is what the field shows");
            tick(box, true);
            assertEquals(REPORT, TextFields.text(dialog.reportText()), "ticked again, they are back");
            dialog.buttonPressed(ProblemReportDialog.COPY_ID);
            assertEquals(REPORT, clipboardText());
        } finally {
            dialog.close();
        }
    }

    /** Sets the check box as a click does: SWT changes it, then tells the listeners. */
    private static void tick(Button box, boolean on) {
        box.setSelection(on);
        box.notifyListeners(SWT.Selection, new Event());
    }

    private static String clipboardText() {
        return SystemClipboard.INSTANCE.paste(Selection.CLIPBOARD).orElse(null);
    }
}
