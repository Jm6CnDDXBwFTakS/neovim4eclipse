// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayDeque;
import java.util.Deque;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.ui.PlatformUI;

/**
 * Makes Eclipse's workspace know a file or folder that is on disk already. The workspace is a copy
 * of the disk's file list that Eclipse brings up to date at a refresh, so a file made by another
 * program ({@code git pull}, {@code :!mkdir docs}) does not exist for it yet, though its place in the
 * project is known. Opened or written without a refresh, such a file counts as one outside the
 * workspace, or its folder as missing.
 *
 * <p>A refresh waits for the workspace while another job holds it, as a build does for as long as it
 * runs. So there are two ways in: {@link #now} for a background thread, {@link #onUi} for a command
 * that has to end with the file opened or written.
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
     * UI thread, which stands still until the build is done.
     *
     * @throws CoreException if the refresh fails or was cancelled, with a message for the user
     */
    static void onUi(IFile file) throws CoreException {
        if (file == null || file.exists()) {
            return;
        }
        try {
            PlatformUI.getWorkbench().getProgressService().busyCursorWhile(monitor -> {
                try {
                    now(file, monitor);
                } catch (CoreException e) {
                    throw new InvocationTargetException(e);
                } catch (OperationCanceledException e) {
                    throw new InterruptedException();
                }
            });
        } catch (InterruptedException e) {
            throw new CoreException(Status.error("cancelled while Eclipse was busy with " + file.getProject().getName()));
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof CoreException cause ? cause
                    : new CoreException(Status.error("could not refresh " + file.getFullPath(), e.getCause()));
        }
    }
}
