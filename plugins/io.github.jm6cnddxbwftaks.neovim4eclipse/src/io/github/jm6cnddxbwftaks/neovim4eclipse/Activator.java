// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Version;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.HealthCheck;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.ClipboardBridge;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EditorAttachManager;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimEditorController;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimExit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimLeftNotice;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimPageEditor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimPageOpener;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.ProjectFolderExit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.ProjectFolders;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.QuickfixLists;
import io.github.jm6cnddxbwftaks.neovim4eclipse.editor.SwtUiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.prefs.PreferenceConstants;
import io.github.jm6cnddxbwftaks.neovim4eclipse.prefs.ContributionVisibility;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LogLevelSwitch;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimHeldException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimInstaller;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimOption;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PluginFolders;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PluginNeovim;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.RecentWarnings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusItem;

/**
 * Bundle activator. Owns the single shared {@link NeovimSession} (one {@code nvim} process for
 * the whole IDE) and reacts to preference changes.
 *
 * <h2>What an activator is</h2>
 * {@code MANIFEST.MF} names this class in {@code Bundle-Activator}. OSGi calls {@link #start} when
 * the bundle starts and {@link #stop} when it stops (Eclipse shutting down, or the plug-in being
 * uninstalled). With {@code Bundle-ActivationPolicy: lazy} the bundle starts the first time one of
 * its classes is loaded; here that is {@link EarlyStartup}, or a handler from {@code plugin.xml}.
 *
 * <p>Extending {@link AbstractUIPlugin} adds a preference store ({@link #getPreferenceStore()}),
 * saved in the workspace's {@code .metadata}. The static {@link #getDefault()} is the usual way for
 * other classes to reach the running activator; it is {@code null} before start and after stop.
 */
public class Activator extends AbstractUIPlugin {

    public static final String PLUGIN_ID = "io.github.jm6cnddxbwftaks.neovim4eclipse";

    private static Activator plugin;

    private NeovimSession session;
    private IPropertyChangeListener preferenceListener;
    /** Copies the plug-in's JUL warnings and errors to the Error Log. */
    private ErrorLogHandler errorLogHandler;
    /** The plug-in's last warnings of this run, for Neovim → Report a Problem… ({@link RecentWarnings}). */
    private final RecentWarnings recentWarnings = new RecentWarnings();
    /** Prints the plug-in's log at the level of {@code -Dneovim4eclipse.logLevel}, when it is set. */
    private final LogLevelSwitch logLevelSwitch = new LogLevelSwitch();
    /** Moves Neovim out of a project folder before Eclipse deletes or closes the project. */
    private ProjectFolderExit projectFolderExit;
    /** Tells Neovim the projects' folders again when projects or linked folders come or go. */
    private ProjectFolders projectFolders;
    /** Keeps the quickfix lists of :Eproblems and :Etasks current as markers change. */
    private QuickfixLists quickfixLists;

    @Override
    public void start(BundleContext context) throws Exception {
        super.start(context);
        plugin = this;
        errorLogHandler = new ErrorLogHandler(getLog());
        errorLogHandler.install(PLUGIN_ID);
        Logger.getLogger(PLUGIN_ID).addHandler(recentWarnings);
        applyLogLevel();
        SystemClipboard.INSTANCE.use(new ClipboardBridge(SwtUiExecutor::workbenchDisplay));
        EditorAttachManager.getInstance().installWorkbenchListeners();
        projectFolderExit = ProjectFolderExit.install(this::currentSession);
        projectFolders = ProjectFolders.install(this::currentSession);
        quickfixLists = QuickfixLists.install(this::currentSession);

        preferenceListener = event -> {
            String property = event.getProperty();
            if (PreferenceConstants.SHOW_TOGGLE_BUTTON.equals(property) || PreferenceConstants.SHOW_MENU.equals(property)) {
                ContributionVisibility.refresh();
            } else if (PreferenceConstants.isStatusItemKey(property)) {
                applyStatusItems();
            } else if (PreferenceConstants.isCtrlKeyKey(property)) {
                EditorAttachManager.getInstance().refreshKeyContext();
            }
        };
        getPreferenceStore().addPropertyChangeListener(preferenceListener);
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        if (preferenceListener != null) {
            getPreferenceStore().removePropertyChangeListener(preferenceListener);
            preferenceListener = null;
        }
        ProjectFolderExit.uninstall(projectFolderExit);
        projectFolderExit = null;
        ProjectFolders.uninstall(projectFolders);
        projectFolders = null;
        NeovimExit.uninstall();
        QuickfixLists.uninstall(quickfixLists);
        quickfixLists = null;
        EditorAttachManager.getInstance().detachQuietly();
        shutdownSession();
        plugin = null;
        if (errorLogHandler != null) {
            errorLogHandler.uninstall();
            errorLogHandler = null;
        }
        Logger.getLogger(PLUGIN_ID).removeHandler(recentWarnings);
        logLevelSwitch.remove();
        super.stop(context);
    }

