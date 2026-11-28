# SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
# SPDX-License-Identifier: EPL-2.0
#
# The Neovim for Eclipse Prompt's way into your zsh (n4e-shell starts zsh with ZDOTDIR pointing
# here, for this first file only). It puts your ZDOTDIR back at once (unset if you had none) and
# reads your .zshenv, so that every later file zsh reads (/etc/zshrc, your .zshrc, .zlogout) and
# everything they write (history, the completion cache, a terminal's saved sessions) is yours, as
# in any zsh of yours: nothing is read or written here but this file. A .zshenv of yours that moves
# ZDOTDIR (to ~/.config/zsh, say) moves it for the rest too, as always.
#
# The prompt's part (n4e-zshrc) comes after your .zshrc: a precmd hook that runs once, before the
# first prompt. A .zshrc that sets precmd_functions outright, rather than adding to it, drops the
# hook: the prompt then has no mark and no n4e- commands.
if [[ -n ${N4E_USER_ZDOTDIR+set} ]]; then
    ZDOTDIR=$N4E_USER_ZDOTDIR
else
    unset ZDOTDIR
fi
unset N4E_USER_ZDOTDIR
if [[ -f ${ZDOTDIR:-$HOME}/.zshenv ]]; then
    source "${ZDOTDIR:-$HOME}/.zshenv"
fi
if [[ -o interactive ]]; then
    __n4e_start() {
        add-zsh-hook -d precmd __n4e_start
        source "$N4E_SHELL_DIR/n4e-zshrc"
    }
    autoload -Uz add-zsh-hook
    add-zsh-hook precmd __n4e_start
fi
