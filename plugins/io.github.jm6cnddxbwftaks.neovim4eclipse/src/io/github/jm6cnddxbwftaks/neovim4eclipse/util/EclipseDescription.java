// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Says which Eclipse the plug-in runs in, for {@code :checkhealth neovim4eclipse} and the problem
 * report: one line that names it, and one with the versions of the Eclipse parts the plug-in
 * depends on most.
 *
 * <h2>Why the parts too</h2>
 * The number people know an Eclipse by, 4.42, is the version of the bundle
 * {@code org.eclipse.platform}. The plug-in also installs into other programs built on Eclipse, and
 * those need not have that bundle: then there is no such number, only the program's own name and
 * version. Every one of them has the {@link #PARTS}, since the plug-in's feature
 * and {@code MANIFEST.MF} require them, and their versions say which Eclipse the program was built on. Examples:
 *
 * <pre>
 *   Eclipse 4.42.0 (Eclipse IDE for Java Developers)
 *   Eclipse parts: workbench 3.141.0, text editor 3.20.300, jface.text 3.32.0, SWT 3.136.0
 *
 *   DBeaver 26.3.1, built on Eclipse
 *   Eclipse parts: workbench 3.139.0, ...
 * </pre>
 *
 * Pure Java, unit-tested without Eclipse; {@code editor/RunningEclipse} asks Eclipse for the facts.
 *
 * @param version        the Platform's version or build, or {@code ""} without the Platform's bundle
 * @param product        the program's name, {@code Eclipse IDE for Java Developers}, or {@code ""}
 * @param productVersion the program's own version, or {@code ""}; said only without {@code version},
 *                       since the Eclipse IDE's packages count as the Platform does
 * @param parts          the {@link #PARTS}' versions, as {@link #partsText} writes them
 */
public record EclipseDescription(String version, String product, String productVersion, String parts) {

    /**
     * The parts named, by bundle: the workbench, whose version the plug-in's feature checks at
     * install; the text editors Neovim attaches to; the text widget's model and viewer; the widgets.
     * A few, not all the plug-in requires: a line that is read, not a list that is skipped.
     */
    public static final Map<String, String> PARTS = namesByBundle();

    private static Map<String, String> namesByBundle() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("org.eclipse.ui.workbench", "workbench");
        m.put("org.eclipse.ui.workbench.texteditor", "text editor");
        m.put("org.eclipse.jface.text", "jface.text");
        m.put("org.eclipse.swt", "SWT");
        return Collections.unmodifiableMap(m);
    }

    /**
     * The exact build of {@code release}, for a problem report: {@code 4.42.0.I20261125-2300} for
     * release {@code 4.42.0}. The launcher sets it as {@code eclipse.buildId}, where another program
     * built on Eclipse puts its own build ({@code 26.3.1}): only one that continues the release's
     * number is Eclipse's, else the release alone is given.
     *
     * @param release the Platform's version, or {@code ""} without it
     * @param buildId {@code eclipse.buildId}, or {@code ""} if it is not set
     */
    public static String buildOf(String release, String buildId) {
        return !release.isBlank() && buildId.startsWith(release + ".") ? buildId : release;
    }

    /**
     * The {@link #PARTS} with their versions, {@code workbench 3.141.0, text editor 3.20.300, ...}.
     *
     * @param versionOf a bundle's version by its name, or {@code null} or blank if it is not there
     */
    public static String partsText(Function<String, String> versionOf) {
        List<String> texts = PARTS.entrySet().stream().map(part -> {
            String version = versionOf.apply(part.getKey());
            return part.getValue() + " " + (version == null || version.isBlank() ? "unknown" : version);
        }).toList();
        return String.join(", ", texts);
    }

    /**
     * This Eclipse without the word in front, for a list whose item is named Eclipse:
     * {@code 4.42.0 (Eclipse IDE for Java Developers)}, {@code DBeaver 26.3.1, built on Eclipse}, or
     * {@code ""} if neither a version nor a name is known.
     */
    public String text() {
        if (!version.isBlank()) {
            return product.isBlank() ? version : version + " (" + product + ")";
        }
        if (product.isBlank()) {
            return "";
        }
        return product + (productVersion.isBlank() ? "" : " " + productVersion) + ", built on Eclipse";
    }

    /** The same as a line of its own: {@code Eclipse 4.42.0 (...)}, {@code DBeaver 26.3.1, built on Eclipse}. */
    public String line() {
        if (!version.isBlank()) {
            return "Eclipse " + text();
        }
        return product.isBlank() ? "Eclipse version unknown" : text();
    }
}
