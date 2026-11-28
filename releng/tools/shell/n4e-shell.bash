#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
# SPDX-License-Identifier: EPL-2.0
#
# The Neovim for Eclipse Prompt, in bash (Linux, and Git Bash on Windows): your own bash, with your
# ~/.bashrc, set up for the developer tools. It finds a JDK of release 22 or newer (ToolShell.java),
# puts it first on PATH, starts in the checkout, marks the prompt with a cyan (neovim4eclipse), and
# adds the n4e- commands (n4e-commands.sh). CONTRIBUTING.md, "The Neovim for Eclipse Prompt".
# macOS has zsh's launcher, n4e-shell, instead: its own bash is 3.2.
#
#   releng/tools/shell/n4e-shell.bash                 the prompt
#   releng/tools/shell/n4e-shell.bash -c 'n4e-mc due' one command in that setting, then back (no
#                                                     startup file of yours is read for it)
#
# Run it from anywhere, or through a link in a folder on your PATH: it finds the checkout from its
# own place, links resolved. A JAVA_HOME you set is kept. bash starts with --rcfile n4e-bashrc,
# which reads your ~/.bashrc first.

here=$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")
repo=$(cd "$here/../../.." && pwd)
if [ ! -f "$repo/releng/tools/ci/LikeCi.java" ]; then
    printf 'n4e-shell: %s is not a neovim4eclipse checkout (this file belongs in its releng/tools/shell)\n' "$repo" >&2
    exit 1
fi
if [ $# -ne 0 ] && { [ $# -ne 2 ] || [ "$1" != -c ]; }; then
    printf "Usage: n4e-shell.bash [-c 'command']\n" >&2
    exit 2
fi

# A path as PATH holds it: in Git Bash a Windows path (C:\Program Files\...) the way cygpath -u
# writes it (/c/Program Files/...); elsewhere as it is.
posix() {
    if command -v cygpath >/dev/null 2>&1; then cygpath -u "$1"; else printf '%s\n' "$1"; fi
}

# The finder runs on any java of release 11 or newer: the one on PATH, else JAVA_HOME's.
finder=java
if ! command -v java >/dev/null 2>&1; then
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$(posix "$JAVA_HOME")/bin/java" ]; then
        finder=$(posix "$JAVA_HOME")/bin/java
    else
        printf '%s\n' "n4e-shell: no java on PATH to look for a JDK with (any Java of release 11 or newer runs it); install a JDK of release 22 or newer, or set JAVA_HOME to one" >&2
        exit 1
    fi
fi
found=$("$finder" "$here/ToolShell.java") || exit 1
# Only the one name the finder prints, taken as a value, never run.
while IFS= read -r line; do
    line=${line%$'\r'}
    case $line in
        JAVA_HOME=*) export JAVA_HOME="${line#JAVA_HOME=}" ;;
    esac
done <<EOF
$found
EOF
export N4E_REPO="$repo"
if [ -n "${JAVA_HOME:-}" ]; then
    PATH="$(posix "$JAVA_HOME")/bin:$PATH"
    export PATH
fi

if [ "${1:-}" = -c ]; then
    # shellcheck disable=SC1091 # n4e-commands.sh is linted on its own
    . "$here/n4e-commands.sh"
    builtin cd "$repo" || exit 1
    eval "$2"
    exit
fi

export N4E_SHELL_DIR="$here"
exec bash --rcfile "$here/n4e-bashrc" -i
