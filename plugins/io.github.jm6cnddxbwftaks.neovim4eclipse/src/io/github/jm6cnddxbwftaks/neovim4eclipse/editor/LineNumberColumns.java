// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceConverter;
import org.eclipse.jface.text.source.SourceViewer;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;

/**
 * Which editors show a {@link LineNumberColumn}. Each editor is one of Neovim's windows, and a window
 * keeps its numbers while another has the cursor; so a column stays with its editor in the
 * background, longer than the editor's controller lives, as its status line does ({@link StatusRows}).
 *
 * <h2>The one rule</h2>
 * {@link #update} decides for one editor, from the state itself each time: Neovim's options for its
 * window as last sent, and Eclipse's line number preference. Whatever changed, every editor is
 * simply decided again. An editor that has no window for a moment keeps what its last one had:
 * {@code Ctrl-O} into another file takes the window along, and the editor left gets a new one at its
 * next attach. Eclipse's own numbers are only ever looked at: nothing here sets the
 * preference, or hides or moves Eclipse's column. With them on, {@code 'number'} adds nothing
 * ({@link LineNumbers#beside}). Eclipse's color for line numbers is read too, for numbers the
 * colorscheme gives none.
 *
 * <p>Example: {@code init.lua} with {@code vim.o.relativenumber = true}, and an Eclipse that shows
 * line numbers: each editor gets a second column with the distances the first time it gets the
 * keyboard; {@code :setlocal nornu} takes it from this one. UI thread only, but for the source's
 * listener.
 */
final class LineNumberColumns {

    /**
     * Where the options come from: the session ({@code NeovimEditorController}'s adapter). Two sources
     * are the same Neovim when they are {@code equals}.
     */
    interface Source {
        /**
         * {@code changed} is called with {@code null}, on any thread, once {@link #lineNumbers} or the
         * id of an editor's window may answer something else.
         */
        void addLineNumbersListener(Consumer<Void> changed);

        void removeLineNumbersListener(Consumer<Void> changed);

        /** What Neovim last sent. Any thread. */
        LineNumbers.State lineNumbers();
    }

    /** One editor: its viewer, its window's id as it is now, and its column while it has one. */
    private static final class Entry {
        final SourceViewer viewer;
        final StyledText text;
        final IntSupplier window;
        Listener onDispose;
        LineNumberColumn column;
        /** The options Neovim last sent for this editor's window; {@code null} before the first. */
        LineNumbers numbers;
        /** Neovim's cursor line in the visual selection the editor shows, 1-based; 0 without one. */
        int visualCursorLine;

        Entry(SourceViewer viewer, IntSupplier window) {
            this.viewer = viewer;
            this.text = viewer.getTextWidget();
            this.window = window;
        }
    }

    private final UiExecutor ui;
    private final String eclipseNumbersKey;
    private final String eclipseColorKey;
    private final List<Entry> entries = new ArrayList<>();
    private final Consumer<Void> sourceListener;
    private final IPropertyChangeListener preferenceListener;
    /** Eclipse's text editor preferences; {@code null} while no editor is listed. */
    private IPreferenceStore preferences;
    /** The Neovim whose options the columns follow; {@code null} while no editor is listed. */
    private Source source;

    /**
     * @param eclipseNumbersKey the preference that says whether Eclipse shows line numbers
     * @param eclipseColorKey   the one with their color, which a theme changes too
     */
    LineNumberColumns(UiExecutor ui, String eclipseNumbersKey, String eclipseColorKey) {
        this.ui = ui;
        this.eclipseNumbersKey = eclipseNumbersKey;
        this.eclipseColorKey = eclipseColorKey;
        this.sourceListener = nothing -> ui.asyncExec(this::updateAll);
        this.preferenceListener = e -> {
            if (eclipseNumbersKey.equals(e.getProperty()) || eclipseColorKey.equals(e.getProperty())) {
                // Queued: the editors change their own column in listeners of their own, before or after this one.
                this.ui.asyncExec(this::updateAll);
            }
        };
    }

