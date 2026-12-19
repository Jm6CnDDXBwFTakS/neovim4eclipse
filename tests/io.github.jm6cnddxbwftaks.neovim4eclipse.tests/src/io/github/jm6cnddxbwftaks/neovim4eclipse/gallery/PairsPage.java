// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.gallery;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A gallery page that shows each picture in the light and the dark theme side by side, with what
 * the person looks for above it: {@code search.html} ({@code SearchGalleryTest}) and
 * {@code status.html} ({@code StatusGalleryTest}). One page layout, so the two pages read alike and
 * a change of style is made once.
 * <p>
 * Example: a row {@code ("After /fox", "Every fox has a background...", [light img, dark img])}
 * becomes a heading, a paragraph and two figures captioned "light" and "dark".
 */
public final class PairsPage {

    /** One picture's row: its title, what to look for, and one cell per theme. */
    public record Row(String title, String lookFor, List<Cell> cells) {
    }

    /**
     * One theme's figure in a row: {@code html} is an {@code <img>} ({@link GalleryCamera#img}) or a
     * {@code <p class="missing">} saying why it is not there; put in as it is (the caller escapes).
     */
    public record Cell(String theme, String html) {
    }

    private PairsPage() {
    }

    /**
     * Writes {@code dir/name}: {@code heading} as the page's title, {@code intro} (HTML, the caller
     * escapes) under it, then the rows. Titles and texts of the rows are escaped here.
     */
    public static void write(Path dir, String name, String title, String heading, String intro, List<Row> rows)
            throws IOException {
        StringBuilder body = new StringBuilder();
        for (Row row : rows) {
            body.append("<h2>").append(escape(row.title())).append("</h2>\n<p>").append(escape(row.lookFor()))
                    .append("</p>\n<div class=\"pair\">");
            for (Cell cell : row.cells()) {
                body.append("<figure><figcaption>").append(escape(cell.theme())).append("</figcaption>")
                        .append(cell.html()).append("</figure>");
            }
            body.append("</div>\n");
        }
        String page = """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>""" + escape(title) + """
                </title>
                <style>
                :root { --bg: #f7f7f4; --fg: #1d1f1c; --muted: #5d6259; --line: #d9dbd3; --card: #ffffff; }
                @media (prefers-color-scheme: dark) { :root { --bg: #171916; --fg: #e8e9e4; --muted: #a3a89d;
                  --line: #33362f; --card: #20231f; color-scheme: dark } }
                body { background: var(--bg); color: var(--fg); font: 15px/1.5 system-ui, sans-serif; margin: 0;
                  padding-block: 24px; padding-left: max(16px, env(safe-area-inset-left, 0px));
                  padding-right: max(16px, env(safe-area-inset-right, 0px)); }
                main { max-width: 1500px; margin: 0 auto; }
                h2 { font-size: 1rem; margin: 28px 0 4px; border-top: 1px solid var(--line); padding-top: 14px; }
                p { max-width: 70ch; margin: 0 0 10px; color: var(--muted); }
                .pair { display: flex; flex-wrap: wrap; gap: 16px; }
                figure { margin: 0; background: var(--card); border: 1px solid var(--line); border-radius: 6px;
                  padding: 10px; min-width: 0; }
                figcaption { font-weight: 600; margin-bottom: 6px; }
                img { max-width: 100%; height: auto; display: block; }
                .missing { font-style: italic; }
                </style></head><body><main>
                <h1>""" + escape(heading) + "</h1>\n<p>" + intro + "</p>\n" + body + "</main></body></html>\n";
        Files.writeString(dir.resolve(name), page, StandardCharsets.UTF_8);
    }

    /** {@code text} safe in HTML text and attribute values. */
    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
