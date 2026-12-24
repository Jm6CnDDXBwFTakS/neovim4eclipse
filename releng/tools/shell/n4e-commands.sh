# shellcheck shell=bash
# SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
# SPDX-License-Identifier: EPL-2.0
#
# The Neovim for Eclipse Prompt's commands, read by both launchers (n4e-shell for zsh,
# n4e-shell.bash for bash), so it is written in what the two shells share. Each runs a developer
# tool from the checkout's root ($N4E_REPO, which the launcher sets), wherever you are, in a
# subshell, so your folder stays as it was ("builtin cd" and "command java": an alias of yours for
# cd or java is not taken into these when they are read). Example: n4e-mc due runs
# java releng/tools/checks/ManualChecks.java due. Arguments are passed on as they are, and a
# relative path in them is read from the checkout's root, where the tool runs.
#
# ToolShellTest checks that each tool named here exists, and that n4e-mvn's install command is
# LikeCi's (LikeCi.INSTALL and LikeCi.LIKE_CI), so a moved tool or a new install shows there.

# ManualChecks: the cards due, a card's Eclipse (n4e-mc launch ime-keys).
n4e-mc() { (builtin cd "$N4E_REPO" && command java releng/tools/checks/ManualChecks.java "$@"); }

# LikeCi: the tests, run as CI runs them (n4e-likeci --clean).
n4e-likeci() { (builtin cd "$N4E_REPO" && command java releng/tools/ci/LikeCi.java "$@"); }

# The Release tool: status and next step, or a step (n4e-release prepare).
n4e-release() { (builtin cd "$N4E_REPO" && command java releng/tools/release/Release.java "$@"); }

# InstallCheck: a release from the update site, into a copy of your Eclipse.
n4e-installcheck() { (builtin cd "$N4E_REPO" && command java releng/tools/checks/InstallCheck.java "$@"); }

# The pinned Neovim plug-ins the tests and the gallery run (n4e-plugins fetch).
n4e-plugins() { (builtin cd "$N4E_REPO" && command java releng/tools/plugins/TestPlugins.java "$@"); }

# Maven with a Neovim (n4e-mvn verify -Pui): N4E_NVIM if you set it, else the pinned Neovim,
# installed and found as LikeCi does it (the install prints the program's path last; a copy
# already there is checked, not downloaded again).
n4e-mvn() {
    (
        builtin cd "$N4E_REPO" || exit
        nvim=${N4E_NVIM:-}
        if [ -z "$nvim" ]; then
            # The install's own status (no network, a wrong hash), then its last line; a carriage
            # return Java ends lines with on Windows taken off.
            out=$(command java releng/UpdateNeovimDownloads.java install auto .tool-cache/like-ci) || exit
            nvim=$(printf '%s\n' "$out" | tail -n 1 | tr -d '\r')
            if [ -z "$nvim" ]; then
                printf '%s\n' 'n4e-mvn: the Neovim install printed no path' >&2
                exit 1
            fi
        fi
        ./mvnw -Dnvim.path="$nvim" "$@"
    )
}

# What the prompt runs with.
n4e-env() {
    printf '%s\n' 'Neovim for Eclipse Prompt'
    printf '  checkout   %s (%s, %s)\n' "$N4E_REPO" "$(git -C "$N4E_REPO" branch --show-current 2>/dev/null)" \
        "$(git -C "$N4E_REPO" rev-parse --short HEAD 2>/dev/null)"
    printf '  JAVA_HOME  %s (%s)\n' "${JAVA_HOME:-not set}" "$(command java -version 2>&1 | head -n 1)"
    printf '  ECLIPSE    %s\n' "${ECLIPSE:-not set: the tools find your Eclipse themselves}"
    printf '  N4E_NVIM   %s\n' "${N4E_NVIM:-not set: n4e-mvn uses the pinned Neovim, as LikeCi does}"
    printf '  commands   %s\n' "$(__n4e_commands)"
}

# The n4e- commands defined, from the shell itself, so that the list is never a copy to keep up.
__n4e_commands() {
    if [ -n "${ZSH_VERSION:-}" ]; then
        # shellcheck disable=SC2016 # zsh's own syntax, read only by zsh
        eval 'print -r -- ${(ok)functions[(I)n4e-*]}'
    else
        compgen -A function n4e- | sort | tr '\n' ' '
    fi
}
