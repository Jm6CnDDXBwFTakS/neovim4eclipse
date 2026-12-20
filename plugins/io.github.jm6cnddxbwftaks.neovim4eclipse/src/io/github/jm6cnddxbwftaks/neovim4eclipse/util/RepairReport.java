// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.regex.Pattern;

/**
 * The Error Log's report of a repair: Neovim's copy of a document differed from Eclipse's in a line
 * no recorded change explains, and a push wrote Eclipse's lines into Neovim's buffer
 * ({@code sync/TextRepairs}).
 *
 * <h2>What it says, and what it leaves out</h2>
 * Enough to reproduce and fix the cause: where the copies differed (line numbers, line counts),
 * when the repair ran ({@code at Esc}, {@code after a save}), what kind of file it was, and the
 * versions. Nothing of the file itself: no text, and not even its name or folder, since a log is
 * meant to be shared in an issue, and a folder holds the account's name. Example:
 *
 * <pre>
 * Neovim's copy of a .java file in the Java Editor differed from Eclipse's, and Eclipse's lines were
 * written into Neovim's: Neovim's line 12 (of 40) differed from Eclipse's line 12 (of 41), and no
 * change explains it. Found at Esc. Neovim 0.12.6, Neovim for Eclipse 0.2.16. Please report it,
 * with this message (it holds no text of the file): https://…/issues
 * </pre>
 *
 * @param fileKind      what the file is, from {@link #fileKind} ({@code "a .java file in the Java Editor"})
 * @param when          when the push ran, as a phrase ({@code "at Esc"}, {@code "after a save"})
 * @param neovimLine    the first differing line in Neovim's copy, 0-based
 * @param documentLine  the same line in Eclipse's copy, 0-based
 * @param neovimLines   how many lines Neovim's copy had
 * @param documentLines how many lines Eclipse's copy has
 * @param neovimVersion the running Neovim's version, or {@code ""} if unknown
 * @param pluginVersion this plug-in's version, or {@code ""} if unknown
 */
public record RepairReport(String fileKind, String when, int neovimLine, int documentLine, int neovimLines,
        int documentLines, String neovimVersion, String pluginVersion) {

    /** Where users report a problem. */
    public static final String ISSUES_URL = "https://github.com/Jm6CnDDXBwFTakS/neovim4eclipse/issues";

    /** The Error Log's message. */
    public String message() {
        StringBuilder m = new StringBuilder("Neovim's copy of ").append(fileKind)
                .append(" differed from Eclipse's, and Eclipse's lines were written into Neovim's: Neovim's line ")
                .append(neovimLine + 1).append(" (of ").append(neovimLines).append(") differed from Eclipse's line ")
                .append(documentLine + 1).append(" (of ").append(documentLines).append("), and no change explains it.")
                .append(" Found ").append(when).append('.');
        String versions = versions();
        if (!versions.isEmpty()) {
            m.append(' ').append(versions).append('.');
        }
        return m.append(" Please report it, with this message (it holds no text of the file): ").append(ISSUES_URL)
                .toString();
    }

    /** A file extension that may be shown: short, and ASCII letters and digits only ({@code java}, {@code 7z}, {@code properties}). */
    private static final Pattern EXTENSION = Pattern.compile("[A-Za-z0-9]{1,10}");

    private String versions() {
        String neovim = neovimVersion.isBlank() ? "" : "Neovim " + neovimVersion;
        String plugin = pluginVersion.isBlank() ? "" : "Neovim for Eclipse " + pluginVersion;
        return neovim.isEmpty() || plugin.isEmpty() ? neovim + plugin : neovim + ", " + plugin;
    }

    /**
     * What a file is, without its name: its extension and the editor showing it. Examples:
     * {@code ("Main.java", "Java Editor")} is {@code "a .java file in the Java Editor"},
     * {@code ("Makefile", "Text Editor")} {@code "a file without extension in the Text Editor"},
     * and with no editor name {@code "a .java file"}.
     *
     * <p>Only what looks like an extension is shown: what follows a name's last dot can be a part of
     * the name itself, and these texts are pasted into public issues. {@code Offer Dr. Smith} and
     * {@code notes.acme-merger} are {@code "a file with another extension"} ({@link #EXTENSION}).
     */
    public static String fileKind(String fileName, String editorName) {
        String name = fileName == null ? "" : fileName;
        int dot = name.lastIndexOf('.');
        String extension = dot > 0 ? name.substring(dot + 1) : "";
        String kind = extension.isEmpty() ? "a file without extension"
                : EXTENSION.matcher(extension).matches() ? "a ." + extension + " file" : "a file with another extension";
        return editorName == null || editorName.isBlank() ? kind : kind + " in the " + editorName;
    }
}
