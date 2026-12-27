-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `package.loaded['neovim4eclipse.insert_end']`: the end of an insert Eclipse may have
-- typed. Neovim gets the typed text there and then, before any handler of the user's runs.
--
-- What it is for. While Eclipse types an insert, Neovim has the text from before it. At the user's own Esc
-- Eclipse hands the text over first and sends the Esc after it (core/KeyInput). A plug-in that ends the insert
-- (`stopinsert`, a fed `<Esc>`) does not ask Eclipse, and what it does next must meet the typed text:
--   vim.cmd.stopinsert()                                    -- "AB" typed before "alpha"
--   vim.schedule(function() vim.cmd('normal! A;') end)      -- wanted: "ABalpha;"
-- So Neovim asks for the text itself, in InsertLeavePre, the first thing that happens as an insert ends
-- (setup.lua calls hand_over() there). It is a request (`vim.rpcrequest`): Neovim waits for the answer, and so
-- InsertLeave handlers, a formatter in one, the plug-in's next command and `u` all see the text the user
-- sees, as in a Neovim that typed it.
--
-- How long it waits. At the user's own Esc Neovim has the text and Eclipse answers so at once (0.1 ms). Else the
-- text is read on Eclipse's UI thread, which can be busy; Neovim's changes wait for that thread as well. It never
-- waits for Neovim in turn (AGENTS.md, "Rules the code depends on").
--
-- If the text cannot be written (a buffer set 'nomodifiable' by a plug-in is no reason, see SET_LINES_MARKED; an
-- error in another plug-in's on_lines handler is), Eclipse is told and pushes it again behind
-- (sync/BufferSynchronizer.pushTypedText).
--
-- The argument: the text of LuaScripts.SET_LINES_MARKED, which makes a buffer's lines equal to Eclipse's and
-- marks the change as Eclipse's own, so that it does not come back to the document.
local set_lines = assert(load((...), '=LuaScripts.SET_LINES_MARKED'))
local M = {}

--- An insert ends: tells Eclipse (as `eclipse_insert_ending` does; `in_float` is the same value), and writes
--- the text Eclipse typed, if Neovim lacks some. The cursor goes to Eclipse's caret, unless a plug-in moved it
--- in the insert's last moment (typed_caret.lua). Leaving the insert then moves it one to the left, as always.
function M.hand_over(in_float)
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  local caret = package.loaded['neovim4eclipse.typed_caret']
  local moved = caret.moved()
  -- While Neovim waits for the answer it carries out what Eclipse sent before. A caret move among it is older than
  -- the caret in the answer, and would hide where a plug-in put the cursor.
  caret.hold()
  local answered, typed = pcall(vim.rpcrequest, vim.g.neovim4eclipse_channel, 'eclipse_typed_text', win, buf, in_float)
  local given = answered and type(typed) == 'table'
  caret.release(given)
  if not given then
    return -- vim.NIL: nothing typed that Neovim lacks
  end
  local lines, line, col, keys, modified = unpack(typed)
  local ok, problem = pcall(set_lines, buf, 0, 0, lines, false)
  if ok then
    vim.bo[buf].modified = modified -- writing set it; Eclipse may have saved in the middle of the insert
  end
  vim.rpcnotify(vim.g.neovim4eclipse_channel, 'eclipse_typed_text_written', ok, ok and '' or tostring(problem))
  if not ok or vim.api.nvim_get_current_win() ~= win or vim.api.nvim_get_current_buf() ~= buf then
    return -- another editor was shown while Neovim waited: the cursor and `.` are not this insert's any more
  end
  if not (moved and caret.keep(line)) then
    pcall(vim.api.nvim_win_set_cursor, win, { line, col }) -- not on a line another plug-in just took away
  end
  if keys ~= '' then
    package.loaded['neovim4eclipse.dot_repeat'].expect(keys) -- Neovim has the text, but did not see it typed
  end
end

package.loaded['neovim4eclipse.insert_end'] = M
