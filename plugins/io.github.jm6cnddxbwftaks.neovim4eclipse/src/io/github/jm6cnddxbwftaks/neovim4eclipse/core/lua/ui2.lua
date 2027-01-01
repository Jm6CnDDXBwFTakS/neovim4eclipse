-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Turns on Neovim's ui2, which draws the command line, its prompts, the pager and messages itself,
-- in four floating windows, so that the editor only copies their cells as it does any float's
-- (docs/ARCHITECTURE.md, "The command line and messages"). Run once at start, after the user's
-- config and after Eclipse's UI attached: ui2 does nothing without a UI. The one place the plug-in
-- talks to ui2 (`vim._core.ui2`, experimental in Neovim 0.12 and 0.13), so that a Neovim upgrade that
-- changes it is met here, and in `ui2_spec.lua`, which pins each ui2 behavior the plug-in relies
-- on.
--
-- ui2's four windows, each a float with its own buffer whose `'filetype'` names it: `cmd` (the
-- command line, and short messages after a command), `msg` (messages while typing), `pager` (`g<`,
-- long output; after a message cut short, the key `'messagesopt'`'s `pager:` names, none by
-- default since Neovim 0.13) and `dialog` (prompts such as `confirm()`). ui2 makes them again when one is closed,
-- and fires `FileType` each time.
--
-- What this adds to ui2:
-- - `'cmdheight'` 1, or the user's 2 or more, set after ui2 is on. ui2 leaves it at 0 and grows it
--   to the line's height while a `:` line is open; the window above then shrinks a row, and with
--   the cursor on its last row Neovim moves the cursor. At 1 the window
--   keeps its height: the screen is one row taller than the editor's text, and ui2's line lives in
--   that row. A user's 2 or more is kept as in a terminal, and the editor keeps that many rows
--   under the status line: the last value sent to Eclipse (`rows`, the sixth of
--   `eclipse_ui2_windows`; `util/BottomRows`). A set ui2 itself makes while a line is open fires no
--   autocommand and is not sent.
-- - A user's `'cmdheight'` 0 (in `init.lua`, or `:set ch=0` later), Neovim's way to give the line's
--   row to the text, is kept as a wish, not as the option: Neovim stays at 1, for the reason above,
--   and Eclipse is told (`overlay`, the fifth value of `eclipse_ui2_windows`). The editor then
--   keeps no row for the line and draws it over the status line while one is open (`util/Grids`,
--   `editor/StatusLineRow`), as Neovim does with 0. Messages go to ui2's message window then
--   (`msg`, at the bottom right, gone after a few seconds), as they would with nowhere to stay;
--   unless the user's config chose a place for them other than ui2's default. `:set ch=1` or more
--   ends it. Example: `vim.o.cmdheight = 0`: the editor shows one more text row, `:` covers the
--   status line until Enter or Esc, and `:w`'s message shows at the bottom right.
-- - Each window as wide as the screen. ui2 opens them 10,000 cells wide and lets Neovim clip them;
--   a client of multigrid gets the full width, which would pass the editor's limit on a float's
--   cells (`util/Grids`). Set at `FileType` and after a resize; ui2 still narrows the message
--   window to its text.
-- - The windows' ids sent to Eclipse (`eclipse_ui2_windows`: cmd, msg, pager, dialog), at start and
--   each time ui2 makes one again: the editor draws these even with the cursor in them and from the
--   start, before plug-ins' floats are. The plug-in's other scripts (SETUP's `BufEnter`, WINDOWS'
--   safety net) leave ui2's own buffers to it (`ui2.bufs`), not its windows: a file opened in the
--   pager (`gf`, `:e`) is announced, and Eclipse sends Neovim back to the editor, as from any
--   window it does not show.
-- - `:messages` shown in its page editor, not in ui2's pager: the history goes to Eclipse
--   (`eclipse_messages`, each entry as `{kind, text}`), whose page keeps it open, searchable and
--   copyable with the mouse (docs/USER_GUIDE.md, "The page editors"). ui2's handler of the history
--   is wrapped for that; `g<`, which shows the last command's output through the same event, still
--   opens ui2's pager. An empty history shows nothing, as in Vim.
-- - The type of each command line as it opens and closes (`eclipse_cmdline`: `:`, `/`, `?` ...,
--   then `""`): while a search is typed the editor follows the preview Neovim scrolls to
--   (`'incsearch'`).
--
-- Neovim's popup menu (the `:` line's Tab list, insert-mode completion) is Neovim's own too: the UI
-- is attached without `ext_popupmenu` (`NeovimConnection`), so Neovim draws it into a grid of its
-- own, which the editor draws as a float. So the switch that once turned off the plug-in's own
-- completion list was removed in 0.3.0 (README, "Settings", Removed).
--
-- Returns `true`, or the error's text when ui2 cannot be loaded or turned on (a Neovim without it:
-- the session then logs it and shows Neovim's line nowhere).
--
-- Sent as LuaScripts.UI2 (core/LuaModules runs this file as a chunk of its own).

