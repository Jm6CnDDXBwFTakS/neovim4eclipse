-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `neovim4eclipse.ex_mode`: Neovim 0.13's Ex mode (`1q:`, `:exmode`) with
-- Eclipse's commands carried out by Eclipse, as on the `:` line. Returns true when Ex mode is on,
-- else why it is off.
--
-- Why: Ex mode runs each line itself (`nvim_exec2`, `vim.cmd`), not through the command line, so
-- the `:` line's gate (LuaScripts.HOST_COMMANDS, `CmdlineLeavePre`) never sees it. Left alone,
-- `:e other.txt` there opens the file in Neovim behind Eclipse's back, `:qa!` ends the embedded
-- Neovim, and once Neovim has moved to another window, the next lines typed are typed into that
-- file, in Insert mode.
--
-- The files, in the order they run, each a chunk of its own:
-- - neovim.lua: the adapter, the one place that knows Neovim's Ex mode inside, and its
--   fingerprint. It puts its functions in `package.loaded['neovim4eclipse.ex_mode.neovim']`.
-- - init.lua (this one): the policy, which uses only the adapter's functions (neovim.lua lists
--   them). When Neovim offers an API for Ex mode, the adapter changes, this file need not.
--
-- The rules, each with the one place that keeps it:
-- 1. Every line Ex mode runs passes the `:` line's gate first (`check`, which the adapter calls
--    for each command Ex mode runs): a command that is Eclipse's runs as `:Eclipse ++run`, a line
--    with one among others is refused (`:Eclipse ++alone`), the rest are Neovim's, untouched.
--    Example: `tabn 3` goes to Eclipse; `if 1`, `q`, `endif` is refused whole, as one block, and
--    the refusal shows in Ex mode's transcript; `2d` and `s/a/b/` run in Neovim. A block is also
--    checked as Neovim reads it, its lines continued with `\` joined (`sil` and `\ent! qa!` are
--    `silent! qa!`): refused if either way finds an Eclipse command.
-- 2. Ex mode runs only where the adapter knows how it is built (`N.supported()`): on any other
--    Neovim, `1q:` and `:exmode` say Ex mode is off, and open nothing.
-- 3. While Ex mode is open, Insert mode is only in its window: Ex mode ends when Neovim's current
--    window leaves it (`WinEnter`, the guard), wherever that came from (a click in another editor, a
--    window a plug-in enters), and Insert mode ends when its window closes by any other way
--    (`CmdwinLeave`: `:exe "only"` closes it from the window it runs in, and no WinEnter follows).
--    Ex mode starts in Insert mode, and without the guard the next lines would be typed into the
--    file the window moved to.
-- 4. An Eclipse command runs once Ex mode has closed, in the window Ex mode ran in (`after`), as
--    from the `:` line; then Ex mode opens again in the editor Eclipse brought to the front
--    (`M.reopen`), as Vim's Ex mode stays after `:e`: only after a command Neovim waited for and
--    Eclipse answered (`host.answers()`: `:e` of a file no editor shows, `:tabn`, `:sp`), the one
--    moment it is known which editor is in front. After any other (`:bd`, `:close`, `:wa`, `:e` of
--    a file another editor shows, which Neovim jumps to itself), Eclipse acts later, and Ex mode
--    stays closed. A command Ex mode ends at (`:q`, `:wq`, `:vi`) runs on Ex mode's own exit route, where Ex
--    mode has closed before it: it runs at once, and Ex mode stays closed, as in Neovim.
--    Why after, not in Ex mode's own call: Ex mode runs a line inside `nvim_win_call`, which puts
--    Neovim's current window back when it returns, while Eclipse has moved to another editor;
--    Neovim and Eclipse would then show different files.
-- 5. A file Neovim itself opens in the window Ex mode's lines run in (`:b other.txt`, `:exe "e
--    other.txt"`) leaves Ex mode open, its next lines running in that file, as in Vim. Eclipse
--    follows: it brings the file's editor to the front and shows that editor's window, which is this
--    very window by then (the window travels, docs/design/WINDOWS.md). Entering it would end Ex mode
--    by rule 3, some moments after the jump, so the show (windows/init.lua, `M.show`), told that
--    the editor draws Ex mode's window, asks `M.runs_in` and leaves Neovim in Ex mode's window. The same
--    when Eclipse has no editor for the file (`:exe "e nosuch.txt"`) and shows the attached one
--    again. A show for any other reason ends Ex mode, also of this very window: after Detach and
--    Attach Neovim the editor does not draw it, and the next line would be typed into the file.
--
-- What Ex mode then does not do as in Vim: its transcript starts over when it opens again after
-- an Eclipse command (the history stays: Up or `k`); an error of an Eclipse command (E37) shows on
-- the message line, not in the transcript.

