// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;

/**
 * Closing really lets go: after an editor is left, closed or renamed, or Neovim restarted, nothing of the plug-in's
 * that served it stays in memory.
 *
 * <p><b>Why.</b> An object is kept for as long as anything refers to it, and one forgotten listener is enough. Nothing
 * looks wrong then: the closed objects do nothing, and every other test passes. Example: in 0.4.3 a listener was never
 * taken off the editor's text widget, and after 40 switches between two editors there were 42 controllers in memory,
 * each with all its parts, instead of one.
 *
 * <p><b>How.</b> Each test does one thing once, counts the plug-in's objects by class ({@link LiveObjects}), does it
 * {@value #ROUNDS} times more and counts again. A class with at least {@value #TOO_MANY} objects
 * more keeps one each time. So no list says what to look for, and a new class is checked from the day it is written. A single
 * object kept until the next one takes its place is not a leak and passes: the session keeps the last controller so.
 *
 * <p><b>When one fails</b>, it names every class that grew, often dozens: one listener holds a controller, and that
 * holds the rest. Look for the smallest one that adds a listener or puts itself on a list, and for the line that
 * takes it off again ({@link CleanupList}).
 *
 * <p>What it does not see: what is not an object of the plug-in's own, such as a font or a color never disposed.
 */
class LeftoverObjectsEndToEndTest extends EndToEndTestBase {

    /** How often each thing is done between the two counts. */
    private static final int ROUNDS = 6;

    /**
     * So many more of one class fail the test. Fewer than {@link #ROUNDS}, so that one or two objects left from
     * before, and gone by the second count, cannot hide a class that keeps one each time.
     */
    private static final int TOO_MANY = 4;

    /**
     * Classes that may grow, each for a reason of its own. Before adding one, make sure the number is bounded, or that
     * each object is tiny and goes with the Neovim.
     */
    private static final Set<String> MAY_GROW = Set.of(
            // The last status line of each window this Neovim had, kept until it ends: a line evaluated before the
            // window closed can arrive after that and must not count as new (core/StatusTracker).
            "util.GridSnapshot", "util.GridEvent$HlAttr",
            // Beside each document in a WeakHashMap, which drops the entry of a document that is gone only when it
            // is next used (sync/LineDelimiters). Were the document itself kept, its sync would be counted too.
            "sync.LineDelimiters$Own");

    /** One thing a user does. */
    private interface Round {
        void run() throws Exception;
    }

    private int fileNumber;

    @Test
    void switchingEditorsLeavesNothing() throws Exception {
        ITextEditor second = openFile("second.txt", "one\ntwo\n");
        leavesNothing(() -> {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            page().activate(second);
            waitForAttach(second, "second.txt");
        });
    }

    @Test
    void closingAnEditorLeavesNothing() throws Exception {
        leavesNothing(() -> {
            page().closeEditor(openFile("closed" + ++fileNumber + ".txt", "one\ntwo\n"), false);
            waitForAttach(editor, "test.txt again");
        });
    }

    @Test
    void renamingTheFileInFrontLeavesNothing() throws Exception {
        leavesNothing(() -> {
            rename(editor);
            waitForAttach(editor, "the renamed file");
        });
    }

    /** Its document follows Neovim without a controller ({@code sync/UnattachedDocumentSync}). */
    @Test
    void renamingAFileInTheBackgroundLeavesNothing() throws Exception {
        openFile("front.txt", "one\n");
        leavesNothing(() -> rename(editor));
    }

    /** With an editor in the background too, whose sync belonged to the old Neovim. */
    @Test
    void restartingNeovimLeavesNothing() throws Exception {
        ITextEditor front = openFile("front.txt", "one\n");
        leavesNothing(() -> {
            Activator.getDefault().restartNeovim();
            session = Activator.getDefault().currentSession(); // this test's own hold on the old one
            waitForAttach(front, "front.txt again");
        });
    }

    /** The check itself: it must see objects that are kept. */
    @Test
    void anObjectKeptEachTimeIsFound() {
        Map<String, Integer> before = countOnceSteady();
        assertFalse(before.isEmpty(), "the plug-in's classes are in the histogram");
        List<CleanupList> kept = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            kept.add(new CleanupList());
        }
        Map<String, String> grown = LiveObjects.grown(before, countWhenQuiet(), TOO_MANY);
        assertTrue(grown.containsKey("editor.CleanupList"), kept.size() + " were made and kept; grown: " + grown);
    }

    /** Runs {@code round} and fails if each run leaves an object of the plug-in's behind. */
    private void leavesNothing(Round round) throws Exception {
        round.run(); // what is made once and kept on purpose is made now
        settle();
        Map<String, Integer> before = countOnceSteady();
        for (int i = 0; i < ROUNDS; i++) {
            round.run();
        }
        settle();
        // Waited for: work queued on the UI thread or a Job may hold an object a moment longer.
        List<Map<String, String>> grown = new ArrayList<>(List.of(Map.of()));
        waitUntil("everything closed to leave memory", TIMEOUT_MS, () -> {
            Map<String, String> now = LiveObjects.grown(before, countWhenQuiet(), TOO_MANY);
            now.keySet().removeAll(MAY_GROW);
            grown.set(0, now);
            return now.isEmpty();
        }, () -> "; still there after " + ROUNDS + " times: " + grown.get(0));
    }

    /**
     * The count once no class has fewer objects than in the count before it. Example: the Neovim of an earlier test is
     * still shutting down; counted with it, its objects would make room for as many that a round leaves behind.
     */
    private static Map<String, Integer> countOnceSteady() {
        List<Map<String, Integer>> last = new ArrayList<>(List.of(countWhenQuiet()));
        waitUntil("the number of objects to stop falling", TIMEOUT_MS, () -> {
            Map<String, Integer> now = countWhenQuiet();
            boolean falling = !LiveObjects.grown(now, last.get(0), 1).isEmpty();
            last.set(0, now);
            return !falling;
        });
        return last.get(0);
    }

    /** Lets the UI thread finish what it has first: each count stops Java to collect garbage. */
    private static Map<String, Integer> countWhenQuiet() {
        while (Display.getCurrent().readAndDispatch()) {
            // until nothing is queued
        }
        return LiveObjects.count();
    }

    private void rename(ITextEditor of) throws Exception {
        IFile file = ((IFileEditorInput) of.getEditorInput()).getFile();
        String name = "renamed" + ++fileNumber + ".txt";
        file.move(file.getFullPath().removeLastSegments(1).append(name), true, null);
        waitUntil("the editor to show " + name, TIMEOUT_MS, () -> of.getTitle().equals(name));
    }
}
