// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.ControlListener;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.KeyListener;
import org.eclipse.swt.events.PaintListener;
import org.eclipse.swt.events.TraverseEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CharacterHalves;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandWindowView;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;

/**
 * Neovim's command-line window ({@code q:}, {@code q/}, {@code q?}, {@code Ctrl-F} on the command
 * line), drawn over the bottom rows of the editor, right above Neovim's command line. It is a window of
 * Neovim's own, with no document behind it, so Eclipse draws it from Neovim's grid ({@link
 * GridCanvas}) rather than showing it in an editor.
 *
 * <h2>Behavior</h2>
 * <ul>
 *   <li>It opens when Neovim opens the window and closes when Neovim closes it ({@link #show}): Enter
 *       runs the line under the cursor, {@code :quit} drops it, and so on, all Neovim's.</li>
 *   <li>While it is open it has the keyboard focus, and every key goes to Neovim
 *       ({@link Commands#type}), in every mode: Eclipse never types into it, not even in Insert
 *       mode, where it types into the editor.</li>
 *   <li>The focus moving elsewhere in Eclipse (a click into the editor or another view) closes the
 *       window without running its line ({@link Commands#close}), as it does for Neovim's {@code :}
 *       line; the click goes where it was aimed. A command line Neovim opens from it ({@code :}
 *       typed in it) moves no focus: the keys stay with the panel, which sends them to Neovim, and
 *       Neovim types them into ui2's line, on the rows under the panel. A control over the same editor
 *       (one of its children, as the panel is) is not elsewhere either. The focus leaving Eclipse
 *       altogether keeps it open.</li>
 *   <li>The editor keeps its size: the panel covers its bottom rows, down to the top of the
 *       command line's rows ({@code 'cmdheight'}, {@code util/BottomRows}), as in a terminal, where
 *       the window opens above the command line. What Neovim shows there meanwhile (the last
 *       command, a message, {@code -- INSERT --}, a {@code :} line typed from the window) stays
 *       whole. With {@code 'cmdheight'} 0 the editor keeps no row for the line, and ui2 draws it,
 *       when it opens, over the editor's last row: the panel ends above that row too, so that a
 *       one-row line covers none of the window's rows.</li>
 *   <li>Neovim's floats lie over the panel ({@code FloatingWindows.keepUnder}, {@link
 *       #lieUnder}), as a terminal draws a float over the command-line window: a {@code :} line
 *       typed in it that wraps, a message of several lines or a plug-in's window cover the panel's
 *       bottom rows while they show. The keys stay with the panel; a float takes no focus.</li>
 * </ul>
 * Example: {@code q:}, {@code k}, {@code Enter} runs the command before the last; {@code q:} and a
 * click into the Package Explorer closes it and runs nothing.
 *
 * <p>UI thread only. A child of the host (the editor's {@code StyledText}, or a page editor's
 * canvas), in an {@link OverlayFrame}, repositioned when the host is resized and at each of its paints.
 */
final class NeovimWindowPanel {

    /** What the panel asks of Neovim. */
    interface Commands {

        /** Types keys into Neovim (Neovim notation, e.g. {@code "k"}, {@code "<CR>"}). */
        void type(String keys);

        /**
         * A mouse event on a cell of the window ({@code nvim_input_mouse}): {@code "left"} with
         * {@code "press"}, {@code "drag"} or {@code "release"}, or {@code "wheel"} with {@code "up"}
         * or {@code "down"}; row and column are the cell's, 0-based.
         */
        void mouse(String button, String action, String modifier, int row, int col);

        /** Closes the command-line window without running its line. */
        void close();

        /** Where Neovim's cursor is now, {@code focusedFloat} being the float it is in, or -1 (for {@link GridInputMethod}). */
        LineComposition.Place place(int focusedFloat);
    }

