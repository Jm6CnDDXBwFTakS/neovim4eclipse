#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
# SPDX-License-Identifier: EPL-2.0
#
# Runs a command in a Linux desktop session made for it, with a real Japanese input method: the
# UI tests tagged "inputMethod" (InputMethodEndToEndTest), which type kana and convert them as a
# person does. LikeCi runs it; by hand:
#
#   releng/input-method-session.sh ./mvnw verify -PinputMethod -pl '!tests/unit,!tests/text,!tests/swt' \
#       -Dnvim.path=/path/to/nvim
#   releng/input-method-session.sh --check     # are the programs it needs here? names the missing ones
#
# What an input method needs, and what this starts, in this order:
#   Xvfb       a screen of its own (xvfb-run). The tests press real keys and move the real pointer:
#              never on the screen someone works at.
#   D-Bus      the message bus IBus's list of candidates is reached over (dbus-run-session).
#   metacity   a window manager: without one no window is ever "deactivated", so "another application
#              takes the keyboard" could not be tested.
#   IBus       the input method framework; GTK, and so SWT, hands it each key (GTK_IM_MODULE).
#   Anthy      the Japanese input method IBus starts when a test asks for it (ibus engine anthy).
#
# Nothing of the desktop's own is used or changed: IBus, Anthy (which learns the words you choose),
# their settings and the bus get a home folder of their own, deleted at the end. Only the command
# itself keeps your HOME, where Maven has its repository, and your TMPDIR.
#
# Not covered: Wayland, where GTK reaches the input method another way
# (CONTRIBUTING.md, "The input method tests").
set -euo pipefail

programs=(setsid pkill xvfb-run xauth dbus-run-session metacity ibus ibus-daemon xdotool python3)
packages="procps xvfb xauth dbus-daemon metacity ibus ibus-gtk3 ibus-anthy xdotool python3-gi gir1.2-gtk-3.0"

# Prints what is missing, one word each; nothing when all is there.
missing() {
    local program
    for program in "${programs[@]}"; do
        command -v "$program" >/dev/null || echo "$program"
    done
    [ -e /usr/share/ibus/component/anthy.xml ] || echo ibus-anthy
    # The GTK side of IBus (without it GTK falls back to plain keys), in GTK's folder for this processor.
    compgen -G '/usr/lib*/*/gtk-3.0/3.0.0/immodules/im-ibus.so' >/dev/null \
        || compgen -G '/usr/lib*/gtk-3.0/3.0.0/immodules/im-ibus.so' >/dev/null || echo ibus-gtk3
    # The other application's window (InputMethodEndToEndTest), the same library Anthy's own code uses.
    python3 -I -c 'import gi; gi.require_version("Gtk", "3.0")' 2>/dev/null || echo python3-gtk3
}

# The part inside the screen and the bus: the window manager, IBus, then the command.
inside() {
    metacity --sm-disable &
    ibus-daemon --panel=default --emoji-extension=disable &
    local tries=0
    until ibus list-engine 2>/dev/null | grep -q anthy; do
        tries=$((tries + 1))
        if [ "$tries" -gt 300 ]; then # 30 s, as long as a slow machine may need; usually under 1 s
            echo "input-method-session: IBus did not start, or has no Anthy."
            return 1
        fi
        sleep 0.1
    done
    # The address by hand: IBus's clients look for it under XDG_CONFIG_HOME, which the UI tests set
    # to a folder of their own. The last variable tells the tests that this session is theirs.
    IBUS_ADDRESS=$(ibus address)
    export IBUS_ADDRESS GTK_IM_MODULE=ibus N4E_INPUT_METHOD_SESSION=1
    touch "$n4e_session/ran"
    HOME=$n4e_command_home TMPDIR=$n4e_command_tmp "$@" >&8 2>&9 8>&- 9>&-
}

if [ "${1:-}" = --inside ]; then
    shift
    inside "$@"
    exit
fi

lacking=$(missing | paste -sd' ')
if [ -n "$lacking" ]; then
    echo "input-method-session: missing here: $lacking (Debian, Ubuntu: apt-get install $packages)"
    exit 3
fi
if [ "${1:-}" = --check ]; then
    exit 0
