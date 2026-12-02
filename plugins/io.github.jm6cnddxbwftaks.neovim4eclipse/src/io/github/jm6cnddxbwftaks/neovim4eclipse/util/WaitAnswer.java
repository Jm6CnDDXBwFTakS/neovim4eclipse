// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * The answer to a command Neovim waits for ({@code LuaScripts.HOST_COMMANDS}, "The wait";
 * {@code editor/CommandAnswers} reads the workbench and carries it out): when it is given, and
 * whether the keys typed after the command may go on. Decided from plain facts, so it is tested
 * without a workbench ({@code WaitAnswerTest}).
 *
 * <p>The rule: no answer while the command is still running (a dialog it opened has its own event
 * loop) or while a text editor Neovim is on its way to is in front, not attached yet; else the
 * answer carries the command's error, and the keys go on only when the command was carried out and
 * what is in front is Neovim's. Example: {@code :e b.txt}, then {@code ihello} typed at once: the
 * answer comes once b.txt's editor is attached, and the hello goes into b.txt; if the editor in front
 * is a form page instead, the hello is dropped, never typed into a.txt.
 *
 * <p>A command that was never carried out (typed in a page, then a click into the code before it
 * arrived; Neovim mode switched off meanwhile) ends the wait with {@link #NOT_CARRIED_OUT}, so the
 * keys dropped after it are explained instead of vanishing without a word. Which of the two causes it
 * was is not known here ({@code HostCommands.outcome} keeps only that no outcome was recorded), so the
 * text names both. (A command whose work threw a {@code RuntimeException} was carried out, with its error:
 * {@code HostCommands.carryOut}.)
 */
public final class WaitAnswer {

    /**
     * The error of a command never carried out. Neovim shows it as the command's error, as it shows
     * Eclipse's refusal of one ({@code host_commands.lua}, {@code wait_for_answer}).
     */
    public static final String NOT_CARRIED_OUT = "neovim4eclipse: command not carried out: the editor lost the focus or Neovim mode is off";

    /** What the workbench has in front. */
    public enum Front {
        /** The editor or page Neovim is in. */
        NEOVIMS,
        /** One Neovim drives none of: a form page, an editor of no text, or Neovim mode is off. */
        ANOTHERS,
        /** A text editor Neovim is on the way to. */
        NOT_YET
    }

    /**
     * The answer: the error the command fails with ({@code ""} for none) and whether the keys typed
     * after it go on.
     */
    public record Answer(String error, boolean goOn) {
    }

    private WaitAnswer() {
    }

    /**
     * What is in front.
     *
     * @param pageInFront           a page editor ({@code :help}, {@code :messages}): Neovim's
     * @param textInFront           a text editor, or a multi-page editor's text page
     * @param neovimMode            whether Neovim drives the text editors (Neovim mode on)
     * @param attachedToFront       whether Neovim is attached to that very editor now
     */
    public static Front front(boolean pageInFront, boolean textInFront, boolean neovimMode, boolean attachedToFront) {
        if (pageInFront) {
            return Front.NEOVIMS;
        }
        if (!textInFront || !neovimMode) {
            return Front.ANOTHERS;
        }
        return attachedToFront ? Front.NEOVIMS : Front.NOT_YET;
    }

    /**
     * The answer now, or {@code null} to look again a moment later.
     *
     * @param running  whether a host command is still being carried out
     * @param outcome  how the command ended: its error, {@code ""} for none, {@code null} when it was
     *                 never carried out (Neovim mode was switched off, its part lost the focus)
     */
    public static Answer answer(boolean running, Front front, String outcome) {
        if (running || front == Front.NOT_YET) {
            return null;
        }
        // Never carried out, or what is in front is not Neovim's: the keys typed ahead are for neither.
        return new Answer(outcome == null ? NOT_CARRIED_OUT : outcome, outcome != null && front == Front.NEOVIMS);
    }
}
