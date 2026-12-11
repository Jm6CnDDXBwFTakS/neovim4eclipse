-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Fold changes without a key (FOLDING.md, 3.2 "A second trigger, redraw"): a plug-in's timer can
-- open or close a fold while no key is typed. A fold change always redraws the window, so a
-- decoration provider notes a redraw of the current window and schedules one `poll`; a changed
-- list is told to Eclipse as a numbered `eclipse_folds_changed`, and Eclipse reads the state as
-- after a key (`poll_after_redraw` below).
--
-- Part of the module `neovim4eclipse.folds` (init.lua says how its files fit together); the
-- last of its files, which registers the module.

local S = package.loaded['neovim4eclipse.folds.shared']
if not S then
  return false -- folding is off (init.lua)
end
local M = S.module

-- The redraw trigger ("Fold changes without a key" above). `drawn` is set in `on_win` and read in
-- `on_end`; `scheduled` keeps to one poll however many redraws come before it runs.
local drawn, scheduled = false, false

-- Polls the current window and tells Eclipse when its closed folds changed; returns whether it
-- told. Exposed as `M.poll_after_redraw` for the specs, which call it as the scheduled callback
-- runs it. In pcall: an error here would otherwise show after every redraw; it tells nothing, and
-- the next key's snapshot reads the folds as ever.
--
-- A key's own fold change usually comes here first: Neovim redraws as soon as the key is handled,
-- and the scheduled poll may run before the session's snapshot request is handled. So Eclipse gets
-- the notice and then the snapshot, which reads the same change. Each notice carries its number
-- (`notices`), and each snapshot the number of the last notice sent before it was read
-- (`M.notices`, LuaScripts.STATE_SNAPSHOT): the session drops the read a notice asks for when a
-- snapshot it already has was read after it (StateSync, "fold notices"). Neovim's own count, read
-- with the state: no guess from when a message arrived. Example: zc, its notice 4, then the key's
-- snapshot, which says 4: the notice's read is dropped. A notice 5 sent after that snapshot is read.
local notices = 0

-- The number of the last fold notice sent (0: none yet), for the state snapshot.
function M.notices()
  return notices
end

function M.poll_after_redraw()
  scheduled = false
  local ok, told = pcall(function()
    local win = vim.api.nvim_get_current_win()
    local buf = vim.api.nvim_win_get_buf(win)
    if not vim.b[buf].neovim4eclipse_folds then
      return false
    end
    local _, changed = M.poll(win)
    if not changed then
      return false
    end
    local chan = vim.g.neovim4eclipse_channel
    if chan then
      notices = notices + 1
      vim.rpcnotify(chan, 'eclipse_folds_changed', buf, notices)
    end
    return true
  end)
  return ok and told
end

vim.api.nvim_set_decoration_provider(vim.api.nvim_create_namespace('neovim4eclipse_folds_redraw'), {
  on_win = function(_, win, buf)
    if win == vim.api.nvim_get_current_win() and vim.b[buf].neovim4eclipse_folds then
      drawn = true
    end
    return false -- no per-line callbacks
  end,
  on_end = function()
    if drawn and not scheduled then
      scheduled = true
      vim.schedule(M.poll_after_redraw)
    end
    drawn = false
  end,
})
-- The module, registered now that every file has loaded (init.lua, "How they share"): the
-- other scripts reach it through package.loaded.
package.loaded['neovim4eclipse.folds'] = M
-- The answer of the whole script (LuaScripts.FOLDS, whose last file this is): folding is on.
return true
