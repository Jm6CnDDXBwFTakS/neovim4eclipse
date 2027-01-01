// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.core.runtime.IProduct;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.Version;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EclipseDescription;

/**
 * The facts of {@link EclipseDescription}, asked of the Eclipse the plug-in runs in. A program built
 * on Eclipse may lack the Platform's bundle, a product, or the bundle that defines it; each is then
 * {@code ""}, and the description says what is left.
 */
public final class RunningEclipse {

    /** The bundle whose version is the Eclipse release, 4.42.0. */
    private static final String PLATFORM = "org.eclipse.platform";

    private RunningEclipse() {
    }

    /** With the release, {@code 4.42.0}: for {@code :checkhealth}. Any thread. */
    public static EclipseDescription byRelease() {
        return describe(versionOf(PLATFORM));
    }

    /** With the exact build, {@code 4.42.0.I20261125-2300}, if it is known: for a problem report. Any thread. */
    public static EclipseDescription byBuild() {
        return describe(EclipseDescription.buildOf(versionOf(PLATFORM), System.getProperty("eclipse.buildId", "")));
    }

    private static EclipseDescription describe(String version) {
        IProduct product = Platform.getProduct();
        String name = product == null || product.getName() == null ? "" : product.getName();
        Bundle own = product == null ? null : product.getDefiningBundle();
        return new EclipseDescription(version, name, own == null ? "" : threeNumbers(own.getVersion()),
                EclipseDescription.partsText(RunningEclipse::versionOf));
    }

    /** A bundle's version without its qualifier, {@code 3.141.0}, or {@code ""} if Eclipse has no such bundle. */
    private static String versionOf(String bundle) {
        Bundle found = Platform.getBundle(bundle);
        return found == null ? "" : threeNumbers(found.getVersion());
    }

    /** {@code 3.141.0} of {@code 3.141.0.v20261104-1024}. */
    public static String threeNumbers(Version version) {
        return version.getMajor() + "." + version.getMinor() + "." + version.getMicro();
    }
}