    private final Canvas host;
    private final Display display;
    private final Commands commands;
    private final IntSupplier commandRows;
    private final Runnable stateListener;
    /** Joins an emoji's two key presses into one key. */
    private final CharacterHalves halves = new CharacterHalves();
    /** Told when the panel was made, so that Neovim's floats are put over it ({@link #lieUnder}). */
    private Runnable opened = () -> {
    };
    /** Told when the panel lies elsewhere, so that the floats that hang on it follow ({@link #lieUnder}). */
    private Runnable moved = () -> {
    };
    /** The cell of Neovim's cursor in a float over the same host, or {@code null} ({@link #lieUnder}). */
    private Supplier<Rectangle> cursorInFloat = () -> null;
    /** The float over the same host that Neovim's cursor is in, or -1 ({@link #lieUnder}). */
    private IntSupplier focusedFloat = () -> -1;
    /** Puts what an input method composes in the panel at Neovim's cursor again, or ends it ({@link GridInputMethod#install}). */
    private Runnable composingFollows = () -> {
    };
    private final Listener abandonOnFocusElsewhere = this::onFocusAnywhere;
    private final ControlListener repositionOnResize = ControlListener.controlResizedAdapter(e -> reposition());
    /**
     * When the text scrolls (the wheel over the code above the panel during an insert, the scroll
     * bar), {@code StyledText} moves its children along; a scroll repaints, so the paint puts the
     * panel back, as {@code FloatingWindows} does for its windows.
     */
    private final PaintListener repositionOnPaint = e -> reposition();
    private OverlayFrame<GridCanvas> frame;
    private GridCanvas canvas;
    private boolean insert;
    /**
     * Set when the panel closed the window because the focus went elsewhere ({@link Commands#close}),
     * until Neovim reports it closed: the redraws on the way (the close leaves Insert mode, which
     * redraws the window) must not open the panel again and take the focus back from where the user
     * clicked.
     */
    private boolean abandoned;

    /**
     * @param commandRows   the command line's rows the host keeps at its bottom, the session's
     *                      {@code BottomRows.command()} (1 by default, 0 with {@code 'cmdheight'} 0),
     *                      read at each placement, not kept: the value is the session's, held on its
     *                      side, so reading it asks Neovim nothing
     * @param stateListener told when the panel opens, closes, or gains or loses the focus: the Vim
     *                      Ctrl-key contexts follow ({@code EditorKeyContext})
     */
    NeovimWindowPanel(Canvas host, Commands commands, IntSupplier commandRows, Runnable stateListener) {
        this.host = host;
        this.display = host.getDisplay();
        this.commands = commands;
        this.commandRows = commandRows;
        this.stateListener = stateListener;
    }

    /** Opens, redraws or closes the panel for Neovim's command-line window as it is now. */
    void show(CommandWindowView view) {
        if (!view.open()) {
            abandoned = false;
            close(true);
            return;
        }
        if (abandoned) {
            return; // the window the user clicked away from; Neovim's close is on its way
        }
        if (canvas == null) {
            open();
        }
        if (view.grid() != null) {
            canvas.show(view.grid());
            reposition();
        }
    }

    /** Whether Neovim is in Insert mode in the window: its cursor is drawn as a bar then. */
    void setInsertMode(boolean insertMode) {
        insert = insertMode;
        if (canvas != null) {
            canvas.setInsertCursor(insertMode);
        }
    }

    /**
     * Puts the panel under Neovim's floats drawn over the same host, as a terminal draws a float
     * over the command-line window: {@code floats} keeps the panel's frame under its windows
     * (before any child named after this call, such as the status line's row), and stacks again
     * each time the panel opens, since SWT adds a new child below the others (the row too). A click
     * or the wheel falling through a window over the panel stops there. The floats that hang on the
     * command-line window (a completion's list) are placed by the panel's cells, and again when it
     * moves ({@code FloatPlacement}, "Floats of the command-line window"). Both hosts wire it so: a code
     * editor's {@code NeovimEditorController} and a page's {@code WindowPane}.
     */
    void lieUnder(FloatingWindows floats) {
        floats.keepUnder(this::control, true);
        floats.commandWindow(this::canvas);
        opened = floats::restack;
        moved = floats::placeAgain;
        cursorInFloat = floats::cursorCell;
        focusedFloat = floats::focusedFloat;
        floats.afterShow(this::compositionFollows);
    }

