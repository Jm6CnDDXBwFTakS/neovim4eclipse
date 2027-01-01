// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Logger;

import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;
import io.github.jm6cnddxbwftaks.neovim4eclipse.dialogs.ProblemReportDialog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TextFields;

/**
 * <i>Neovim → Report a Problem…</i> in a real Eclipse with a running Neovim: the command opens the
 * dialog, and its report has what the test Eclipse is (the running Neovim's version, the active
 * editor's kind) and nothing of the file: its facts do not name it, and the home folder is nowhere.
 * Only a warning listed under the facts may name a file, as the dialog tells the person who reads it.
 */
class ReportProblemEndToEndTest extends EndToEndTestBase {

    private static final String NAMING_WARNING = "probe warning about test.txt";

    @Test
    void theCommandShowsAReportOfThisEclipseWithNothingOfTheFile() throws Exception {
        // A warning that names the file, as one of another test's may ("Could not push .../test.txt to
        // Neovim"): the tests share one Eclipse, and the report lists that whole run's last warnings.
        // Logged here, so that what the test checks does not depend on which tests ran before it.
        Logger.getLogger(Activator.PLUGIN_ID + ".editor.SomeClass").warning(NAMING_WARNING);
        runCommand("io.github.jm6cnddxbwftaks.neovim4eclipse.commands.reportProblem");
        Shell[] dialog = new Shell[1];
        waitUntil("the Report a Problem dialog", TIMEOUT_MS, () -> {
            for (Shell shell : widget.getDisplay().getShells()) {
                if (shell.isVisible() && ProblemReportDialog.TITLE.equals(shell.getText())) {
                    dialog[0] = shell;
                    return true;
                }
            }
            return false;
        });
        try {
            Text field = textIn(dialog[0]);
            assertNotNull(field, "the report's text field");
            String report = TextFields.text(field); // "\n" line breaks on Windows too, as the report has them
            assertTrue(report.startsWith("### Neovim for Eclipse problem report\n"), report);
            assertTrue(report.contains("- Running: Neovim " + session.neovimVersion() + "\n"), report);
            // The Eclipse the tests run in, by its own bundles: the release, then the main parts.
            assertTrue(report.contains("\n- Eclipse: 4."), report);
            assertTrue(report.contains("\n- Eclipse parts: workbench " + System.getProperty("eclipse.workbench.version")
                    + ", text editor "), report);
            assertTrue(report.contains("- Active editor: a .txt file in the "), report);
            assertTrue(report.contains(", Neovim mode on\n"), report);
            // The facts name no file. The warnings below them may, as the dialog says above the report.
            int warnings = report.indexOf("\nRecent warnings (");
            assertTrue(warnings > 0, report);
            assertFalse(report.substring(0, warnings).contains("test.txt"), "no file name in the facts: " + report);
            assertFalse(report.substring(0, warnings).contains(" unknown"), "every version is found: " + report);
            assertTrue(report.substring(warnings).contains(NAMING_WARNING), "the warning, as logged: " + report);
            String home = System.getProperty("user.home");
            assertFalse(home.length() > 1 && report.contains(home), "no home folder: " + report);
        } finally {
            dialog[0].close();
        }
    }

    /** The first text field under {@code parent}: the report. */
    private static Text textIn(Composite parent) {
        for (Control child : parent.getChildren()) {
            if (child instanceof Text text) {
                return text;
            }
            if (child instanceof Composite composite) {
                Text found = textIn(composite);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
