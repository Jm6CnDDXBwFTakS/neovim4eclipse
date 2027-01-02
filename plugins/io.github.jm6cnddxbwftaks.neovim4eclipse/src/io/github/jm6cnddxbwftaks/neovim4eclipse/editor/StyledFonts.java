// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Device;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;

/**
 * The bold and italic versions of a font, made when first asked for and kept until the font changes:
 * SWT has no "this font, bold", and a {@link Font} made here is the system's until it is disposed.
 * Example: {@code gc.setFont(fonts.of(text.getFont(), true, false))} in a paint listener, and
 * {@link #dispose} when the widget goes. UI thread.
 */
final class StyledFonts {

    private final Device device;
    private Font bold;
    private Font italic;
    private Font boldItalic;
    private Font base; // the font the styled ones were made from

    StyledFonts(Device device) {
        this.device = device;
    }

    /** {@code font} in the style asked for; {@code font} itself when neither is. */
    Font of(Font font, boolean isBold, boolean isItalic) {
        if (!isBold && !isItalic) {
            return font;
        }
        if (base != font) {
            dispose();
            base = font;
        }
        if (isBold && isItalic) {
            return boldItalic != null ? boldItalic : (boldItalic = styled(font, SWT.BOLD | SWT.ITALIC));
        }
        if (isBold) {
            return bold != null ? bold : (bold = styled(font, SWT.BOLD));
        }
        return italic != null ? italic : (italic = styled(font, SWT.ITALIC));
    }

    private Font styled(Font font, int style) {
        FontData[] data = font.getFontData();
        for (FontData d : data) {
            d.setStyle(d.getStyle() | style);
        }
        return new Font(device, data);
    }

    void dispose() {
        for (Font f : new Font[] { bold, italic, boldItalic }) {
            if (f != null && !f.isDisposed()) {
                f.dispose();
            }
        }
        bold = null;
        italic = null;
        boldItalic = null;
    }
}
