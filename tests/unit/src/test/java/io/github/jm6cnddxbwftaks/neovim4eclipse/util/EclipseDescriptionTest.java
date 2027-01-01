// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

class EclipseDescriptionTest {

    private static EclipseDescription of(String version, String product, String productVersion) {
        return new EclipseDescription(version, product, productVersion, "");
    }

    @Test
    void anEclipseIsNamedByItsRelease() {
        EclipseDescription ide = of("4.42.0", "Eclipse IDE for Java Developers", "4.42.0");
        assertEquals("4.42.0 (Eclipse IDE for Java Developers)", ide.text());
        assertEquals("Eclipse 4.42.0 (Eclipse IDE for Java Developers)", ide.line());
        assertEquals("Eclipse 4.42.0", of("4.42.0", "", "").line());
    }

    /** Without the Platform's bundle the release is not known: the program is what can be named. */
    @Test
    void anotherProgramIsNamedByItsOwnNameAndVersion() {
        EclipseDescription program = of("", "DBeaver", "26.3.1");
        assertEquals("DBeaver 26.3.1, built on Eclipse", program.text());
        assertEquals("DBeaver 26.3.1, built on Eclipse", program.line());
        assertEquals("DBeaver, built on Eclipse", of("", "DBeaver", "").line());
    }

    @Test
    void withNeitherItSaysSo() {
        assertEquals("", of("", "", "").text(), "the report's item then says unknown");
        assertEquals("Eclipse version unknown", of("", "", "26.3.1").line());
    }

    @Test
    void onlyABuildOfThatReleaseIsEclipsesBuild() {
        assertEquals("4.42.0.I20261125-2300", EclipseDescription.buildOf("4.42.0", "4.42.0.I20261125-2300"));
        assertEquals("4.42.0", EclipseDescription.buildOf("4.42.0", "26.3.1.202612201820"), "another program's own build");
        assertEquals("4.4.0", EclipseDescription.buildOf("4.4.0", "4.4.01"), "the number goes on, so it is another");
        assertEquals("4.42.0", EclipseDescription.buildOf("4.42.0", ""));
        assertEquals("", EclipseDescription.buildOf("", "4.42.0.I20261125-2300"), "no Platform: the program is named");
    }

    @Test
    void thePartsComeInOrderAndAMissingOneIsSaid() {
        Map<String, String> bundles = Map.of("org.eclipse.ui.workbench", "3.141.0", "org.eclipse.swt", "3.136.0",
                "org.eclipse.ui.workbench.texteditor", "3.20.300");
        assertEquals("workbench 3.141.0, text editor 3.20.300, jface.text unknown, SWT 3.136.0",
                EclipseDescription.partsText(bundles::get));
    }
}
