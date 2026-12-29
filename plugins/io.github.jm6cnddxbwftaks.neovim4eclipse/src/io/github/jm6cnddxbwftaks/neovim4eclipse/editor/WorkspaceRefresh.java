// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Callable;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.ui.PlatformUI;

/**
 * Makes Eclipse's workspace know a file or folder that is on disk already. The workspace is a copy
 * of the disk's file list that Eclipse brings up to date at a refresh, so a file made by another
 * program ({@code git pull}, {@code :!mkdir docs}) does not exist for it yet, though its place in the
 * project is known. Opened or written without a refresh, such a file counts as one outside the
 * workspace, or its folder as missing.
 *
 * <p>A refresh waits for the workspace while another job holds it, as a build does for as long as it
 * runs. So there are three ways in: {@link #now} for a background thread, {@link #onUi} for a command
 * that opens the file, {@link #holdOnUi} for one that changes it.
 */
final class WorkspaceRefresh {

    private WorkspaceRefresh() {
    }

    /**
     * Refreshes {@code file} and the folders above it that Eclipse does not know yet, top down, one
     * level each. Waits for a running build: any thread but the UI thread, which uses {@link #onUi}.
     */
    static void now(IFile file) throws CoreException {
        now(file, null);
    }

    /** {@link #now(IFile)}, given up when {@code monitor} is cancelled ({@code OperationCanceledException}). */
    private static void now(IFile file, IProgressMonitor monitor) throws CoreException {
        Deque<IResource> missing = new ArrayDeque<>();
        missing.push(file);
        for (IContainer folder = file.getParent(); folder != null && !folder.exists(); folder = folder.getParent()) {
            missing.push(folder);
        }
        for (IResource resource : missing) {
            resource.refreshLocal(IResource.DEPTH_ZERO, monitor);
        }
    }

    /**
     * {@link #now} from the UI thread; nothing to do for a file Eclipse knows. The refresh runs on a
     * thread of its own ({@code IProgressService.busyCursorWhile}) while this method waits in the
     * event loop, so it returns when the workspace knows the file and Eclipse goes on drawing
     * meanwhile. It takes milliseconds; while a build holds the workspace, Eclipse shows after a
     * moment what it waits for, with Cancel. Not {@code runInUI}: that waits for the workspace on the
     * UI thread, which hardly reacts until the build is done (about four events a second).
     *
     * @throws CoreException if the refresh fails or was cancelled, with a message for the user
     */
    static void onUi(IFile file) throws CoreException {
        if (file == null || file.exists()) {
            return;
        }
        waitFor(monitor -> now(file, monitor));
    }

    /**
     * Runs {@code work} on the UI thread, this one, with the whole workspace held: no build or other job
     * changes a file meanwhile, and {@code work} waits for none. For work that belongs on the UI thread, as a
     * rename does (its open editor follows), but may have to wait for a build first. {@code target} is refreshed
     * before it, as by {@link #now}. Without a {@code target} there is nothing to wait for: {@code work} runs at
     * once, with nothing held.
     *
     * <p>This thread takes the workspace only if it is free, without waiting ({@link #takeNow}). If it is not, a
     * thread of its own waits as in {@link #onUi}, gives it back at once, and this one tries again. So the
     * workspace is never held across the event loop. It must not be: a second command that waits
     * ({@code :file a.txt}, {@code :w b.txt} in one mapping, during a build) runs in the first one's event loop,
     * and would wait for ever for a workspace that the first one can give back only after the second returns.
     *
     * <p>When this thread has the workspace already, {@code work} runs at once too. With a part of it, a
     * project say, that is an error.
     *
     * <p>The event loop runs during a wait, so whatever {@code work} relies on is to be read inside it.
     *
     * @throws CoreException if the refresh fails or the wait was cancelled, with a message for the user;
     *         {@code work} did not run
     * @throws Exception what {@code work} throws
     */
    static <T> T holdOnUi(IFile target, Callable<T> work) throws Exception {
        if (target == null) {
            return work.call();
        }
        IJobManager jobs = Job.getJobManager();
        ISchedulingRule workspace = ResourcesPlugin.getWorkspace().getRoot();
        ISchedulingRule mine = jobs.currentRule();
        if (mine != null && !mine.contains(workspace)) {
            throw new CoreException(Status.error("Eclipse is busy with " + mine));
        }
        while (!takeNow(jobs, workspace)) {
            waitFor(monitor -> {
                try {
                    jobs.beginRule(workspace, monitor);
                } finally {
                    jobs.endRule(workspace); // also when beginRule failed, as it asks for
                }
            });
        }
        try {
            now(target);
            return work.call();
        } finally {
            jobs.endRule(workspace);
        }
    }

    /**
     * Takes {@code rule} for this thread if no other has it. {@code IJobManager} has no call that only tries;
     * with a monitor cancelled beforehand {@code beginRule} gives up where it would begin to wait.
     *
     * @return whether this thread has it now, and has to give it back
     */
    private static boolean takeNow(IJobManager jobs, ISchedulingRule rule) {
        IProgressMonitor noWait = new NullProgressMonitor();
        noWait.setCanceled(true);
        try {
            jobs.beginRule(rule, noWait);
            return true;
        } catch (OperationCanceledException e) {
            jobs.endRule(rule); // beginRule asks for it also when it failed
            return false;
        }
    }

    /** What a thread beside the UI thread does while that one waits. */
    @FunctionalInterface
    private interface Waiting {
        void run(IProgressMonitor monitor) throws CoreException;
    }

    /** Runs {@code waiting} on a thread of its own and returns when it is done; the event loop runs meanwhile. */
    private static void waitFor(Waiting waiting) throws CoreException {
        try {
            PlatformUI.getWorkbench().getProgressService().busyCursorWhile(monitor -> {
                try {
                    waiting.run(monitor);
                } catch (CoreException e) {
                    throw new InvocationTargetException(e);
                } catch (OperationCanceledException e) {
                    throw new InterruptedException();
                }
            });
        } catch (InterruptedException e) {
            throw new CoreException(Status.error("cancelled while Eclipse was busy with the workspace"));
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof CoreException cause ? cause
                    : new CoreException(Status.error("the workspace could not be refreshed", e.getCause()));
        }
    }
}
