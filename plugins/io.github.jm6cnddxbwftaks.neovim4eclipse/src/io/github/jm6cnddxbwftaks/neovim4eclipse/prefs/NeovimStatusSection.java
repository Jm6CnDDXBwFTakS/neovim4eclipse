// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.prefs;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.layout.PixelConverter;
import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;

import io.github.jm6cnddxbwftaks.neovim4eclipse.dialogs.CopyField;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GetNeovimText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LabelText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimOption;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimRelease;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimProbe;

/**
 * The Neovim group of the preference page: which Neovim this Eclipse runs, and nothing to edit. A
 * note says what it found, for example
 * {@code Found: dedicated Neovim X.Y.Z, checked, /home/you/.local/share/neovim4eclipse-plugin/neovim/la/bin/nvim},
 * or the program named by the startup option {@code -Dneovim4eclipse.nvim} ({@link NeovimOption});
 * then the <em>Get Neovim X.Y.Z...</em> button ({@link GetNeovim}), and the help: how to run
 * another Neovim, with a link to the README section on it.
 *
 * <p>Until 0.2.1 this was the "Neovim program" field, with Browse. The program is now a startup
 * option, read once when Eclipse starts, so there is nothing here to type or apply (why:
 * {@link NeovimOption}). The note stays, as the one place that shows which Neovim runs.
 *
 * <p>When the note finds the dedicated Neovim, current ({@link NvimProbe.Note#current}), there is
 * nothing to get: the button is hidden, and a small <em>Reinstall...</em> link under the note
 * opens the same Get Neovim dialog, for a copy damaged in a way {@code --version} does not show.
 * Example:
 *
 * <pre>
 *   Found: dedicated Neovim X.Y.Z, checked, /home/you/.local/share/neovim4eclipse-plugin/neovim/la/bin/nvim
 *   Reinstall...
 * </pre>
 *
 * The note is a {@link Label} and the link a {@link Link} of its own, not one {@code Link} for both:
 * a {@code Link} reads {@code <a>...</a>} in its text as a link, and the note shows paths that
 * anyone who can name a folder chooses ({@link #labelText}). A note that reports a problem (Neovim
 * would not start: {@link NvimProbe.Note#problem}) is shown in the theme's error color
 * ({@link JFacePreferences#ERROR_COLOR}, which dark themes brighten); the text says the same, so the
 * color is not needed to tell what is wrong.
 *
 * <h2>Why the note is computed off the UI thread</h2>
 * It may hash the dedicated Neovim (the first time) or run the named program's {@code --version}
 * ({@link NvimProbe#describe}), which can take a moment and could hang on a broken program. So it
 * runs on a background thread when the page opens and after each install, and its answer is shown
 * only if no newer probe started meanwhile ({@link #generation}).
 *
 * <h2>What it is given</h2>
 * The section uses SWT and JFace only, so the SWT tests run it without a workbench. Everything it
 * needs from outside comes through its constructor: the option's value, the probe that turns it into
 * a note, and {@link Actions}, what its button and links do. The page passes the real ones
 * ({@link NeovimPreferencePage}: {@code NeovimOption::value}, {@code NvimProbe::describe},
 * {@link WorkbenchSectionActions}); a test passes a fixed note and actions that record what was asked.
 */
final class NeovimStatusSection {

    /**
     * What the section's button and links do outside it: the Get Neovim dialog, the event after an
     * install, the external browser. In Eclipse, {@link WorkbenchSectionActions} hands each call to
     * {@link GetNeovim} and {@link ExternalBrowser}; the menu entry and the "Neovim not started"
     * notice call those two directly, being workbench code anyway.
     */
    interface Actions {

        /** Opens Get Neovim's confirmation over {@code shell} ({@link GetNeovim#open(Shell)}). */
        void openGetNeovim(Shell shell);

        /** Runs {@code listener} on the UI thread after each successful install ({@link GetNeovim#addListener}). */
        void addInstallListener(Runnable listener);