local N = package.loaded['neovim4eclipse.ex_mode.neovim']
local host = package.loaded['neovim4eclipse.host_commands'] -- sent before this script
local M = {}

local function error_message(text)
  vim.api.nvim_echo({ { text } }, true, { err = true })
end

-- An error while reading Neovim's Ex mode (a Neovim built in a way the adapter never met) turns
-- Ex mode off too, never the plug-in: this script runs at every session start.
local read, supported, why = pcall(N.supported)
if not read then
  supported, why = false, 'its code could not be read (' .. tostring(supported) .. ')'
end
M.supported = supported

if not supported then
  -- Rule 2: Ex mode is off. `1q:` and `:exmode` say why and open nothing.
  N.wrap_open(function()
    return function()
      error_message('Ex mode is off: ' .. why .. ' (neovim4eclipse). Use the : line.')
    end
  end)
  package.loaded['neovim4eclipse.ex_mode'] = M
  return why -- NeovimSession logs it
end

-- The open Ex window's buffer, or nil: what the guard watches.
local ex_buf

-- A block as nvim_exec2 reads it (:help line-continuation): a line that starts with `\` (after
-- blanks) continues the line before it, one that starts with `"\ ` is a comment inside it. Example:
-- `if 1`, `sil`, `\ent! qa!`, `endif` is `if 1`, `silent! qa!`, `endif`. ('cpoptions' with C
-- turns this off; joining anyway only refuses more.)
local function joined(src)
  local lines = {}
  for line in (src .. '\n'):gmatch('([^\n]*)\n') do
    if #lines > 0 and line:match('^%s*\\') then
      lines[#lines] = lines[#lines] .. line:gsub('^%s*\\', '', 1)
    elseif not (#lines > 0 and line:match('^%s*"\\ ')) then
      lines[#lines + 1] = line
    end
  end
  return table.concat(lines, '\n')
end

-- Rule 1: the gate, for a command Ex mode is about to run. `ends`: Ex mode ends before it runs
-- (its exit route), so an Eclipse command can run where it is. Example: `tabn 3` gives
-- `{ later = 'Eclipse ++run 7461626e2033' }`, `q` gives 'Eclipse ++run 71' to run at once.
-- Also for each line route 5 of the adapter probes.
local function check(src, ends)
  local cmd = host.gate(src)
  if src:find('\n') and (cmd or host.gate(joined(src))) then
    return host.refusal -- a block: refused whole, never run (host.gate splits it at line breaks)
  end
  if cmd and host.is_run(cmd) and not ends then
    return { later = cmd }
  end
  return cmd
end

-- Rule 4: after Ex mode's Enter map, an Eclipse command left for later runs, Ex mode closed.
local function after(later)
  if not later then
    return
  end
  local buf = ex_buf
  ex_buf = nil
  if buf then
    N.close(buf)
  end
  if vim.api.nvim_win_is_valid(later.win) then
    vim.api.nvim_set_current_win(later.win)
  end
  local answered = host.answers()
  local ok, err = pcall(vim.cmd, later.cmd)
  if not ok then
    error_message(host.error_text(err))
  end
  if host.answers() == answered then
    return -- Eclipse acts later (`:bd`, `:wa`), or refused: which editor will be in front is not known
  end
  -- Ex mode again, ahead of any key typed meanwhile ('i'), so that a line typed ahead
  -- (`e other.txt<CR>2d<CR>`) runs in Ex mode, as typed, not as Normal mode keys in the file.
  vim.api.nvim_feedkeys(vim.api.nvim_replace_termcodes(
    "<Cmd>lua package.loaded['neovim4eclipse.ex_mode'].reopen()<CR>", true, false, true), 'ni', false)
end

-- Rule 1 and 3: each Ex mode that opens is checked and guarded.
N.wrap_open(function(open)
  return function(...)
    local caller = vim.api.nvim_get_current_win()
    open(...)
    local buf = N.ex_window(caller)
    if not buf then
      return -- none opened (E1292, shown by Neovim)
    end
    if N.wrap_lines(buf, check, after) ~= 4 then
      -- Not reached where the fingerprint matched: Enter there is not the function the adapter
      -- knows. Nothing runs from this window then; it stays open, to be closed as any window is.
      local refuse = function()
        error_message('Ex mode is off: its Enter key is not the one the plug-in knows'
          .. ' (neovim4eclipse). Close this window with :q on the : line.')
      end
      for _, mode in ipairs({ 'n', 'i' }) do
        for _, lhs in ipairs({ '<CR>', '<NL>' }) do
          vim.keymap.set(mode, lhs, refuse, { buf = buf })
        end
      end
      return
    end
    ex_buf = buf
  end
end)

-- Rule 3: the guard.
vim.api.nvim_create_autocmd('WinEnter', {
  desc = 'Ex mode ends when Neovim leaves its window',
  callback = function()
    local buf = ex_buf
    if not buf or vim.api.nvim_get_current_buf() == buf then
      return
    end
    ex_buf = nil
    vim.cmd.stopinsert()
    -- Closing a window is refused in some autocommands (E1312): then once this one is over.
    if not pcall(N.close, buf) then
      vim.schedule(function()
        pcall(N.close, buf)
      end)
    end
  end,
})
-- Ex mode closed its own way (`:vi`, `:q`), or by a command that closed its window from inside
-- (`:exe "only"`, no WinEnter then): nothing left to guard, and no Insert mode left behind in the
-- window Neovim is in now (on Ex mode's own exit route it ends Insert mode too).
vim.api.nvim_create_autocmd('CmdwinLeave', {
  desc = 'Ex mode closed',
  callback = function()
    if ex_buf then
      ex_buf = nil
      vim.cmd.stopinsert()
    end
  end,
})

--- Rule 4: opens Ex mode again after an Eclipse command, in the editor now in front: only in an
--- editor's window (a plain window showing a document, not the home window) and in Normal mode,
--- so never over a float, a page or a prompt the command left. Example: after `qa` closed every
--- editor, the home window is in front, and Ex mode stays closed.
function M.reopen()
  if ex_buf or vim.api.nvim_get_mode().mode ~= 'n' then
    return
  end
  local win = vim.api.nvim_get_current_win()
  if vim.fn.win_gettype(win) ~= '' or vim.api.nvim_win_get_config(win).relative ~= '' then
    return
  end
  local documents = package.loaded['neovim4eclipse.document_buffer']
  if not (documents and documents.is_document(vim.api.nvim_win_get_buf(win))) then
    return
  end
  local windows = package.loaded['neovim4eclipse.windows']
  if windows and win == windows.home() then
    return
  end
  N.open()
end

--- Whether Ex mode is open, Neovim is in its window, and its lines run in window win (the one it was opened from).
--- For the show of an editor (windows/init.lua), which then leaves Neovim where it is.
function M.runs_in(win)
  return ex_buf ~= nil and vim.api.nvim_get_current_buf() == ex_buf and vim.fn.win_getid(vim.fn.winnr('#')) == win
end

package.loaded['neovim4eclipse.ex_mode'] = M
return true