    /**
     * Applies {@link LogLevelSwitch#PROPERTY} before anything else logs. Runs after the Error Log
     * bridge is installed, so a warning about a wrong value reaches the Error Log too.
     */
    private void applyLogLevel() {
        try {
            LogLevelSwitch.parse(System.getProperty(LogLevelSwitch.PROPERTY))
                    .ifPresent(level -> logLevelSwitch.apply(Logger.getLogger(PLUGIN_ID), level, System.err));
        } catch (IllegalArgumentException e) {
            Logger.getLogger(Activator.class.getName()).log(Level.WARNING, e.getMessage());
        }
    }

    public static Activator getDefault() {
        return plugin;
    }

    /**
     * The configured Neovim: blank for the dedicated one, or the absolute path of a Neovim program
     * from the startup option {@code -Dneovim4eclipse.nvim} ({@link NeovimOption}; the "Neovim
     * program" preference until 0.2.1); {@code util/NvimExecutable.resolve} turns it into the program
     * to start. Fixed for the run of this Eclipse.
     */
    public String getNvimExecutable() {
        return NeovimOption.value();
    }

    /** Which parts of the Vim status information the user chose to show in the status bar. */
    public Set<StatusItem> getStatusItems() {
        IPreferenceStore store = getPreferenceStore();
        Set<StatusItem> items = EnumSet.noneOf(StatusItem.class);
        if (store.getBoolean(PreferenceConstants.STATUS_MODE)) {
            items.add(StatusItem.MODE);
        }
        return items;
    }

    /**
     * Whether {@code Ctrl+letter} goes to Neovim outside insert mode (else Eclipse keeps it): the
     * {@code ctrlKeyNormal.<letter>} preference.
     */
    public boolean isCtrlKeyNormal(char letter) {
        return getPreferenceStore().getBoolean(PreferenceConstants.ctrlKeyNormal(letter));
    }

    /** Whether {@code Ctrl+letter} goes to Neovim in insert mode: the {@code ctrlKeyInsert.<letter>} preference. */
    public boolean isCtrlKeyInsert(char letter) {
        return getPreferenceStore().getBoolean(PreferenceConstants.ctrlKeyInsert(letter));
    }

    /** A status item preference changed: tell the session what to fetch and redraw the status bar. */
    private void applyStatusItems() {
        NeovimSession current;
        synchronized (this) {
            current = session;
        }
        if (current != null) {
            current.setStatusItems(getStatusItems());
        }
        EditorAttachManager.getInstance().refreshStatusLine();
    }

    /** The running session, or {@code null}: unlike {@link #getOrCreateSession()}, never starts {@code nvim}. */
    /** The plug-in's last warnings and errors of this run, oldest first ({@link RecentWarnings}). */
    public List<String> recentWarnings() {
        return recentWarnings.lines();
    }

    public synchronized NeovimSession currentSession() {
        return session != null && session.isAlive() ? session : null;
    }

    /**
     * Set when a Neovim left Eclipse before it took any input ({@link #restartAfter}): no Neovim is
     * started until <i>Restart Neovim</i> ({@link #restartNeovim()}) clears it. Checked in
     * {@link #getOrCreateSession()}, the one place every start passes (an editor opened or switched
     * to, the window activated again after the dialog closed), so no route can start the next
     * Neovim that would leave too. Guarded by this object's lock.
     */
    private boolean held;