    /** Neovim's mode changed, or a line opened or closed: what is composed in the panel may be over ({@link GridInputMethod}). */
    void compositionFollows() {
        composingFollows.run();
    }

    /**
     * Where Neovim's cursor is while the panel has the keyboard, in the host's coordinates: in a float (a
     * {@code :} line typed here), else in the panel; {@code null} for neither.
     */
    private Rectangle cursorCell() {
        Rectangle inFloat = cursorInFloat.get();
        if (inFloat != null) {
            return inFloat;
        }
        Rectangle cell = canvas == null || canvas.isDisposed() ? null : canvas.cursorCell();
        return cell == null ? null : display.map(canvas, host, cell);
    }

    /** The panel's frame, a child of the host, or {@code null} while closed: what Neovim's floats lie over. */
    Control control() {
        return frame == null || frame.isDisposed() ? null : frame.control();
    }

    boolean isOpen() {
        return canvas != null;
    }

    boolean hasFocus() {
        return canvas != null && !canvas.isDisposed() && canvas.isFocusControl();
    }

    /**
     * Takes the focus back when a {@code :} line typed in the window ends, should anything have
     * taken it meanwhile ({@code NeovimEditorController.onCmdlineType}).
     */
    void focus() {
        if (canvas != null && !canvas.isDisposed()) {
            canvas.setFocus();
        }
    }

    /** A Vim Ctrl key the workbench delivered through a key binding ({@code SendKeyHandler}): Neovim's. */
    void ctrlKey(String nvimKey) {
        if (isOpen()) {
            commands.type(nvimKey);
        }
    }

    /** The canvas the window's cells are drawn on, or {@code null} while closed. */
    GridCanvas canvas() {
        return canvas;
    }

    private void open() {
        frame = new OverlayFrame<>(host, parent -> new GridCanvas(parent, GridCanvas.lookOf(host), SWT.NONE));
        canvas = frame.content();
        canvas.setInsertCursor(insert);
        composingFollows = GridInputMethod.install(canvas, host, this::cursorCell,
                () -> commands.place(focusedFloat.getAsInt()), commands::type); // before the key listener
        canvas.addKeyListener(KeyListener.keyPressedAdapter(this::onKey));
        canvas.addTraverseListener(this::onTraverse);
        new GridMouse(canvas, commands::mouse); // the left button and the wheel are Neovim's, in every mode
        canvas.addListener(SWT.MouseHorizontalWheel, e -> e.doit = false); // the editor under it stays put
        canvas.addListener(SWT.FocusIn, e -> stateListener.run());
        canvas.addListener(SWT.FocusOut, e -> stateListener.run());
        host.addControlListener(repositionOnResize);
        host.addPaintListener(repositionOnPaint);
        reposition();
        opened.run(); // Neovim's floats over the new frame
        canvas.setFocus();
        display.addFilter(SWT.FocusIn, abandonOnFocusElsewhere);
        stateListener.run();
    }

    private void onKey(KeyEvent e) {
        GridInputMethod.handled(e);
        String key = halves.canvasKey(e.keyCode, e.stateMask, e.character); // none for Tab: onTraverse sends it
        if (key != null) {
            commands.type(key);
        }
    }

    /**
     * Tab, Shift+Tab, Esc and Enter come as traversals, which would move the focus or close a
     * dialog; {@code doit = false} keeps them here, and they arrive as key presses ({@link #onKey}).
     */
    private void onTraverse(TraverseEvent e) {
        e.doit = false;
        if (e.detail == SWT.TRAVERSE_TAB_NEXT || e.detail == SWT.TRAVERSE_TAB_PREVIOUS) {
            commands.type(e.detail == SWT.TRAVERSE_TAB_PREVIOUS ? "<S-Tab>" : "<Tab>");
        }
    }