        /** Stops {@link #addInstallListener}'s calls; the section does this when it is disposed. */
        void removeInstallListener(Runnable listener);

        /** Opens {@code url}, an https page, in the external browser ({@link ExternalBrowser#open(String)}). */
        void openLink(String url);
    }

    /** Width at which the note and the help wrap, rather than widening the dialog. */
    private static final int WRAP_WIDTH = 400;

    /** The link under the note when the dedicated Neovim is current. */
    static final String REINSTALL = "Reinstall...";

    /**
     * The README section the help's link opens: how to name a Neovim of your own, for one start or in
     * {@code eclipse.ini}, and the {@code --launcher.appendVmargs} catch. It is what the help is about,
     * where the section before it ("Finding Neovim") is about the dedicated Neovim's folders and check.
     */
    static final String OWN_NEOVIM_URL = "https://github.com/Jm6CnDDXBwFTakS/neovim4eclipse#using-a-neovim-of-your-own";

    /**
     * The help under the note, in four rows: {@link #HELP_LEAD}, the command ({@link #HELP_COMMAND}),
     * the link {@link #HELP} right under it, and {@link #HELP_TAIL}. Each is whole on its own: what
     * runs and how to name another program, the command, where it is explained in full, then when
     * to use it (the two cases the option is for: no official build to run, and a security fix you
     * need in a newer Neovim before Get Neovim offers it) and what it costs.
     *
     * <p>The command is a row of its own, in a field with a Copy button ({@link CopyField}, as in the
     * dialogs), so it reads as the line to type and is copied whole. Wrapped with the rest, it broke
     * at the {@code /} of its path ({@code -Dneovim4eclipse.nvim=/} on one line, {@code path/to/nvim}
     * on the next); set off only by spaces in one block of text, it sat cramped between the sentences.
     *
     * <p>The link is a row of its own, right under the command it explains (the README section says
     * how to put the line in {@code eclipse.ini}, or pass it on macOS), with no gap between them, so
     * the two read as one block; a little room sets that block apart from the text above and below
     * ({@link #COMMAND_ROOM_DLUS}).
     */
    static final String HELP_LEAD = "Neovim for Eclipse runs the dedicated Neovim, which \"Get Neovim\" installs and "
            + "the plug-in checks at every start. To run another Neovim program instead, start Eclipse with:";

    /** The command line in the help: {@code -vmargs -Dneovim4eclipse.nvim=/path/to/nvim}, a Windows path on Windows. */
    static final String HELP_COMMAND = NeovimOption.commandLine(NeovimOption.exampleProgram());

    /**
     * The help's one link, under the command: the README's {@link #OWN_NEOVIM_URL}. Its href is that
     * URL, so the system's <i>Copy Link</i> (macOS's context menu on a link) copies the address; a
     * bare {@code <a>} gave it the link's words. A click opens the constant, not the href handed back.
     */
    static final String HELP = "<a href=\"" + OWN_NEOVIM_URL + "\">Using a Neovim of your own</a>";

    /** The help's last row: when to name another program, and what it costs. */
    static final String HELP_TAIL = "Use it only where the dedicated Neovim cannot run (a system with no official "
            + "build), or for a newer Neovim with a security fix you need that \"Get Neovim\" does not offer yet. That "
            + "program runs unchecked and unsupported, so be sure it is Neovim.";

    /**
     * The room above the help's command and below its link, before halving, over the layout's own
     * row spacing, in dialog units (a DLU is about 2 px). The command's indent is four times this.
     */
    private static final int COMMAND_ROOM_DLUS = 3;