    /**
     * Returns the live session, starting {@code nvim} on first use or after it died.
     *
     * @throws NeovimHeldException while no Neovim may start ({@link #held})
     */
    public synchronized NeovimSession getOrCreateSession() throws Exception {
        if (session == null || !session.isAlive()) {
            if (held) {
                throw new NeovimHeldException();
            }
            // A Neovim that Get Neovim installed while the old one ran waits in neovim/<code>.new;
            // nothing of this Eclipse runs from the plug-in's folder now, so it can take its place,
            // unless another Eclipse's Neovim runs from there (NeovimInstaller, NeovimProcesses).
            // Only folder moves happen here; the replaced Neovim, and downloads left by an Eclipse
            // killed meanwhile, are deleted in the background, at every start (a quick look when
            // there is nothing to delete).
            Path folder = PluginFolders.neovimFolder();
            NeovimInstaller.finishPending(folder);
            Job cleanup = Job.create("Cleaning up the dedicated Neovim's folder", monitor -> {
                NeovimInstaller.deleteReplaced(folder);
                return Status.OK_STATUS;
            });
            cleanup.setSystem(true); // housekeeping: not shown in the Progress view
            cleanup.schedule();
            // The dedicated Neovim's files are hashed again before every start, about 0.1 s, so a
            // file changed since the last check is caught. That includes the first start: the
            // check EarlyStartup made at Eclipse's start may be hours old, and its kept answer
            // (PluginNeovim.verified) notices a change only through four modification times,
            // which editing a runtime file in place does not touch. EarlyStartup's check still decides whether Get Neovim opens at once.
            PluginNeovim.forget();
            session = NeovimSession.start(getNvimExecutable(), List.of(),
                    SystemClipboard.INSTANCE, getBundle().getVersion().toString());
            session.setStatusItems(getStatusItems());
            NeovimSession started = session;
            // That Neovim ended by itself (a crash), or a :restart past the : line ended it
            // (core/lua/setup.lua): a new one for the editors.
            session.setRestartHandler(() -> SwtUiExecutor.INSTANCE.asyncExec(() -> restartAfter(started)));
            // :messages, :checkhealth and :help open a page editor (docs/ARCHITECTURE.md, decision 10).
            session.addViewContentListener(NeovimPageOpener::show);
            installHealthCheck(session);
        }
        return session;
    }

    /**
     * Registers {@code :checkhealth neovim4eclipse} ({@code core/HealthCheck}) and the help page
     * {@code :help neovim4eclipse} ({@code core/PluginHelp}), queued on the session's input thread
     * (this runs on the UI thread when an editor's attach starts Neovim). A failure is logged and
     * costs only the check and the page: the session works without them.
     */
    private void installHealthCheck(NeovimSession started) {
        try {
            boolean dedicated = NvimExecutable.find(getNvimExecutable()).kind() == NvimExecutable.Kind.DEDICATED;
            Bundle platform = Platform.getBundle("org.eclipse.platform");
            String eclipse = platform == null ? "" : platform.getVersion().getMajor() + "."
                    + platform.getVersion().getMinor() + "." + platform.getVersion().getMicro();
            Version own = getBundle().getVersion();
            started.installHealthCheckAsync(HealthCheck.runtimeFolder(PluginFolders.pluginFolder()),
                    new HealthCheck.Info(dedicated, own.getMajor() + "." + own.getMinor() + "." + own.getMicro(), eclipse));
        } catch (Exception e) {
            Logger.getLogger(Activator.class.getName()).log(Level.WARNING, "Could not register :checkhealth neovim4eclipse", e);
        }
    }

    /**
     * For <i>Get Neovim</i>'s install ({@code NeovimInstaller.SwapGate}): runs {@code swap}, which
     * moves the new Neovim into {@code home}, unless the running Neovim's program is inside
     * {@code home}. Synchronized like {@link #getOrCreateSession()}, so no Neovim starts between the
     * answer and the end of the swap (two folder moves, milliseconds). Example: Neovim runs from
     * {@code neovim/la/bin/nvim} and {@code home} is {@code neovim/la}: {@code false}, and the new
     * one waits in {@code neovim/la.new} for <i>Restart Neovim</i>.
     *
     * @return {@code swap}'s answer, or {@code false} if Neovim runs from {@code home}
     */
    public synchronized boolean swapUnlessRunningFrom(Path home, BooleanSupplier swap) {
        NeovimSession running = currentSession();
        if (running != null && FilePaths.inside(running.program(), home.toString(), FilePaths.Platform.current())) {
            return false;
        }
        return swap.getAsBoolean();
    }