fi
if [ $# -eq 0 ]; then
    echo "usage: $0 <command> [arguments] | --check" >&2
    exit 2
fi

n4e_session=$(mktemp -d "${TMPDIR:-/tmp}/n4e-input-method.XXXXXX")
n4e_command_home=$HOME
n4e_command_tmp=${TMPDIR:-/tmp}
export n4e_session n4e_command_home n4e_command_tmp

# Everything the session starts has one session id, the number of its first process ($leader): setsid
# makes it so. Signal by that id and nothing is forgotten: the screen, the bus, what the bus started,
# the command. A process group would not do, since ibus-daemon makes one of its own.
leader=
stopped=
# Ends what is left and waits for it, and only then deletes the folder: a program that is still ending
# writes there (Xvfb its shader cache, after xvfb-run has gone).
# shellcheck disable=SC2317,SC2329 # called by the trap
end_session() {
    # From here on a second Ctrl-C is ignored, by the programs below too, which would get it as well:
    # a pkill that it ended would read as "nothing left".
    trap '' INT TERM HUP
    local signal=TERM tries=0
    # pkill answers whether it found one. Each round again, for a program that was only just starting.
    while [ -n "$leader" ] && pkill "-$signal" -s "$leader"; do
        tries=$((tries + 1))
        [ "$tries" -lt 100 ] || signal=KILL # after 5 s of asking
        [ "$tries" -lt 200 ] || break
        sleep 0.05
    done
    rm -rf "${n4e_session:?}" || true # a folder left behind is no reason to fail a run that passed
}
trap end_session EXIT
# Stopped from outside (Ctrl-C, a kill, a closed terminal): the first process by its own number, since
# it may not have its session yet, then the rest. The wait below then ends.
stop() {
    if [ -n "$leader" ]; then
        kill -TERM "$leader" 2>/dev/null || true
        pkill -TERM -s "$leader" || true
    fi
}
trap 'stopped=130; stop' INT
trap 'stopped=143; stop' TERM
trap 'stopped=129; stop' HUP

mkdir -p "$n4e_session/config/glib-2.0/settings" "$n4e_session/cache" "$n4e_session/data" "$n4e_session/tmp"
mkdir -m 700 "$n4e_session/run"
# Anthy starts in Latin mode, where every key passes through, until its own key turns kana on; input
# mode 0 is hiragana. The keyfile backend reads settings from this file, not from the desktop's dconf.
printf '[org/freedesktop/ibus/engine/anthy/common]\ninput-mode=0\n' >"$n4e_session/config/glib-2.0/settings/keyfile"

# - setsid gives it a session id of its own; in the background it needs its input given (<&0).
# - UTF-8, whatever the caller's language: the tests read Japanese text back from these programs.
# - TMPDIR: a program stopped while it starts leaves its temporary files (GTK's image library does),
#   so they go into the folder too.
# - GIO_USE_VFS: no gvfs, which would mount a file system in the folder.
# - The session's own programs report much (each service the bus starts); that goes to a file. The
#   command's output and errors go to the caller's, kept as numbers 8 and 9 on the way.
setsid env -u WAYLAND_DISPLAY -u DBUS_SESSION_BUS_ADDRESS -u SESSION_MANAGER -u XMODIFIERS \
    -u IBUS_ADDRESS -u IBUS_ADDRESS_FILE \
    HOME="$n4e_session" XDG_CONFIG_HOME="$n4e_session/config" XDG_CACHE_HOME="$n4e_session/cache" \
    XDG_DATA_HOME="$n4e_session/data" XDG_RUNTIME_DIR="$n4e_session/run" TMPDIR="$n4e_session/tmp" \
    GSETTINGS_BACKEND=keyfile GIO_USE_VFS=local GDK_BACKEND=x11 LANG=C.UTF-8 LC_ALL=C.UTF-8 \
    xvfb-run -a -f "$n4e_session/Xauthority" -s "-screen 0 1280x1024x24" \
    dbus-run-session -- "$BASH" "$0" --inside "$@" \
    <&0 8>&1 9>&2 >"$n4e_session/session.log" 2>&1 &
leader=$!
[ -z "$stopped" ] || stop # a signal came before there was anything to stop

# A signal ends the wait early, with the session still ending: then wait again.
while true; do
    status=0
    wait "$leader" || status=$?
    kill -0 "$leader" 2>/dev/null || break
done
# A command that never ran left its reason in that file.
[ -e "$n4e_session/ran" ] || [ -n "$stopped" ] || cat "$n4e_session/session.log" >&2
exit "${stopped:-$status}"
