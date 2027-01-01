// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;

/** What a {@link CleanupList} takes back, in which order, and what it survives. */
class CleanupListTest {

    private final CleanupList cleanup = new CleanupList();
    private final List<String> ran = new ArrayList<>();
    private Shell shell;

    @BeforeEach
    void open() {
        shell = new Shell(Display.getDefault());
    }

    @AfterEach
    void close() {
        cleanup.run();
        shell.dispose();
    }

    @Test
    void theNewestGoesFirstAndEachOnce() {
        cleanup.add("a", () -> ran.add("a"));
        cleanup.add("b", () -> ran.add("b"));
        cleanup.run();
        cleanup.run();
        assertEquals(List.of("b", "a"), ran);
    }

    /** Before the list, one part that threw kept all the parts after it from being closed. */
    @Test
    void aStepThatThrowsIsLoggedAndTheRestStillRun() {
        cleanup.add("a", () -> ran.add("a"));
        cleanup.add("the broken part", () -> {
            throw new IllegalStateException("on purpose");
        });
        cleanup.add("c", () -> ran.add("c"));
        try (ExpectedLog log = ExpectedLog.of(CleanupList.class)) {
            cleanup.run();
            log.assertLogged(Level.WARNING, "the broken part");
        }
        assertEquals(List.of("c", "a"), ran);
    }

    @Test
    void aListenerHearsItsEventUntilTheListRuns() {
        int before = shell.getListeners(SWT.Paint).length;
        cleanup.listen(shell, SWT.Paint, e -> ran.add("paint"));
        shell.notifyListeners(SWT.Paint, new Event());
        assertEquals(List.of("paint"), ran);

        cleanup.run();
        assertEquals(before, shell.getListeners(SWT.Paint).length, "none is left on the widget");
    }

    @Test
    void aFilterHearsEveryWidgetUntilTheListRuns() {
        cleanup.filter(shell.getDisplay(), SWT.Verify, e -> ran.add("verify"));
        shell.notifyListeners(SWT.Verify, new Event());
        cleanup.run();
        shell.notifyListeners(SWT.Verify, new Event());
        assertEquals(List.of("verify"), ran);
    }

    /** An editor's tab is often closed first: its widgets are gone by the time the list runs. */
    @Test
    void aWidgetThatIsGoneIsLeftAlone() {
        cleanup.add("a", () -> ran.add("a"));
        cleanup.listen(shell, SWT.Paint, e -> ran.add("paint"));
        shell.dispose();
        try (ExpectedLog log = ExpectedLog.of(CleanupList.class)) {
            cleanup.run();
            log.assertNothingAtOrAbove(Level.WARNING);
        }
        assertEquals(List.of("a"), ran);
    }

    /** {@link EarlyPaste} does so: its widget's end is one of the things its list listens for. */
    @Test
    void theListMayRunFromAListenerItAdded() {
        cleanup.add("a", () -> ran.add("a"));
        cleanup.listen(shell, SWT.Dispose, e -> cleanup.run());
        try (ExpectedLog log = ExpectedLog.of(CleanupList.class)) {
            shell.dispose();
            log.assertNothingAtOrAbove(Level.WARNING);
        }
        assertEquals(List.of("a"), ran);
    }
}
