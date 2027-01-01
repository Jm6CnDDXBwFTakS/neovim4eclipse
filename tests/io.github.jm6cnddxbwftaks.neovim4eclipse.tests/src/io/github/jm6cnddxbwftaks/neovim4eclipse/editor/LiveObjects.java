// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.management.JMException;
import javax.management.ObjectName;

/**
 * How many objects of each of the plug-in's classes are in memory and still in use, for a test that looks for
 * objects nobody lets go of ({@link LeftoverObjectsEndToEndTest}).
 *
 * <p>Java's own class histogram answers that (what {@code jcmd <pid> GC.class_histogram} prints), asked from inside
 * through the diagnostic commands Java offers as a management bean. It collects garbage first, so what it counts is
 * held by something. It knows every class by itself: a class added next year is counted without a word here.
 */
final class LiveObjects {

    private static final String PLUGIN = "io.github.jm6cnddxbwftaks.neovim4eclipse.";

    /**
     * A line of the histogram: a rank, the number of objects, their bytes, the class. A lambda's class ends in
     * an address of its own, which is left out, so that the lambdas of one class are counted together:
     *
     * <pre>
     *   12:            42           5376  io.github...editor.CaretSync
     *   97:            20            480  io.github...editor.CaretSync$$Lambda/0x00000600017e49f8
     * </pre>
     */
    private static final Pattern LINE = Pattern.compile(
            "^\\s*\\d+:\\s+(\\d+)\\s+\\d+\\s+" + Pattern.quote(PLUGIN) + "([^\\s/]+)", Pattern.MULTILINE);

    private LiveObjects() {
    }

    /** The plug-in's classes (their names without the common package) and how many objects of each are in use. */
    static Map<String, Integer> count() {
        String histogram;
        try {
            histogram = (String) ManagementFactory.getPlatformMBeanServer().invoke(
                    new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
                    new Object[] { new String[0] }, new String[] { String[].class.getName() });
        } catch (JMException e) {
            throw new AssertionError("this Java gives no class histogram", e); // every OpenJDK does
        }
        Map<String, Integer> counts = new TreeMap<>();
        Matcher line = LINE.matcher(histogram);
        while (line.find()) {
            counts.merge(line.group(2), Integer.parseInt(line.group(1)), Integer::sum);
        }
        return counts;
    }

    /**
     * The classes with at least {@code more} objects more in {@code after} than in {@code before}, each with both
     * numbers, such as {@code editor.CaretSync=2 -> 7}.
     */
    static Map<String, String> grown(Map<String, Integer> before, Map<String, Integer> after, int more) {
        Map<String, String> grown = new TreeMap<>();
        after.forEach((name, now) -> {
            int then = before.getOrDefault(name, 0);
            if (now - then >= more) {
                grown.put(name, then + " -> " + now);
            }
        });
        return grown;
    }
}
