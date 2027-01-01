// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Widget;

/**
 * What an object that is closed before its surroundings has to take back: each listener it adds and each part it
 * makes goes on the list at that moment, with the way to undo it, and closing the object runs the list.
 *
 * <h2>Why</h2>
 * A listener is a reference: the widget holds the listener, and the listener holds the object that added it, with
 * everything that object holds. An editor's text widget lives until its tab closes, but Neovim's side of the editor
 * ({@link NeovimEditorController}) is made anew at each switch to the editor. So one listener never removed keeps every
 * old controller in memory. Nothing looks wrong, since a closed controller does nothing; the memory just grows. With
 * the {@code add} in one method and the {@code remove} in another, that one line is easy to forget. Here it cannot
 * be: {@link #listen} does the one and notes the other.
 *
 * <h2>Example</h2>
 * <pre>
 * private final CleanupList cleanup = new CleanupList();
 *
 * Example(StyledText widget) {
 *     cleanup.listen(widget, SWT.Paint, e -&gt; draw());       // adds it now, removes it in dispose()
 *     panel = new Panel(widget);
 *     cleanup.add("the panel", panel::dispose);             // beside the line that makes it
 * }
 *
 * void dispose() {
 *     cleanup.run();
 * }
 * </pre>
 * A lambda may be written in place: the list keeps the one object it added. Writing {@code this::draw} once to add and
 * once to remove makes two objects, and SWT then removes nothing.
 *
 * <h2>Rules</h2>
 * <ul>
 *   <li>Newest first, as try-with-resources closes: a part goes before what it was built on.</li>
 *   <li>Each step on its own: one that throws is logged, and the rest still run.</li>
 *   <li>Once. A second {@link #run} does nothing.</li>
 *   <li>A widget or display that is gone has dropped its listeners itself, and is left alone.</li>
 * </ul>
 *
 * <p>UI thread only. That nothing is left behind in the running plug-in is checked by counting its objects:
 * {@code LeftoverObjectsEndToEndTest}.
 */
final class CleanupList {

    private static final Logger LOG = Logger.getLogger(CleanupList.class.getName());

    /** One thing to take back; {@code what} names it in the log. */
    private record Step(String what, Runnable undo) {
    }

    /** Newest first. */
    private final Deque<Step> steps = new ArrayDeque<>();

    /**
     * Notes {@code undo} for {@link #run}. Call it right after the step it takes back has succeeded.
     *
     * @param what names it in the log if it fails, such as {@code "the mouse"}
     */
    void add(String what, Runnable undo) {
        steps.push(new Step(what, undo));
    }

    /** Adds {@code listener} to {@code widget} until {@link #run}. */
    void listen(Widget widget, int eventType, Listener listener) {
        widget.addListener(eventType, listener);
        add("a listener for SWT event " + eventType, () -> {
            if (!widget.isDisposed()) {
                widget.removeListener(eventType, listener);
            }
        });
    }

    /**
     * Adds {@code filter} to {@code display} until {@link #run}: it hears the event whichever widget it is for, before
     * that widget's own listeners. The display lives as long as Eclipse, and so would a filter left on it.
     */
    void filter(Display display, int eventType, Listener filter) {
        display.addFilter(eventType, filter);
        add("a filter for SWT event " + eventType, () -> {
            if (!display.isDisposed()) {
                display.removeFilter(eventType, filter);
            }
        });
    }

    /** Takes everything back, newest first. */
    void run() {
        while (!steps.isEmpty()) {
            Step step = steps.pop(); // off the list first: a step that gets back here does not run again
            try {
                step.undo().run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Could not clean up " + step.what(), e);
            }
        }
    }
}