    /**
     * Gives {@code viewer}'s editor a column whenever {@code window}'s options ask for one. Called
     * again for an editor already listed, it changes nothing. Another Neovim than before (a restart):
     * the other editors' columns go, as their windows' ids are the old one's; each comes back with its
     * editor.
     *
     * @param window reads the id of the editor's window, which it has only once it was shown
     */
    void follow(SourceViewer viewer, IntSupplier window, Source from, IPreferenceStore eclipsePreferences) {
        if (!from.equals(source)) {
            releaseAll();
            source = from;
            source.addLineNumbersListener(sourceListener);
            preferences = eclipsePreferences;
            preferences.addPropertyChangeListener(preferenceListener);
        }
        for (Entry entry : entries) {
            if (entry.viewer == viewer) {
                entry.visualCursorLine = 0; // what an earlier controller said; Neovim's selection is another now
                return;
            }
        }
        Entry entry = new Entry(viewer, window);
        entry.onDispose = e -> entries.remove(entry); // the ruler disposes the column itself
        entry.text.addListener(SWT.Dispose, entry.onDispose);
        entries.add(entry);
        update(entry);
    }

    /**
     * The editor with widget {@code text} shows a visual selection with Neovim's cursor on line
     * {@code line1Based}, or none (0). UI thread, after the selection was set.
     */
    void visualCursor(StyledText text, int line1Based) {
        for (Entry entry : entries) {
            if (entry.text == text && entry.visualCursorLine != line1Based) {
                entry.visualCursorLine = line1Based;
                if (entry.column != null) {
                    entry.column.redraw();
                }
            }
        }
    }

    /** Decides every editor again: a window may have got its id, or travelled to another editor. */
    void updateAll() {
        List.copyOf(entries).forEach(this::update);
    }

    private void update(Entry entry) {
        if (source == null || entry.text.isDisposed()) {
            return; // released, or closed, before this task ran
        }
        LineNumbers.State state = source.lineNumbers();
        LineNumbers sent = state.windows().get(entry.window.getAsInt());
        if (sent != null) {
            entry.numbers = sent;
        }
        Color color = new Color(PreferenceConverter.getColor(preferences, eclipseColorKey));
        LineNumbers shown = entry.numbers == null ? null : entry.numbers.beside(preferences.getBoolean(eclipseNumbersKey));
        if (shown == null || !shown.shown()) {
            removeColumn(entry);
            return;
        }
        if (entry.column != null && !entry.column.isBesideTheText()) {
            removeColumn(entry); // added again below, as the last one
        }
        if (entry.column == null) {
            entry.column = new LineNumberColumn(entry.viewer, shown, state.looks(), color,
                    () -> entry.visualCursorLine, () -> update(entry));
            entry.viewer.addVerticalRulerColumn(entry.column);
        } else {
            entry.column.show(shown, state.looks(), color);
        }
    }

    private static void removeColumn(Entry entry) {
        if (entry.column != null) {
            entry.viewer.removeVerticalRulerColumn(entry.column);
            entry.column = null;
        }
    }

    /** Neovim leaves this editor for good (Detach Neovim): its column goes. */
    void release(StyledText text) {
        for (Entry entry : List.copyOf(entries)) {
            if (entry.text == text) {
                drop(entry);
            }
        }
    }

    /** {@code ended} is gone: its columns go; a newer Neovim's stay. */
    void release(Source ended) {
        if (ended.equals(source)) {
            releaseAll();
        }
    }

    private void releaseAll() {
        List.copyOf(entries).forEach(this::drop);
        if (source != null) {
            source.removeLineNumbersListener(sourceListener);
            source = null;
            preferences.removePropertyChangeListener(preferenceListener);
            preferences = null;
        }
    }

    private void drop(Entry entry) {
        entries.remove(entry);
        if (!entry.text.isDisposed()) {
            entry.text.removeListener(SWT.Dispose, entry.onDispose);
            removeColumn(entry);
        }
    }

    /** The column {@code text}'s editor shows, or {@code null}; for tests. */
    LineNumberColumn columnOf(StyledText text) {
        for (Entry entry : entries) {
            if (entry.text == text) {
                return entry.column;
            }
        }
        return null;
    }

    /** The editors listed, for tests. */
    int size() {
        return entries.size();
    }
}
