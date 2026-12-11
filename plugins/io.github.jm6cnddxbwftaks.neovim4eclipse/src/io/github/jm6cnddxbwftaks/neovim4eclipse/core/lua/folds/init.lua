-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the fold module, `package.loaded['neovim4eclipse.folds']`, unless the user's config
-- turned folding off with `vim.g.neovim4eclipse_folds = 0` (or `false`), and returns whether
-- folding is on. The session runs it once at start, right after LuaScripts.SETUP (so after
-- `init.lua`), and keeps the answer (`NeovimSession.foldsEnabled()`): when it is off, no other fold
-- script is ever sent, so the opt-out costs nothing (docs/design/FOLDING.md, 3.6). Changing the
-- variable later needs a Neovim restart.
--
-- What the module does. Eclipse's fold regions become Neovim manual folds (`'foldmethod'=manual`,
-- `:{first},{last}fold`) in the window that shows the buffer, and each fold gets an extmark in the
-- namespace `neovim4eclipse_folds` whose id is the fold's index in Eclipse's list plus one (extmark
-- ids start at 1). The marks move with the text as the folds do, so a fold can be named to Eclipse
-- after edits: by its first line, which Neovim's fold shares (`closed_marks`). Functions:
-- - `set(buf, folds, number, previous, folding)`, used by LuaScripts.SET_FOLDS: replaces the
--   current window's folds (`folding` false: the editor cannot fold, and Neovim's folding is turned
--   off in the window instead). `folds` is a list of `{first, last, collapsed, was}` (1-based lines); `number` is the
--   list's number from Eclipse (`editor/FoldMirror`), kept in `b:neovim4eclipse_folds_list`. A fold
--   whose `was` is not -1 takes Neovim's state, read from the fold that had index `was` in list
--   `previous` (below). Returns true when such a kept state differs from Eclipse's, or when during
--   `zn` Eclipse sent a fold collapsed (Neovim shows it open), so that Eclipse is told.
-- - `list(buf)`: that number, or -1; LuaScripts.STATE_SNAPSHOT returns it beside the closed folds,
--   so Eclipse knows which list the indexes point into, and drops a report about an older one.
-- - `closed(win)`: the indexes (0-based) of the window's outermost closed folds. A fold inside a
--   closed fold is never listed, whatever its state: Neovim cannot see it (`foldclosed()` gives the
--   outer fold's first line for every line inside), so Eclipse keeps its own state for it
--   (`util/FoldRegions.stateChange`).
-- - `reopen(buf, number, ids)`, used by LuaScripts.REOPEN_FOLDS: opens the listed folds (0-based
--   indexes, as `closed` gives them, into list `number`; nothing if the buffer has another list)
--   where each is an outermost closed fold, one level, in the current window; every other fold
--   keeps its state. For a collapse Eclipse ignored
--   (`editor/FoldMirror`, "Folds Eclipse refuses"): Neovim follows Eclipse for that fold alone.
-- - `watch(fn)` and `poll(win)`: the one place that decides when fold state is read. Neovim has no
--   event for "a fold opened or closed" (no autocommand, and no UI event without `ext_multigrid`),
--   so two triggers call `poll`: LuaScripts.STATE_SNAPSHOT after every key, and a redraw of the
--   current window (below, "Fold changes without a key"). `poll` returns `closed(win)` and calls
--   every `watch` function when the list differs from the last one for that window and buffer.
--   Should Neovim add a fold event, only these triggers change. The first watcher fires
--   `User Neovim4EclipseFolds` (with `data = { buf = 3, closed = { 0, 2 } }`), so a user's config
--   can react to fold changes, for example: `vim.api.nvim_create_autocmd('User', { pattern =
--   'Neovim4EclipseFolds', callback = ... })`.
--
-- The files, in the order they run, each a chunk of its own (core/LuaModules; each file's helpers
-- stay its own, and a change to one concern is read in one file):
-- - init.lua (this one): the opt-out, and what the files share.
-- - mirror.lua: Eclipse's folds as Neovim's (`set`, `closed`, `reopen`, `list`, `watch`, `poll`).
-- - keys.lua: the folds made and deleted by hand (`zf`, `zF`, `zd`, `zD`, `zE`, `:fold`), which
--   name their lines to Eclipse.
-- - redraw.lua: the second trigger, a redraw (fold changes without a key); it registers the
--   module and answers whether folding is on.
--
-- How they share, as the windows module's files do (windows/init.lua, "How they share"): this file
-- puts S (`neovim4eclipse.folds.shared`) in `package.loaded`, with the module, M, on it
-- (`S.module`); each other file takes both from there, and a helper another file calls is a field
-- of S (`S.setlocal`, `S.map_hand_keys`). The module itself is registered by the last file,
-- redraw.lua, so that it is there only once every file has loaded. With folding off, S is not
-- there, and each other file returns at once.
--
-- Sent as LuaScripts.FOLDS (core/LuaModules runs each file as a chunk of its own).

local enabled = vim.g.neovim4eclipse_folds
if enabled == 0 or enabled == false then
  package.loaded['neovim4eclipse.folds.shared'] = nil -- the other files: nothing to install
  return false
end
local M = {}
local S = { module = M }
S.ns = vim.api.nvim_create_namespace('neovim4eclipse_folds')
M.ns = S.ns

-- Sets a window-local option of the current window (`:setlocal`): the user's global values and
-- other windows are untouched.
function S.setlocal(name, value)
  vim.api.nvim_set_option_value(name, value, { scope = 'local', win = 0 })
end

package.loaded['neovim4eclipse.folds.shared'] = S
