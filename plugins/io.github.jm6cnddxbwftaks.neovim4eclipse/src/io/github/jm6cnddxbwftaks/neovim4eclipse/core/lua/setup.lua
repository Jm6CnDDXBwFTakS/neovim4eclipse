-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- One-time session setup: options plus autocmds that push state to Eclipse.
-- - `timeout` and `timeoutlen` are left alone: Neovim's default (1000 ms) or the user's `init.lua`
--   decides how long Neovim waits for a mapping's second key. A shorter wait made a slowly typed
--   `[d` Vim's older `[d` (search for a macro definition, E388) instead of the diagnostics mapping,
--   as it does in plain Neovim when the pause is longer than the wait.
-- - `showmode=false`: Eclipse shows the mode in its own status line.
-- - Autocmds emit `eclipse_mode` (the mode, and whether the current window is a plug-in's focused
--   floating window: LuaScripts.WINDOWS' `focused_float`), `eclipse_insert_ending` (an insert is about
--   to end; the same second value; `eclipse_typed_text` instead where Eclipse may have typed it:
--   core/lua/insert_end.lua), `eclipse_cursor` (with the buffer
--   number, the window's top line, `line('w0')`, the window id, and its leftcol), `eclipse_buf_enter` (the
--   buffer and the window id: with a window per editor, docs/design/WINDOWS.md, the window tells
--   two editors on one file apart; whether the move is in the jump history; and the file of a
--   project's buffer without an editor, from LuaScripts.PROJECT_FILES, or `""`) and `eclipse_yank`
--   notifications handled by NotificationBridge.
-- - Unless the user's config sets `g:clipboard`, a clipboard provider whose copy sends
--   `eclipse_clipboard_copy` and whose paste is the `eclipse_clipboard_paste` request (see
--   ClipboardRegisters).
-- - The one argument is Eclipse's RPC channel number, which requests are sent to. It is kept in
--   `g:neovim4eclipse_channel` for LuaScripts.DOCUMENT_BUFFER_MODULE's write hook.
-- - The mappings of `gd`, `K`, the `gr*` keys, `gt` and `gT`, which send `eclipse_action` so that
--   the IDE does those, are LuaScripts.IDE_KEYS, run right after this script; `ZZ`, `ZQ` and the
--   history keys below are here.
-- - `Ctrl-O` and `Ctrl-I` past the end of a window's jumps are Eclipse's Back and Forward; a trail
--   of the `Ctrl-O` steps (module `neovim4eclipse.history`, LuaScripts.HISTORY_NOWHERE) lets
--   `Ctrl-I` undo the newest step first.
-- - The diagnostics namespace `neovim4eclipse` (LuaScripts.SET_DIAGNOSTICS) draws nothing, and,
--   unless the user's config has its own, a `vim.diagnostic` `on_jump` hook echoes the first line
--   of the problem `]d` lands on.
-- - The command-line window (`q:`, `q/`, `Ctrl-F` on the command line) sends `eclipse_cmdwin` with
--   its window and type when it opens, and ` eclipse_cmdwin_closed` when it closes: Eclipse draws
--   it from its grid, over the bottom of the editor (`editor/NeovimWindowPanel`), and leaves Neovim
--   in it (LuaScripts.STAYS_AFTER_ENTER).
-- - A guard against files a cloned repository brings: `package.path` and `package.cpath` lose
--   their `./` entries. Neovim's folder is the project's (`:lcd`), so a `require` of a module not
--   on the runtimepath (a config's `pcall(require, 'optional')`) would load `./optional.lua` from
--   the cloned repository.
--
-- Sent as LuaScripts.SETUP (core/LuaModules runs this file as a chunk of its own).

-- vim.rpcrequest needs Eclipse's channel number (rpcnotify(0, ...) below means "every
-- channel"). Eclipse passes it as the script's argument: inside Lua run through
-- nvim_exec_lua, nvim_get_chan_info(0) does not know which channel called.
local chan = tonumber(select(1, ...))
vim.g.neovim4eclipse_channel = chan
-- A guard against files of a cloned repository (see this file's header): no Lua modules from
-- the working folder (the project's).
local function without_working_folder(path)
  local kept = {}
  for entry in path:gmatch('[^;]+') do
    if not entry:match('^%.[/' .. string.char(92) .. ']') then -- ./?.lua; with a backslash on Windows
      kept[#kept + 1] = entry
    end
  end
  return table.concat(kept, ';')
end
package.path = without_working_folder(package.path)
package.cpath = without_working_folder(package.cpath)
-- The search options ('hlsearch', 'incsearch', 'ignorecase', 'smartcase', 'wrapscan', 'magic')
-- are left as init.lua and Neovim's defaults have them, as in a terminal: this runs after
-- init.lua, so a value set here would undo the user's (LuaScripts.SEARCH follows each of them).
vim.opt.showcmd = true
vim.opt.showmode = false
-- The user's insert-mode mappings and abbreviations stay: the text Eclipse typed is
-- re-typed into Neovim with nvim_feedkeys(text, 'n'), which applies none of them, so a
-- `jk` -> <Esc> mapping cannot end that re-typing half way (docs/design/INSERT_CTRL_KEYS.md, section 3).
-- The second value: whether the current window is a focused floating window of a
-- plug-in (a picker's prompt), as WINDOWS' focused_float says. Sent with every
-- mode, not on its own at WinEnter: the plug-in switches windows quietly in places
-- ('eventignore'), so only a value read at the mode change itself is sure to be current
-- when Eclipse decides who types an insert that begins (KeyInput.onModeReport).
-- Also at every SafeState, as Neovim is about to wait for a key, and even when the mode is
-- the one reported last: ModeChanged does not fire for a change made inside another
-- autocommand that is not ++nested (a plug-in's `:normal! v` in its WinEnter, an insert a
-- prompt buffer begins and ends there), and Eclipse may have read such a passing mode with
-- nvim_get_mode in between. Example: Neovim reports n, i, n as it leaves a picker, Eclipse's
-- own nvim_get_mode answers i after that, and nothing more changes: without this report
-- Eclipse would keep i. So whenever Neovim waits for a key, the last mode Eclipse has from
-- it is its mode (core/StateSync, "A report beats an answer"), with the exceptions of
-- SafeState itself (:help SafeState): not while an operator is pending, during Insert-mode
-- or command-line completion, and not in Terminal mode at all (measured), where a mode that
-- passed unreported stands until the next ModeChanged.
--
-- A mode that only passes by in the middle of an insert is not reported. A plug-in's
-- `:normal! zz` from a timer goes through Normal mode: Neovim fires ModeChanged from i to n, and
-- none for the way back, only SafeState with i. Told of that n, Eclipse took the insert it types
-- as ended and gave the next key to Neovim, which lacks the letters before it: `A`, the timer,
-- `BCD` left `AD`. What tells the two apart is InsertLeavePre, which Neovim fires right before
-- the ModeChanged of an insert that really ends (Esc, Ctrl-C, Ctrl-O, stopinsert), and not for a
-- `:normal`. So the inserts begun and not ended are counted:
--   i, a timer's `:normal! zz`        1        n at 1: passes by
--   i, a timer's `:normal! ix`        1, 2, 1  an insert inside the insert: passes by, too
--   i, Esc                            1, 0     n at 0: the insert's end, told at once
-- At once, since an InsertLeave handler may ask for something (input(), a password): no
-- ModeChanged or SafeState comes from inside it, and the keys must go to Neovim by then.
-- Neovim fires ModeChanged only for a mode other than the last it fired one for. After a timer's
-- `:normal! zz` that is n, so the insert's real end fires none. A `:noautocmd normal! zz` moves that
-- last mode without any event. So InsertLeavePre tells of every end itself, as a notification of its
-- own (`eclipse_insert_ending`), whatever ModeChanged says after it. Eclipse takes it as the mode n.
-- An insert Neovim types to its end is left alone (NeovimSession's onInsertEnding):
-- Neovim has the keys of that one, and n would end it for Ctrl-O too, before its niI is known.
-- SafeState sets the count right where an event was missed ('eventignore', :noautocmd). Terminal
-- mode has no SafeState, and no `:normal` passes through it: it is reported, and ends the count.
--
-- An insert in which Neovim has waited for a key (`waited`, set by SafeState) may be one Eclipse types: its end
-- goes to core/lua/insert_end.lua, which tells of it and asks for the typed text at once. Eclipse begins to type
-- only once Neovim is at rest in the insert, so a macro's inserts and a `:normal`'s, which never wait, need no
-- question: ten thousand of them would wait for ten thousand answers.
local open_inserts = 0
local waited = false

local function in_focused_float()
  local windows = package.loaded['neovim4eclipse.windows']
  return windows ~= nil and windows.focused_float(0)
end

local function report_mode(mode)
  vim.rpcnotify(0, 'eclipse_mode', mode, in_focused_float())
end

--- Insert or Replace mode (util/VimModes.isTyping in Java).
local function is_typing(mode)
  return mode:match('^[iR]') ~= nil
end

vim.api.nvim_create_autocmd('InsertEnter', {
  callback = function()
    open_inserts = open_inserts + 1
    if open_inserts == 1 then
      waited = false
      local caret = package.loaded['neovim4eclipse.typed_caret']
      if caret then
        caret.forget() -- the mark is of an earlier insert
      end
    end
    local typed_keys = package.loaded['neovim4eclipse.typed_keys']
    if typed_keys then
      typed_keys.insert_began()
    end
  end
})
-- Run at InsertLeavePre by an autocommand made before the user's init.lua (util/NvimExecutable.INSERT_END_HOOK):
-- autocommands run in the order they were made, and the typed text must be there for the user's handlers too.
package.loaded['neovim4eclipse.insert_ending'] = function()
  open_inserts = open_inserts - 1
  if open_inserts > 0 then
    return
  end
  local typed_keys = package.loaded['neovim4eclipse.typed_keys']
  if typed_keys then
    typed_keys.insert_over() -- before anything here waits: Neovim answers requests then
  end
  local insert_end = package.loaded['neovim4eclipse.insert_end']
  if waited and insert_end then
    insert_end.hand_over(in_focused_float())
  else
    vim.rpcnotify(0, 'eclipse_insert_ending', in_focused_float())
  end
end
vim.api.nvim_create_autocmd('ModeChanged', {
  callback = function()
    local mode = vim.api.nvim_get_mode().mode
    if mode == 't' then
      open_inserts = 0
    end
    local passes_by = open_inserts > 1 or (open_inserts == 1 and not is_typing(mode))
    if not passes_by then
      report_mode(mode)
    elseif not is_typing(mode) then
      -- A prompt a timer opens in the insert (`input()`, a hit-enter prompt) does not pass by: it is there until
      -- it is answered, and the keys are for it. A `:normal` is over by the time this runs.
      vim.schedule(function()
        local now = vim.api.nvim_get_mode().mode
        if now:match('^[cr]') then
          report_mode(now)
        end
      end)
    end
  end
})
vim.api.nvim_create_autocmd('SafeState', {
  callback = function()
    local mode = vim.api.nvim_get_mode().mode
    open_inserts = is_typing(mode) and 1 or 0
    waited = waited or is_typing(mode)
    local typed_keys = package.loaded['neovim4eclipse.typed_keys']
    if typed_keys then
      typed_keys.at_rest(is_typing(mode))
    end
    report_mode(mode)
  end
})
-- Neovim 0.13's multiple cursors (`Q`, `v_Q`, `zq`, `:help multicursor`) are cleared as an
-- insert begins, so no insert ever runs with them. Why: Neovim repeats an insert at every
-- cursor only when Neovim itself types it (live, or at Esc for `3A`, `R` and a block), but in
-- an editor Eclipse types the insert at its one caret and hands the text to Neovim at Esc;
-- Neovim then put it at the other cursors in its buffer only, Eclipse's text and Neovim's
-- differed, and the repair that follows took the extra cursors' text away again. Example:
-- `Q` on line 1, `j`, `A!`, Esc: without this, Neovim has "alpha!" and "beta!" where Eclipse
-- has only "beta!"; with it, both have "beta!" alone, as with no cursors. One check, in the
-- one place every insert passes (InsertEnter, also for `R`, `gR`, `c` and an insert a plug-in
-- begins), rather than a mapping per key that makes cursors. Normal-mode commands (`x`,
-- `dw`, `.`) still act at every cursor: those are Neovim's own changes, which Eclipse follows.
-- The marks' namespace is Neovim's (:help dev-multicursor); the gQ snapshot (`.last`) is left,
-- so gQ can bring the cursors back after the insert.
vim.api.nvim_create_autocmd('InsertEnter', {
  callback = function(ev)
    vim.api.nvim_buf_clear_namespace(ev.buf, vim.api.nvim_create_namespace('nvim.multicursor'), 0, -1)
  end
})
-- The window's top line and its leftcol (how far it is scrolled sideways) come along: Neovim
-- has already scrolled when CursorMoved fires, so the editor can scroll first and then place
-- the caret (docs/design/VIEWPORT.md, 3.2 and 3.5). Example: `90|` on a long line in a window
-- of 40 columns reports leftcol 69 with the cursor's 89.
vim.api.nvim_create_autocmd({'CursorMoved', 'CursorMovedI'}, {
  callback = function()
    local p = vim.api.nvim_win_get_cursor(0)
    vim.rpcnotify(0, 'eclipse_cursor', p[1], p[2], vim.api.nvim_get_current_buf(), vim.fn.line('w0'),
        vim.api.nvim_get_current_win(), vim.fn.winsaveview().leftcol)
  end
})
-- Each Eclipse document has its own buffer. When Neovim switches buffers by itself
-- (Ctrl-O across files, 'A, :b), Eclipse follows by activating that file's editor.
-- The third value: whether the move is in the window's jump history (it has an entry in
-- the buffer left, the alternate one), as for :b, Ctrl-O or :bufdo, but not for
-- :keepjumps or a script's nvim_win_set_buf with jumps kept out. Only then is Eclipse's
-- record of the switch a repeat that Back may step over (util/HistorySteps).
vim.api.nvim_create_autocmd('BufEnter', {
  callback = function(ev)
    -- In the command-line window: Eclipse draws that window (eclipse_cmdwin below) and
    -- leaves Neovim there. Its first BufEnter, as it opens, comes before Neovim marks it as
    -- that window, and is reported as any window's (LuaScripts.STAYS_AFTER_ENTER).
    if vim.fn.win_gettype() == 'command' then
      return
    end
    -- Neovim's autocommand window (win_gettype() 'autocmd'): a hidden window it opens only
    -- while it runs something on a buffer no window of the tab page shows (bufload(),
    -- nvim_buf_call(), autocommands for a hidden buffer), and closes when that is done.
    -- Nobody sees it and nothing was entered, so Eclipse is not told:
    -- it would send Neovim back from that window, and its reply, arriving later, would undo
    -- the move that followed. Example: harpoon's jump loads the file with bufload(), then puts
    -- it in the window with nvim_set_current_buf(); Eclipse's answer to the first BufEnter
    -- took the window back before it opened the file's editor.
    if vim.fn.win_gettype() == 'autocmd' then
      return
    end
    -- One of ui2's own buffers (UI2): its pager or prompt, entered for a moment. The
    -- editor draws it where it is; Eclipse is not told, or it would send Neovim back.
    -- The buffer, not the window: a file opened in the pager (gf, :e) is announced,
    -- and Eclipse sends Neovim back to the editor, as from any window it does not show
    -- (util/EnterDecision), so the file is never edited where Eclipse cannot see it.
    local ui2 = package.loaded['vim._core.ui2']
    if ui2 then
      for _, buf in pairs(ui2.bufs) do
        if buf == ev.buf then
          return
        end
      end
    end
    local left, jumped = vim.fn.bufnr('#'), false
    if left > 0 and left ~= ev.buf then
      for _, jump in ipairs(vim.fn.getjumplist()[1]) do
        if jump.bufnr == left then
          jumped = true
          break
        end
      end
    end
    -- The fourth value: the file of a buffer that has no editor yet (gf, 'A, quickfix:
    -- PROJECT_FILES), in a project or not, whose editor Eclipse opens; '' for any other.
    local project = package.loaded['neovim4eclipse.project_files']
    -- The fifth: whether a help page's window took this help buffer as its page
    -- (Ctrl-] in the help editor: WINDOWS' follow_page), so Eclipse leaves it there.
    local windows = package.loaded['neovim4eclipse.windows']
    local win = vim.api.nvim_get_current_win()
    local follows = windows ~= nil and windows.follow_page(win, ev.buf)
    -- The sixth: whether win is a plug-in's float Neovim stays in (WINDOWS' entered_float:
    -- a picker's prompt), which Eclipse leaves Neovim in rather than sending it back, so
    -- that the insert its plug-in starts begins there.
    vim.rpcnotify(0, 'eclipse_buf_enter', ev.buf, win, jumped,
      project and project.file_of(ev.buf) or '', follows, windows ~= nil and windows.entered_float(win))
  end
})
vim.api.nvim_create_autocmd('TextYankPost', {
  callback = function()
    -- If the user's config already makes Neovim sync the system clipboard
    -- (clipboard=unnamed/unnamedplus), do not also write it from Java: two writers
    -- race, and a linewise yank can come back as a charwise one (so P pastes inline).
    if vim.o.clipboard:find('unnamed', 1, true) then
      return
    end
    local e = vim.v.event
    -- "+y and "*y already went to the clipboard provider below; a second write would race.
    if e and (e.regname == '+' or e.regname == '*') then
      return
    end
    if e and e.regcontents then
      vim.rpcnotify(0, 'eclipse_yank', e.regcontents, e.regtype or 'v')
    end
  end
})
-- Eclipse is Neovim's clipboard provider (:help clipboard, ClipboardRegisters), so "+p and
-- "*p paste what was copied in any program, with no xclip, wl-paste or pbpaste needed.
-- A user who sets g:clipboard in init.lua (which runs before this) keeps their own provider.
if vim.g.clipboard == nil then
  local function copy(reg)
    return function(lines, regtype)
      vim.rpcnotify(chan, 'eclipse_clipboard_copy', reg, lines, regtype)
    end
  end
  local function paste(reg)
    -- A request: Neovim waits (at most about 2 s, see ClipboardBridge) for the text.
    return function()
      return vim.rpcrequest(chan, 'eclipse_clipboard_paste', reg)
    end
  end
  vim.g.clipboard = {
    name = 'eclipse',
    copy = { ['+'] = copy('+'), ['*'] = copy('*') },
    paste = { ['+'] = paste('+'), ['*'] = paste('*') },
    cache_enabled = 0,
  }
  -- Neovim reads g:clipboard once, when its clipboard script loads; reload it in case that
  -- already happened (the reload its own comments describe).
  vim.g.loaded_clipboard_provider = nil
  vim.cmd('runtime autoload/provider/clipboard.vim')
end
-- Keys only the IDE can carry out (gd, K, the gr* keys, gt): IDE_KEYS, run right after
-- this script, from the one table core/IdeKeys.
-- Ctrl-O and Ctrl-I are Neovim's, until its jump history has nothing further that
-- way: then they are Eclipse's Back and Forward (Alt+Left, Alt+Right), which also
-- record editor switches made in Eclipse (a tab click, Ctrl+F6, F3). Each editor is a
-- Neovim window with its own jump history (docs/design/WINDOWS.md, E2), and an
-- Eclipse switch is no Neovim jump, so without this Ctrl-O after a tab click did
-- nothing. Example: G in a.txt, click b.txt's tab, Ctrl-O: back in a.txt's editor
-- on its last line. getjumplist() gives { entries, position }: the position is the
-- entry Ctrl-O went to last, or #entries when it was not used since the last jump.
-- A key init.lua maps itself is left alone, and that is the opt-out (no switch: the
-- fallback acts only where Neovim would do nothing). vim.g.neovim4eclipse_ide_keys does
-- not cover it: wanting Vim's gd is no reason to lose Ctrl-O back to the last editor.
--
-- Ctrl-I retraces Ctrl-O. The trail is what each Ctrl-O step did, newest last: a jump
-- in a window ({ 'jump', n, win }, n jumps) or a Back step ({ 'back', id }, one entry
-- per step). Ctrl-I undoes the newest steps: Neovim's Ctrl-I for jumps, Eclipse's
-- Forward for Back steps, sent with the id of the oldest one to undo
-- (editor/NavigationHistorySteps finds the way back; util/HistorySteps on why ids). Without
-- the trail, Ctrl-I took a window's newer jump first, wherever it came in the run.
-- Example: in b.txt, Ctrl-O jumps into a.txt's file (the window moves into a.txt's
-- editor), then Backs go to b.txt's and a.txt's editors again; Ctrl-I in a.txt's editor
-- must undo the last Back, not the first jump. A count goes as far as the newest run of
-- one kind: 3<C-i> after two Back steps does nothing, as Vim's does past its history.
-- The trail is forgotten when a key is typed between (anything but Ctrl-O, Ctrl-I and a
-- count), when Eclipse says the user switched editors (history.forget), and when a jump
-- step's window is no longer current or has no newer jump; then the keys work as
-- without it.
local trail = {}
local next_id = 1
local MAX_TRAIL = 100 -- a held-down key: the oldest steps go first
local history = {}
--- Eclipse reports Back steps that went nowhere (the start of its history, or nothing
--- visible changed): steps first .. first + n - 1 leave the trail, so Ctrl-I does not
--- have to undo them. A step Ctrl-I already took is simply not found.
function history.nowhere(first, n)
  for i = #trail, 1, -1 do
    local s = trail[i]
    if s[1] == 'back' and s[2] >= first and s[2] < first + n then
      table.remove(trail, i)
    end
  end
end
function history.forget()
  trail = {}
end
function history.trail()
  return vim.deepcopy(trail)
end
package.loaded['neovim4eclipse.history'] = history
vim.on_key(function(_, typed)
  if typed ~= nil and typed ~= '' and #trail > 0 then
    -- typed can hold several keys (a key held down): each must be one of these.
    local other = vim.fn.keytrans(typed):gsub('<C%-O>', ''):gsub('<C%-I>', ''):gsub('<Tab>', '')
    if other:find('[^%d]') then
      trail = {}
    end
  end
end, vim.api.nvim_create_namespace('neovim4eclipse_history'))
local function push(entry)
  trail[#trail + 1] = entry
  if #trail > MAX_TRAIL then
    table.remove(trail, 1)
  end
end
local function mapped(key)
  return vim.fn.maparg(key, 'n') ~= ''
end
if not mapped('<C-o>') then
  vim.keymap.set('n', '<C-o>', function()
    local n = math.max(1, vim.v.count)
    local _, place = unpack(vim.fn.getjumplist())
    if place > 0 then
      if place >= n then -- else Neovim does nothing: a count larger than the history
        local win, last = vim.api.nvim_get_current_win(), trail[#trail]
        if last and last[1] == 'jump' and last[3] == win then
          last[2] = last[2] + n
        else
          push({ 'jump', n, win })
        end
      end
      return '<C-o>' -- not remapped (noremap): Neovim's own key, with the count typed
    end
    local first = next_id
    for id = first, first + n - 1 do
      push({ 'back', id })
    end
    next_id = first + n
    vim.rpcnotify(0, 'eclipse_action', 'history_back', vim.v.count, first)
    return ''
  end, { expr = true, desc = 'Eclipse: older jump, else Back' })
end
if not mapped('<C-i>') then
  vim.keymap.set('n', '<C-i>', function()
    local n = math.max(1, vim.v.count)
    local list, place = unpack(vim.fn.getjumplist())
    local newer = place + 1 < #list
    local last = trail[#trail]
    if last and last[1] == 'jump' and (last[3] ~= vim.api.nvim_get_current_win() or not newer) then
      trail, last = {}, nil
    end
    if not last then
      if newer then
        return '<C-i>'
      end
      vim.rpcnotify(0, 'eclipse_action', 'history_forward', vim.v.count, 0)
      return ''
    end
    if last[1] == 'jump' then
      if n > last[2] then
        return '' -- past this run of jumps
      end
      last[2] = last[2] - n
      if last[2] == 0 then
        trail[#trail] = nil
      end
      return '<C-i>' -- with the count typed: n jumps
    end
    for i = #trail - n + 1, #trail do
      if i < 1 or trail[i][1] ~= 'back' then
        return '' -- past this run of Back steps
      end
    end
    local oldest = trail[#trail - n + 1][2]
    for _ = 1, n do
      trail[#trail] = nil
    end
    vim.rpcnotify(0, 'eclipse_action', 'history_forward', vim.v.count, oldest)
    return ''
  end, { expr = true, desc = 'Eclipse: newer jump, else Forward' })
end
-- ZZ and ZQ save and close the Eclipse editor. Always mapped, whatever
-- neovim4eclipse_ide_keys says: Neovim's own ZZ (:x) would quit the embedded Neovim,
-- which serves every editor. Being mappings, Neovim decides when they apply: fZ, rZ
-- and "Z in a macro" are Neovim's to read, as for any key (no guessing in Java).
-- They are `:x` and `:q!`, and go the same way (LuaScripts.HOST_COMMANDS, looked up when a key is
-- pressed), so that they act on the file Neovim is in: as actions of the editor with the focus, a ZQ
-- right after :b closed.txt threw that editor's changes away. In a floating window they are
-- Neovim's own, as :x and :q! are there (ZZ: one that shows no file).
for key, command in pairs({ ZZ = { 'xit', false }, ZQ = { 'quit', true } }) do
  vim.keymap.set('n', key, function()
    local host = package.loaded['neovim4eclipse.host_commands']
    if host.neovim_owns(command[1]) then -- the host commands' one rule
      vim.cmd('normal! ' .. key)
      return
    end
    if key == 'ZZ' then
      -- :x: Neovim writes a changed buffer, then the editor closes. Its error (a write Eclipse
      -- refused) is shown as an error: raised from a key's callback it would show no text.
      local ok, err = pcall(host.write_quit, 'xit', false, {})
      if not ok then
        vim.api.nvim_echo({ { tostring(err) } }, true, { err = true })
      end
    else
      host.tell(command[1], command[2], {})
    end
  end, { desc = 'Eclipse: ' .. (key == 'ZZ' and 'save and close the editor' or 'close the editor') })
end
-- ZR (Neovim 0.13, :help ZR) is :restart, which would quit the embedded Neovim and leave a new one
-- that no editor follows: here it is Neovim > Restart Neovim..., which asks first, as :restart is on
-- the : line (HostCommand.Kind.RESTART). Also in a floating window: there is one Neovim to restart.
vim.keymap.set('n', 'ZR', function()
  package.loaded['neovim4eclipse.host_commands'].tell('restart', false, {})
end, { desc = 'Eclipse: Restart Neovim' })
-- A :restart run past the : line (a <Cmd> mapping, vim.cmd, :exe) cannot be stopped: Neovim saves
-- its session, starts the new server and quits with :qall (`:help :restart`). The new server waits
-- for a UI to attach to it, and none does here (Eclipse's channel is to this Neovim), so it would
-- run on unseen. When this Neovim ends for a restart, the new server is ended too, and Eclipse runs
-- its own Restart Neovim once this one has gone: the editors follow a new Neovim, as after
-- Neovim > Restart Neovim.
--
-- The new server is found as Neovim found it: one of this Neovim's own job channels (started by the
-- restart before its :qall, so there at VimLeavePre), running this Neovim's program (v:argv[1])
-- with --embed. A plug-in's own `nvim --embed` job is ended too; Neovim ends its jobs as it exits
-- anyway, unless one was started detached. A :restart whose :qall is refused (a changed buffer,
-- E37) never gets here: Neovim ends the new server itself, and goes on. `v:exitreason` is `restart`
-- for :restart and ZR, `restart!` for :restart! and a counted ZR (`3ZR`): both start a server.
vim.api.nvim_create_autocmd('VimLeavePre', {
  desc = 'Eclipse runs Restart Neovim for a :restart; the server it started is ended',
  callback = function()
    if not vim.startswith(vim.v.exitreason, 'restart') then -- restart or restart!
      return
    end
    for _, c in ipairs(vim.api.nvim_list_chans()) do
      if c.stream == 'job' and c.argv and c.argv[1] == vim.v.argv[1] and vim.tbl_contains(c.argv, '--embed') then
        vim.fn.jobstop(c.id)
      end
    end
    vim.rpcnotify(chan, 'eclipse_restarted')
  end,
})
-- Eclipse's problems arrive as diagnostics in the namespace 'neovim4eclipse' (SET_DIAGNOSTICS),
-- for Neovim's own ]d [d ]D [D. Nothing of them is drawn: Eclipse already underlines them
-- and marks the ruler, and Neovim's window is never seen anyway. Other namespaces (a
-- user's nvim-lint) keep their own display settings.
local diagnostics_ns = vim.api.nvim_create_namespace('neovim4eclipse')
vim.diagnostic.config({ virtual_text = false, virtual_lines = false, signs = false,
  underline = false, update_in_insert = false }, diagnostics_ns)
-- After ]d, the message of the problem landed on is shown by Neovim, as Eclipse's
-- status bar shows it after Ctrl+. (Next Annotation). Neovim's on_jump hook (0.12) runs
-- after the cursor moved. Only when init.lua set no hook of its own (nor the older
-- jump.float): a user's choice wins. The hook is global, so this echoes any namespace's
-- diagnostic, ours or nvim-lint's. Only the first line: Neovim's line holds one, and a
-- longer echo would open the output box on every jump (K shows the whole hover).
local jump = vim.diagnostic.config().jump or {}
if jump.on_jump == nil and not jump.float then
  vim.diagnostic.config({ jump = { on_jump = function(diagnostic)
    if diagnostic and diagnostic.message then
      vim.api.nvim_echo({ { (diagnostic.message:gsub('\n.*', '')) } }, false, {})
    end
  end } })
end
-- The command-line window (q:, q/, Ctrl-F on the command line) is a window of its own,
-- with no editor behind it: Eclipse draws it from its grid (ext_multigrid) over the
-- bottom of the editor, and sends it every key while it is open. The window's ID tells
-- Eclipse which grid to draw; its type (':', '/', '?') is for the panel's title.
-- Its buffer, kept from CmdwinEnter (fired in that window) to CmdwinLeave, which closes the
-- windows still showing it. Neovim deletes the buffer right after CmdwinLeave, and expects that
-- to close the window too; but where no other buffer is listed (a help page's editor: help and
-- the plug-in's home buffer are unlisted), deleting the current buffer makes an empty one in its
-- window instead, and Enter left an empty split in the editor's tab page.
local cmdwin_buf = nil
vim.api.nvim_create_autocmd('CmdwinEnter', {
  callback = function()
    cmdwin_buf = vim.api.nvim_get_current_buf()
    vim.rpcnotify(0, 'eclipse_cmdwin', vim.api.nvim_get_current_win(), vim.fn.getcmdwintype())
  end
})
vim.api.nvim_create_autocmd('CmdwinLeave', {
  callback = function()
    vim.rpcnotify(0, 'eclipse_cmdwin_closed')
    if cmdwin_buf and vim.api.nvim_buf_is_valid(cmdwin_buf) then
      for _, win in ipairs(vim.fn.win_findbuf(cmdwin_buf)) do
        pcall(vim.api.nvim_win_close, win, true) -- one closing already (:quit) refuses: pcall
      end
    end
    cmdwin_buf = nil
  end
})
-- Closes the command-line window without running its line: the window Neovim calls `command`
-- (win_gettype()), wherever the cursor is (0.13 lets Ctrl-W leave it), with its buffer, as :quit
-- there does; nothing when none is open. LuaScripts.CLOSE_COMMAND_WINDOW_KEYS calls it after the
-- keys that end a command half typed.
package.loaded['neovim4eclipse.cmdwin'] = {
  close = function()
    for _, win in ipairs(vim.api.nvim_list_wins()) do
      if vim.fn.win_gettype(win) == 'command' then
        pcall(vim.api.nvim_win_close, win, true)
      end
    end
  end,
}