    /**
     * What the section found, in a {@link Label}, never a {@link Link}: the text holds paths (the
     * option's program, the entries of the plug-in's Neovim folder), and a Link would turn an
     * {@code <a>...</a>} in a folder's name into a link. The one link, Reinstall..., is a control of
     * its own ({@link #reinstall}).
     */
    private final Label note;
    /**
     * The entries of the plug-in's Neovim folder it no longer uses ({@link NvimProbe.Note#unused}), a
     * Label of its own under the note: always in the normal color, as they are no part of the
     * problem the note may report (before, one Label held both, all in the error color).
     */
    private final Label unused;
    /** {@code <a>Reinstall...</a>} under the note, shown only while the dedicated Neovim is current. */
    private final Link reinstall;
    private final Button getNeovim;
    /** Bumped on every probe; a probe's answer is used only if it still matches. */
    private final AtomicInteger generation = new AtomicInteger();
    /** The option's value ({@link NeovimOption#value}); tests give their own. */
    private final Supplier<String> configured;
    /** What the note says for a value: {@link NvimProbe#describe}, which looks on disk; tests give their own. */
    private final Function<String, NvimProbe.Note> describe;

    /**
     * Fills {@code parent}, a one-column grid, and starts the first probe. Example, as the page
     * builds it: {@code new NeovimStatusSection(group, NeovimOption::value, NvimProbe::describe,
     * new WorkbenchSectionActions())}; the checks gallery passes a note of its own instead, such as
     * "No dedicated Neovim yet" though the machine has one.
     *
     * @param configured the option's value ({@link NeovimOption#value})
     * @param describe   the note for a value ({@link NvimProbe#describe}); called off the UI thread
     * @param actions    what the button and the links do
     */
    NeovimStatusSection(Composite parent, Supplier<String> configured, Function<String, NvimProbe.Note> describe,
            Actions actions) {
        this.configured = configured;
        this.describe = describe;
        note = new Label(parent, SWT.WRAP); // wraps at its width hint, as the help below does
        note.setLayoutData(fullRow(WRAP_WIDTH));
        unused = new Label(parent, SWT.WRAP);
        unused.setLayoutData(fullRow(WRAP_WIDTH));
        setVisible(unused, false);

        reinstall = new Link(parent, SWT.NONE);
        reinstall.setText("<a>" + REINSTALL + "</a>");
        reinstall.setToolTipText("Install the dedicated Neovim again, for a copy that is damaged");
        reinstall.setLayoutData(new GridData(SWT.BEGINNING, SWT.TOP, false, false));
        reinstall.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> actions.openGetNeovim(parent.getShell())));
        setVisible(reinstall, false);

        // Shown only when the note offers it (show): not with Reinstall, and not while the option names
        // another program and the dedicated Neovim checks out. After an install the note probes again.
        getNeovim = new Button(parent, SWT.PUSH);
        getNeovim.setText(GetNeovimText.label(NeovimRelease.bundled()));
        getNeovim.setToolTipText("Install the dedicated Neovim the plug-in needs, downloaded or from a file, "
                + "into " + NvimExecutable.dedicatedFolder());
        getNeovim.setLayoutData(new GridData(SWT.BEGINNING, SWT.TOP, false, false));
        getNeovim.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> actions.openGetNeovim(parent.getShell())));
        Runnable afterInstall = () -> {
            if (!note.isDisposed()) {
                probe();
            }
        };
        actions.addInstallListener(afterInstall);
        getNeovim.addDisposeListener(e -> actions.removeInstallListener(afterInstall));

        PixelConverter dlus = new PixelConverter(parent);
        int room = dlus.convertVerticalDLUsToPixels(COMMAND_ROOM_DLUS) / 2; // half: a hint of room, not a gap
        Label lead = new Label(parent, SWT.WRAP);
        lead.setText(LabelText.literal(HELP_LEAD));
        lead.setLayoutData(fullRow(WRAP_WIDTH));
        // The command and its link, one block: a composite of its own, as the group's layout puts its
        // row spacing between any two rows (and a negative indent only shortens a row, it does not
        // pull it up).
        Composite block = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().spacing(0, 0).applyTo(block);
        GridData blockData = fullRow(WRAP_WIDTH);
        blockData.verticalIndent = room;
        blockData.horizontalIndent = dlus.convertHorizontalDLUsToPixels(4 * COMMAND_ROOM_DLUS);
        block.setLayoutData(blockData);
        // A field with a Copy button, like the dialogs' commands, so the line is copied whole.
        Composite command = CopyField.create(block, HELP_COMMAND);
        command.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Link help = new Link(block, SWT.NONE);
        help.setText(HELP);
        help.setLayoutData(new GridData(SWT.BEGINNING, SWT.TOP, false, false)); // one line: never wraps
        help.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> actions.openLink(OWN_NEOVIM_URL)));
        Label tail = new Label(parent, SWT.WRAP);
        tail.setText(LabelText.literal(HELP_TAIL));
        GridData tailData = fullRow(WRAP_WIDTH);
        tailData.verticalIndent = room;
        tail.setLayoutData(tailData);
        probe();
    }

    /** Layout data for a control on a row of its own; {@code widthHint} lets wrapping text wrap. */
    private static GridData fullRow(int widthHint) {
        GridData data = new GridData(SWT.FILL, SWT.TOP, true, false);
        data.widthHint = widthHint;
        return data;
    }

    /**
     * Shows a note: its text, in the error color if it reports a problem; the unused entries under
     * it, if any; and the Get Neovim button when the note offers it ({@link NvimProbe.Note#getNeovim}),
     * or the Reinstall link when the dedicated Neovim is current.
     */
    private void show(NvimProbe.Note shown) {
        note.setText(labelText(shown));
        unused.setText(shown.unused() == null ? "" : LabelText.literal(shown.unused()));
        setVisible(unused, shown.unused() != null);
        setVisible(getNeovim, shown.getNeovim());
        setVisible(reinstall, shown.current());
        note.setForeground(shown.problem() ? errorColor() : null); // null: the theme's normal color
        // The note may now wrap to more or fewer lines. requestLayout lays out the note's parent and
        // every ancestor, so the page's group box grows or shrinks with it; a layout of the parent
        // alone would keep the group's old height and cut off the help below (seen 2026-10-30).
        note.requestLayout();
    }

    /**
     * The note as {@link Label} text: {@code &} doubled, as a Label takes a single one as a mnemonic
     * marker (a folder may be called {@code R&D}). Everything else shows as it is, {@code <a>} too.
     * Example: {@code Found: Neovim X.Y.Z, /R&&D/bin/nvim, from -Dneovim4eclipse.nvim. ...}.
     */
    private static String labelText(NvimProbe.Note shown) {
        return LabelText.literal(shown.text());
    }

    /**
     * Shows or hides {@code control}, and lets the grid close up the row it leaves:
     * {@link GridData#exclude} takes a hidden control out of the layout, which visibility alone does not.
     */
    private static void setVisible(Control control, boolean visible) {
        if (control.getVisible() != visible) {
            control.setVisible(visible);
            ((GridData) control.getLayoutData()).exclude = !visible;
        }
    }

    /** The theme's error color: red in the light theme, a brighter red in the dark one. */
    private Color errorColor() {
        Color color = JFaceResources.getColorRegistry().get(JFacePreferences.ERROR_COLOR);
        return color != null ? color : note.getDisplay().getSystemColor(SWT.COLOR_RED);
    }

    /** Asks again which Neovim runs, off the UI thread, and shows the answer if it is still the newest. */
    private void probe() {
        int mine = generation.incrementAndGet();
        show(new NvimProbe.Note("Looking for Neovim...", false));
        String value = configured.get();
        CompletableFuture.supplyAsync(() -> describe.apply(value)).thenAccept(result -> {
            if (note.isDisposed()) {
                return;
            }
            note.getDisplay().asyncExec(() -> {
                if (!note.isDisposed() && mine == generation.get()) {
                    show(result);
                }
            });
        });
    }
}