local ok, ui2 = pcall(require, 'vim._core.ui2')
if not ok then
  return 'ui2 not available: ' .. tostring(ui2)
end
local group = vim.api.nvim_create_augroup('neovim4eclipse_ui2', { clear = true })
local kinds = { 'cmd', 'msg', 'pager', 'dialog' }

local function fit(win)
  if vim.api.nvim_win_is_valid(win) then
    pcall(vim.api.nvim_win_set_config, win, { width = vim.o.columns })
  end
end

-- 'cmdheight' 0, the user's wish: Neovim's own stays 1 (see above), the editor draws the
-- line over the status line. Read before ui2 and this script touch the option. Only a 0
-- a script set (init.lua, --cmd: last_set_sid not 0) is the user's: Eclipse's UI attaches
-- with ext_messages, and Neovim then sets 0 itself, with no script (measured on 0.12.6).
local configured = vim.api.nvim_get_option_info2('cmdheight', {}).last_set_sid ~= 0
local overlay = vim.o.cmdheight == 0 and configured
-- The command line's rows the user chose, which the editor keeps under the status line
-- (util/BottomRows): 'cmdheight' as a script set it, 1 when none did (Neovim's 0 then is
-- its own, above), 0 for the overlay. Example: `vim.o.cmdheight = 2` in init.lua: two rows,
-- as in a terminal. Changed only by a set of the user's (OptionSet below), never by ui2,
-- which grows the option by itself, without autocommands, while a long line is open.
local rows = overlay and 0 or (configured and math.max(1, vim.o.cmdheight) or 1)

local function send()
  local w = ui2.wins
  vim.rpcnotify(vim.g.neovim4eclipse_channel or 0, 'eclipse_ui2_windows', w.cmd, w.msg, w.pager, w.dialog, overlay, rows)
end

-- With no row for the line, messages go to ui2's message window, which shows them for
-- a while and needs no row of its own; back when the row returns. Only ui2's default
-- target is moved: a user's config that chose 'msg' keeps it, and the plug-in puts
-- back only what it moved. A prompt's list (inputlist(), z=) still stays with its
-- prompt: ui2 moves it into the prompt's dialog window (NeovimUi2IntegrationTest).
-- The target moved is the default one, `cfg.msg.targets.default`: ui2 keeps a table of
-- targets, by message kind, trigger or id, for messages that have one of their own, and the
-- default for the rest. Example: `enable({ msg = { targets = { default = 'cmd', progress = 'msg' } } })`;
-- enable() turns a config's single target (`targets = 'msg'`) into `{ default = 'msg' }`. A
-- kind the config sent elsewhere keeps its target.
local moved_messages = false
local function place_messages()
  local targets = ui2.cfg.msg.targets
  if overlay and targets.default == 'cmd' then
    targets.default = 'msg'
    moved_messages = true
  elseif not overlay and moved_messages then
    targets.default = 'cmd'
    moved_messages = false
  end
end

vim.api.nvim_create_autocmd('FileType', {
  group = group,
  pattern = kinds,
  callback = function(ev)
    for _, win in ipairs(vim.fn.win_findbuf(ev.buf)) do
      fit(win)
    end
    -- After ui2 stored the new window's id (it fires FileType while making it).
    vim.schedule(send)
  end,
})
vim.api.nvim_create_autocmd('VimResized', {
  group = group,
  callback = function()
    for _, kind in ipairs({ 'cmd', 'pager', 'dialog' }) do
      fit(ui2.wins[kind])
    end
  end,
})

local enabled, err = pcall(ui2.enable, {})
if not enabled then
  return 'ui2 not turned on: ' .. tostring(err)
end
if not ui2.msg then
  return 'ui2 not turned on (its enable returned early: no UI, or the config set enable = false)'