    /**
     * Stops Neovim and starts a new one attached to the active editor: <em>Neovim → Restart
     * Neovim...</em> ({@code editor/RestartNeovimHandler}, which asks first). UI thread.
     */
    public void restartNeovim() {
        synchronized (this) {
            held = false; // the user's own restart: Neovim may start again
        }
        resetSession();
    }

    /**
     * Starts a new Neovim after {@code ended} ended by itself (a crash, a kill), quit for a
     * {@code :restart}, or was ended after a {@code :detach} or {@code :connect}, run past the {@code :} line
     * ({@code NeovimSession.setRestartHandler}), as {@link #restartNeovim()} does but without
     * asking: that Neovim is gone already. Nothing happens when another session has taken its place
     * meanwhile (a second restart, or an editor's attach that found the old one dead).
     *
     * <p><b>Only after a Neovim that took the user's input</b> ({@code NeovimSession.tookInput}).
     * One that left before any key or click was told to by code that runs without one: the user's
     * {@code init.lua} or a plug-in running {@code :detach} at {@code FileType}, say. The next
     * Neovim would run the same code and leave too, and Eclipse would start one after another,
     * every two seconds or so, for as long as it runs. Instead the editors are detached, keeping
     * their text, no Neovim is started until <i>Restart Neovim</i> ({@link #held}), and a dialog
     * says why ({@link NeovimLeftNotice}). Whatever the user typed counts, a mapping's key too: a
     * {@code :restart} typed or mapped is restarted as before. So a Neovim that crashes at every
     * start is not started again and again, while one that crashes in use is replaced.
     *
     * <p>The new Neovim says in one line that it is new ({@link NeovimLeftNotice#sayReplaced}): the
     * editors look the same, but {@code u} has nothing to undo. Not after a {@code :restart}, which
     * asked for it. UI thread.
     */
    private void restartAfter(NeovimSession ended) {
        synchronized (this) { // only to read the field: resetSession takes the manager's lock first
            if (session != ended) {
                return;
            }
        }
        if (!ended.tookInput()) {
            Logger.getLogger(Activator.class.getName()).warning(
                    "Neovim left Eclipse before it took any input; no new Neovim is started (see the dialog)");
            synchronized (this) {
                held = true; // before the detach: no attach may start the next Neovim
            }
            endSession();
            NeovimLeftNotice.show();
            return;
        }
        resetSession();
        if (!ended.endedForRestart()) {
            NeovimLeftNotice.sayReplaced();
        }
    }

    /**
     * Stops the current session and detaches the editor so the next attach starts a fresh
     * {@code nvim} (and a fresh read of {@code init.lua}), then
     * re-attaches the active editor.
     *
     * <p>Not synchronized: {@code EditorAttachManager.attach} holds the manager's lock while it
     * asks for a session ({@link #getOrCreateSession()}, this object's lock), so the locks are
     * always taken manager first. Holding this one here while calling the manager would take them
     * the other way round, and two threads doing both at once would wait for each other forever.
     */
    private void resetSession() {
        endSession();
        EditorAttachManager.getInstance().attachActiveEditor();
    }

    /**
     * Closes the page editors, detaches the editor and stops the session: {@link #resetSession}
     * without the new attach. Not synchronized, for the reason given there.
     */
    private void endSession() {
        if (PlatformUI.isWorkbenchRunning() && Display.getCurrent() != null) {
            NeovimPageEditor.closeEditingPages(PlatformUI.getWorkbench()); // their windows go with this Neovim
        }
        EditorAttachManager.getInstance().detachQuietly();
        shutdownSession();
    }

    private synchronized void shutdownSession() {
        if (session != null) {
            session.shutdown();
            // Background editors' status rows showed this Neovim's windows (editor/StatusRows).
            NeovimEditorController.releaseStatusRows(session);
            session = null;
        }
    }
}