    /**
     * The focus went somewhere: unless it is the panel, or another control over the same editor (a
     * child of the editor, as the panel is), the window is closed. Checked once the focus has
     * settled ({@code asyncExec}): a control that hands the focus on passes it through the editor
     * for a moment before it comes back here ({@link #focus}).
     */
    private void onFocusAnywhere(Event event) {
        if (isOpen()) {
            display.asyncExec(this::closeIfFocusElsewhere);
        }
    }

    private void closeIfFocusElsewhere() {
        if (!isOpen() || canvas.isDisposed() || host.isDisposed()) {
            return;
        }
        Control focus = display.getFocusControl();
        if (focus == null || focus == canvas || isOverlayOfHost(focus)) {
            return; // nothing in Eclipse has it (another application), the panel, or another control over the same editor
        }
        abandoned = true;
        commands.close();
        close(false);
    }

    /** Whether {@code control} is inside the editor's widget (an overlay such as a float ui2 draws its line in), not the widget itself. */
    private boolean isOverlayOfHost(Control control) {
        for (Control c = control.getParent(); c != null; c = c.getParent()) {
            if (c == host) {
                return true;
            }
        }
        return false;
    }

    /**
     * Covers the editor's bottom rows, as high as the grid ({@code 'cmdwinheight'} rows), and ends
     * where the command line's rows begin ({@link #bottom}).
     */
    private void reposition() {
        if (!isOpen() || host.isDisposed() || frame.isDisposed()) {
            return;
        }
        Rectangle area = host.getClientArea();
        Point grid = canvas.gridSize();
        int bottom = bottom(area.y, area.height, OverlayFrame.lineHeight(host), commandRows.getAsInt());
        int width = Math.max(10, area.width - 2 * OverlayFrame.SIDE_PADDING);
        int height = Math.min(OverlayFrame.outerHeight(grid.y), Math.max(10, bottom - area.y));
        int x = area.x + OverlayFrame.SIDE_PADDING;
        int y = bottom - height;
        Rectangle current = frame.control().getBounds();
        if (current.x != x || current.y != y || current.width != width || current.height != height) {
            frame.control().setBounds(x, y, width, height);
            moved.run();
        }
    }

    /**
     * Where the panel ends: the top of the rows ui2 draws its line on, at the host's bottom, one
     * line high each. With {@code 'cmdheight'} 1 or more they are the command line's rows the host
     * keeps ({@code StatusLineRow}, {@code WindowPane}); with 0 the host keeps none, and the line,
     * one row, is drawn over the host's last row ({@code util/Grids}, lifted;
     * {@code util/FloatPlacement}, counted from the bottom edge). So at least one row. Never above
     * the host's top. Example: an editor 386 pixels high with lines of 17 ends the panel at 369
     * with {@code 'cmdheight'} 1 or 0, ui2's line keeping 369 to 385; at 352 with 2.
     */
    static int bottom(int areaY, int areaHeight, int lineHeight, int commandRows) {
        int rows = Math.max(1, commandRows);
        return areaY + Math.max(0, areaHeight - rows * Math.max(0, lineHeight));
    }

    /** @param refocusEditor whether the editor takes the focus back (not when it went elsewhere) */
    private void close(boolean refocusEditor) {
        if (frame == null) {
            return;
        }
        boolean hadFocus = hasFocus();
        display.removeFilter(SWT.FocusIn, abandonOnFocusElsewhere);
        if (!host.isDisposed()) {
            host.removeControlListener(repositionOnResize);
            host.removePaintListener(repositionOnPaint);
        }
        OverlayFrame<GridCanvas> old = frame;
        frame = null;
        canvas = null;
        composingFollows = () -> {
        };
        old.dispose();
        if (refocusEditor && hadFocus && !host.isDisposed()) {
            host.setFocus();
        }
        stateListener.run();
    }

    /** Called when the editor goes away. */
    void dispose() {
        close(false);
    }
}