end
-- Windows ui2 made before this ran (the user's init.lua turned ui2 on first): no
-- FileType comes for them, so they are fitted here.
for _, kind in ipairs(kinds) do
  fit(ui2.wins[kind])
end

-- :messages to its page editor; g< (prev_cmd) to ui2's pager as before.
local messages = ui2.msg
local history_show = messages.msg_history_show
messages.msg_history_show = function(entries, prev_cmd, ...)
  if prev_cmd then
    return history_show(entries, prev_cmd, ...)
  end
  if #entries == 0 then
    return
  end
  local sent = {}
  for _, entry in ipairs(entries) do
    local text = {}
    for _, chunk in ipairs(entry[2] or {}) do
      text[#text + 1] = chunk[2]
    end
    sent[#sent + 1] = { entry[1], table.concat(text) }
  end
  vim.rpcnotify(vim.g.neovim4eclipse_channel or 0, 'eclipse_messages', sent)
end

-- With the overlay, output of more than one line (:ls, :reg, :!cmd, a plug-in's report)
-- goes to ui2's line as with a row, not to the message window, which would drop it
-- after a few seconds: ui2 then expands the line upward until the next key, as Neovim
-- with 'cmdheight' 0 keeps such output on screen, and the editor draws the expanded
-- line (util/Grids). Only while the plug-in moved the target (a config's own choice
-- stands), and not errors: on the line ui2 shows an error's first row only, with
-- "[+x]", and that row is the one the overlay hides; in the message window it is
-- whole. One-line messages stay in the message window.
local msg_show = messages.msg_show
local errors = { rpc_error = true, emsg = true, echoerr = true, lua_error = true }
messages.msg_show = function(kind, content, ...)
  if moved_messages and not errors[kind] then
    local text = {}
    for _, chunk in ipairs(content or {}) do
      text[#text + 1] = chunk[2]
    end
    if table.concat(text):find(string.char(10), 1, true) then -- a line break (a backslash escape is Java's too)
      -- ui2 keeps the previous message of each window (`messages.cmd.prev_msg`) and clears
      -- the line's when the line is cleared, which a collapsed line here is not: the same
      -- output again (:ls twice) would count as a repeat, "(1)", and not expand the line.
      if not messages.cmd_on_key then
        messages.cmd.prev_msg = ''
      end
      ui2.cfg.msg.targets.default = 'cmd'
      local ok, err = pcall(msg_show, kind, content, ...)
      ui2.cfg.msg.targets.default = 'msg'
      if not ok then
        error(err, 0)
      end
      return
    end
  end
  return msg_show(kind, content, ...)
end
-- The mode ('showmode') is drawn on ui2's line too and replaces the message there. ui2 holds it back
-- for two seconds after one of Neovim's own errors (`emsg`), so that it can be read. The plug-in's
-- are `echoerr` (nvim_echo with err = true), which ui2 does not count. Example: a :w that Eclipse
-- could not do says why, and an `i` right after would wipe it unread. Here, where ui2 has chosen
-- the message's window, and only for its line: an error in the message window or the pager (a
-- config's targets) is not in the mode's way, and the mode need not wait.
local show_msg = messages.show_msg
messages.show_msg = function(tgt, kind, ...)
  if tgt == 'cmd' and errors[kind] then
    messages.cmd.last_msg = os.time()
  end
  return show_msg(tgt, kind, ...)
end
-- With the overlay, no mode and no recording on the line, as in Neovim with 'cmdheight' 0: the line
-- has no row of its own. ui2 leaves them out by the option, which is 1 here (see above). Example:
-- `i`, then Ctrl-O and an :echo of three lines: `-- INSERT --` would stand where the third belongs.
local msg_showmode = messages.msg_showmode
messages.msg_showmode = function(content, ...)
  return msg_showmode(overlay and {} or content, ...)
end
-- The "[+N]" ui2 keeps for the line's rows past its one is put where its target says,
-- 'msg' again by the time the expanded line collapses: it would show beside the next
-- message. With the overlay the line's one row is hidden, so the mark has no place.
local set_pos = messages.set_pos
messages.set_pos = function(tgt, ...)
  local result = set_pos(tgt, ...)
  if moved_messages and tgt == 'cmd' then
    messages.virt.msg[messages.virt.idx.spill][1] = nil
  end
  return result
end

-- A stack, for a line opened inside another (<C-r>= on a : line): when the inner one
-- closes, Eclipse hears the outer one's type again, not "closed".
local open_lines = {}
vim.api.nvim_create_autocmd({ 'CmdlineEnter', 'CmdlineLeave' }, {
  group = group,
  callback = function(ev)
    if ev.event == 'CmdlineEnter' then
      open_lines[#open_lines + 1] = vim.fn.getcmdtype()
    else
      open_lines[#open_lines] = nil
    end
    vim.rpcnotify(vim.g.neovim4eclipse_channel or 0, 'eclipse_cmdline', open_lines[#open_lines] or '')
  end,
})
vim.o.cmdheight = math.max(1, rows) -- the user's 2 or more stays; 0 is the overlay's 1
place_messages()

-- :set ch=0 later turns the overlay on, :set ch=1 (or more) off; Neovim's own goes back to
-- 1 after a 0. Made after the line above, so that its own set is not taken for the
-- user's; `restoring` does the same for the set back to 1. Scheduled: setting an option
-- inside its own OptionSet is not seen by the other handlers (ui2's hides its line
-- window at 0 and shows it again at the 1).
local restoring = false
-- Counts the user's sets: a restore scheduled for a 0 runs only if no set came after
-- it (:set ch=0 | set ch=2 ends at 2). Not the option's value: ui2 changes that itself,
-- without autocommands, while a line is open, so a line opened before the restore
-- would make it look done, and ui2 would then leave 0 for good.
local sets = 0
-- 'cmdheight' belongs to a tab page in Neovim, and each editor is a tab page of its own
-- (LuaScripts.WINDOWS): a `:set ch=2` in one editor would leave the others at their own, while
-- the editor keeps one number of rows for all (util/BottomRows). So the user's height goes to
-- each tab page as it is entered, before Neovim draws it; a change Neovim makes itself while
-- switching (taking the entered tab page's value) is not the user's.
local switching = false
-- Neovim's own back to 1, the user's 0 kept as the overlay; Eclipse hears it.
local function restore()
  restoring = true
  pcall(function()
    vim.o.cmdheight = 1
  end)
  restoring = false
  send()
end
vim.api.nvim_create_autocmd('OptionSet', {
  group = group,
  pattern = 'cmdheight',
  callback = function()
    if restoring or switching then
      return
    end
    sets = sets + 1
    local mine = sets
    local zero = tonumber(vim.v.option_new) == 0
    -- What Neovim kept, not what was asked: `:set ch=1000` on a screen of 24 rows gives 22.
    rows = zero and 0 or vim.o.cmdheight
    if zero ~= overlay then
      overlay = zero
      place_messages()
    end
    if zero then
      vim.schedule(function()
        if sets ~= mine then
          return -- set again meanwhile (:set ch=0 | set ch=2): that one stands
        end
        restore()
      end)
    else
      send()
    end
  end,
})
vim.api.nvim_create_autocmd('TabLeave', {
  group = group,
  callback = function()
    switching = true
  end,
})
vim.api.nvim_create_autocmd('TabEnter', {
  group = group,
  callback = function()
    switching = false
    local want = math.max(1, rows)
    if vim.o.cmdheight ~= want then
      restoring = true
      pcall(function()
        vim.o.cmdheight = want
      end)
      restoring = false
    end
  end,
})
-- A set where OptionSet does not fire (:noautocmd, an autocommand without `nested`, such as
-- a config's RecordingLeave that sets ch=0) is taken the same way, at the next moment Neovim
-- waits for input: one check every route passes, not one per route. A 0 becomes the overlay;
-- another height the editor's rows.
-- Neovim's own is never 0 otherwise once this script ran (ui2 goes to 0 only after a
-- 0 it heard through OptionSet, which the handler above sets back to 1).
-- Nested: the set back to 1 must fire OptionSet, so that ui2 hears it (its own handler
-- would otherwise keep 0 and set Neovim's option to 0 again at each line's end); the
-- plug-in's own handler skips it (`restoring`).
vim.api.nvim_create_autocmd('SafeState', {
  group = group,
  nested = true,
  callback = function()
    if restoring then
      return
    end
    local now = vim.o.cmdheight
    if now ~= 0 then
      -- A 2 or more (or a 1 after a 2) set without autocommands is the user's too. Set again,
      -- with autocommands this time (SafeState is nested), so that everyone hears it as a :set:
      -- ui2, which otherwise puts its own height back at the next : line, and the OptionSet
      -- handler above, which takes the rows, ends the overlay and tells Eclipse. Not while a :
      -- line is open, where ui2 may grow the option to the line's height for a moment.
      if now ~= math.max(1, rows) and vim.fn.mode() ~= 'c' then
        vim.o.cmdheight = now
      end
      return
    end
    sets = sets + 1 -- a restore still scheduled for an earlier 0 is this one's
    rows = 0
    if not overlay then
      overlay = true
      place_messages()
    end
    restore()
  end,
})
send()
return true
