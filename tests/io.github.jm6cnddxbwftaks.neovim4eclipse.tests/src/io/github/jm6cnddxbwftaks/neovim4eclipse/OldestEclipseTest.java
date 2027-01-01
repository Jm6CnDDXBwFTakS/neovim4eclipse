// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.core.runtime.Platform;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Version;

/**
 * The version by which the feature refuses an older Eclipse is the oldest supported Eclipse's own.
 *
 * <p>The feature's {@code <requires>} names one bundle, the workbench, since every Eclipse release
 * raises its version: 3.134.0 is 2024-12's. These tests run in that release
 * ({@code <eclipse-repo.url>} in the root {@code pom.xml}), so the workbench running here is the one
 * to name. Too low a number would let the plug-in install where it was never built for; too high a
 * one would refuse the oldest Eclipse the README promises. That the feature holds the same number as
 * the {@code pom.xml} is {@code VersionConsistencyTest}'s part.
 */
class OldestEclipseTest {

    @Test
    void theFeatureAsksForThisEclipsesWorkbench() {
        Version running = Platform.getBundle("org.eclipse.ui.workbench").getVersion();
        assertEquals(System.getProperty("eclipse.workbench.version"),
                running.getMajor() + "." + running.getMinor() + "." + running.getMicro(),
                "<eclipse.workbench.version> in the root pom.xml (docs/UPGRADING.md, \"Eclipse release\")");
    }
}
