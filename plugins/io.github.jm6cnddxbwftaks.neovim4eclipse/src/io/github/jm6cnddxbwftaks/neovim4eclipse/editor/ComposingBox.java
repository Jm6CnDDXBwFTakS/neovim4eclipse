// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Event;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * The text an input method is still composing, drawn in a small box over Neovim's cursor, underlined as
 * input methods mark it. Neovim does not have that text yet, so none of its windows can show it. Example:
 * {@code :e } and Japanese {@code ka}: か stands right after the {@code :e }.
 *
 * <p>Used where the keys are Neovim's: in a text editor ({@link LineInputMethod}), and in the command-line
 * window and the page editors on macOS ({@link GridInputMethod}).
 *
 * <p>UI thread only.
 */
final class ComposingBox {

    private final Canvas host;
    private final GridCanvas.Look look;
    /** {@code null} until something is composed. */
    private Canvas box;
    private String text = "";

    /** @param host what Neovim's windows are drawn over ({@link FloatingWindows}): the box is its child, over them all */
    ComposingBox(Canvas host) {
        this.host = host;
        this.look = GridCanvas.lookOf(host);
    }

    /** Draws {@code composing} over {@code cell} (in the host's coordinates); hides the box when either is missing. */
    void show(String composing, Rectangle cell) {
        text = composing;
        if (text.isEmpty() || cell == null) {
            hide();
            return;
        }
        if (box == null || box.isDisposed()) {
            box = new Canvas(host, SWT.NO_FOCUS | SWT.NO_BACKGROUND);
            box.addListener(SWT.Paint, this::paint);
        }
        GC gc = new GC(host);
        Point size;
        try {
            gc.setFont(look.font());
            size = gc.textExtent(text);
        } finally {
            gc.dispose();
        }
        // macOS measures Japanese higher than a row (19 points for a row of 14) though its characters fit
        // one: as high as that, the underline lay below the row, on a page's last row out of sight.
        int height = PlatformUtil.isMac() ? cell.height : Math.max(size.y, cell.height);
        box.setBounds(cell.x, cell.y, size.x + 2, height);
        box.moveAbove(null);
        box.setVisible(true);
        box.redraw();
    }

    /** The cursor may be elsewhere now. For a paint: nothing is moved, and so painted again, that stands right. */
    void moveTo(Rectangle cell) {
        if (isShown() && cell != null && !box.getLocation().equals(new Point(cell.x, cell.y))) {
            box.setLocation(cell.x, cell.y);
        }
    }

    void hide() {
        if (box != null && !box.isDisposed()) {
            box.setVisible(false);
        }
    }

    /**
     * Puts the composing text back over Neovim's windows, after they were stacked
     * ({@code FloatingWindows}). Why: under Wayland, SWT raises a control asked to lie above one
     * sibling over all of them, so a window drawn while the user composes would cover the text.
     * Elsewhere it is on top already.
     */
    void raise() {
        if (isShown()) {
            box.moveAbove(null);
        }
    }

    void dispose() {
        if (box != null && !box.isDisposed()) {
            box.dispose();
        }
    }

    /** The box itself, for tests; {@code null} before the first composition. */
    Canvas control() {
        return box;
    }

    private boolean isShown() {
        return box != null && !box.isDisposed() && box.getVisible();
    }

    /** The composing text, in the host's colors and font. */
    private void paint(Event e) {
        Rectangle area = box.getClientArea();
        e.gc.setBackground(GridCanvas.color(look.background()));
        e.gc.fillRectangle(area);
        e.gc.setForeground(GridCanvas.color(look.foreground()));
        e.gc.setFont(look.font());
        e.gc.drawString(text, 1, 0, true);
        int baseline = area.height - 1;
        e.gc.drawLine(1, baseline, area.width - 1, baseline);
    }
}
