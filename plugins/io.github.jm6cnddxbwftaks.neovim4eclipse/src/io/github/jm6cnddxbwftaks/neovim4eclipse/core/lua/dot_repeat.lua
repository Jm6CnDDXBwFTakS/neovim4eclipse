-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `package.loaded['neovim4eclipse.dot_repeat']`: `.` and the `.` register know the text of
-- an insert Eclipse typed and a plug-in ended.
--
-- What it is for. Neovim repeats an insert by the keys it was typed with (its redo buffer, `:help single-repeat`),
-- and those of Eclipse's insert it never saw. At the user's own Esc Eclipse types the text again into the insert,
-- which still goes on (util/InsertReplay). When a plug-in ends the insert (`stopinsert`) it is over by the time
-- anybody could: the text is written as lines (insert_end.lua), and `.` after `A`, "AB" would repeat an empty `A`.
--
-- How. No API sets the redo buffer, but every command run fills it. So the same command is run again, with the
-- text typed this time, in a hidden buffer of its own: `ciwAB<Esc>` there, and `.` changes the next word into
-- "AB". Neovim tells which command it was: the CmdAtom event (`:help CmdAtom`) comes once a command is over, its
-- mappings resolved, as `ciw<Esc>` here.
--
-- When not. `.` then stays what Neovim made of it, the command without the text. Each rule is one check:
--   * only a command in known_entry() is run: one that begins an insert and does nothing else. Never an Ex command
--     (`c:call Pay()<CR>`) or a mapping's function, which would then run twice;
--   * not a selection made with a search, `gv` or the mouse: `.` repeats those on an area of the same size
--     (`:help visual-repeat`), which would be that of the hidden buffer's text;
--   * not if anything changed the text after the insert (a mapping's `<Esc>x`, a plug-in's scheduled `normal! x`):
--     `.` repeats that. Seen from `b:changedtick`, since only typed keys tell of themselves in a CmdAtom;
--   * not if another insert began (InsertEnter): `.` is that one's. An insert a plug-in began by itself (a scheduled
--     `startinsert`) has no CmdAtom at all, and the next command's would be taken for it. Every known command begins
--     an insert, so none gets past this;
--   * not after a `Ctrl` key in the insert: Neovim has typed text of its own then, and known_entry() refuses the keys;
--   * not unless Neovim is at rest in Normal mode: another insert has begun, and has the redo buffer.
local M = {}
local group = vim.api.nvim_create_augroup('neovim4eclipse_dot_repeat', {})
local scratch = nil
local MOST_LINES = 1000 -- of deleted text worth copying: a larger change goes by a motion that needs no text of its own

-- Neovim gathers the keys of `cgn` for a CmdAtom only if one was listened for as its `gn` began. For the others
-- listening from the insert's end on is enough (M.expect). So while a `c` waits for its motion (operator-pending mode)
-- there is a listener that does nothing.
--
-- Why not listen all the time, which would be one line. With any CmdAtom autocommand Neovim 0.13.0 reads the buffer a
-- command began in once the command is over, also if the command wiped it: `:q` in the command-line window (`q:`) read
-- freed memory, and Neovim could crash. It also leaves files closed with `:bdelete` out of `:oldfiles`
-- (https://github.com/neovim/neovim/issues/43437). When this can go: docs/UPGRADING.md, "Neovim".
local change_pending = vim.api.nvim_create_augroup('neovim4eclipse_dot_repeat_change', {})
local modes = vim.api.nvim_create_augroup('neovim4eclipse_dot_repeat_modes', {})
local function stop_listening()
  vim.api.nvim_clear_autocmds({ group = change_pending })
end
vim.api.nvim_create_autocmd('ModeChanged', { group = modes, pattern = { '*:no*', 'no*:*' }, callback = function()
  stop_listening()
  if vim.v.event.new_mode:match('^no') and vim.v.operator == 'c' then
    vim.api.nvim_create_autocmd('CmdAtom', { group = change_pending, callback = function() end })
  end
end })
-- A motion that wipes the buffer: `c:bwipeout<CR>`.
vim.api.nvim_create_autocmd('BufWipeout', { group = modes, callback = stop_listening })

--- The rest of `keys` behind the one motion or text object they begin with: 'wc' for '2wwc'. Nil if they begin with
--- something else. A mark's motion is none of them: the hidden buffer has no marks.
local function behind_motion(keys)
  keys = keys:gsub('^[1-9]%d*', '')
  local rest = keys:match('^[wWeEbBhljkGHLM0^$%%{}()+_|;,-](.*)$') or keys:match('^g[geE0^$mM_jk](.*)$')
      or keys:match('^[ia][%w"\'`()%[%]{}<>](.*)$') or keys:match('^[fFtT][^\128-\255%c](.*)$')
      or keys:match('^\128k[lrud](.*)$') -- the arrow keys
  if rest then
    return rest
  end
  local char -- one character of several bytes
  char, rest = keys:match('^[fFtT][\194-\244]([\128-\191]+)(.*)$')
  return char and rest
end

--- The rest of `keys` behind a search, the pattern typed (`/two<NL>`) or the last one (`n`, `gn`). No control
--- character in it: `<C-r>=` evaluates an expression.
local function behind_search(keys)
  keys = keys:gsub('^[1-9]%d*', '')
  return keys:match('^[nN](.*)$') or keys:match('^g[nN](.*)$') or keys:match('^[/?][^%c\128]*\n(.*)$')
end

--- The rest of a Visual command's keys at its `c`, the selection before it: '"ac' for 'viw"ac'.
local function behind_selection(keys)
  while keys and not keys:match('^c') and not keys:match('^"') do
    keys = keys:match('^[oOvV](.*)$') or behind_motion(keys)
  end
  return keys
end

--- `keys` without the <Esc> that ended the insert, if they are a command that only begins an insert, the register
--- it writes to, and whether it is a change (it deletes text first): '"aciw<Esc>' gives '"aciw', 'a', true. Else
--- nil. The keys are as typed without mappings.
---
--- Neovim writes a character's byte 128 as three (`\128\254X`), as 128 also begins a special key (`<Left>` is
--- `\128kl`). The answer has the character itself, for `:normal`. To tell the two apart here, the rules look at the keys
--- with another byte in its place: "’" is the bytes 226 128 153, as in `ct’`.
local function known_entry(keys)
  local typed = keys:match('^(.*)\27$')
  if not typed then
    return nil
  end
  local entry = typed:gsub('\128\254X', '\128')
  typed = typed:gsub('\128\254X', '\129')
  -- Not the clipboard's registers, + and *: the hidden buffer's text would be in the clipboard for a moment.
  local register, command = typed:match('^"([%w_%-"])(.*)$')
  command = command or typed
  if command:match('^[vV]') then -- not `2v`, an area twice as large as the last one selected
    local change = behind_selection(command:sub(2)) or ''
    local named, operator = change:match('^"([%w_%-"])(.*)$')
    if (operator or change) == 'c' then
      return entry, named or register, true
    end
    return nil
  end
  local count = command:match('^[1-9]%d*') or ''
  if #count > 4 then
    return nil -- `1000000A`: its copies would be made at once, and Ctrl-C does not end that
  end
  command = command:sub(#count + 1)
  if command:match('^[iIaAoO]$') or command:match('^g[iI]$') then
    return entry, register, false
  end
  if command:match('^[sSC]$') or command == 'cc' then
    return entry, register, true
  end
  local motion = command:match('^c(.+)$')
  if motion and (behind_motion(motion) == '' or behind_search(motion) == '') then
    return entry, register, true
  end
  return nil
end

--- Texts to run the command on, until one lets it begin its insert, each { lines, cursor }: `ci(` needs a pair of
--- parentheses, `cfx` an `x` behind the cursor, `c10j` ten lines.
---
--- `deleted`, for a change: the lines it deleted, and `behind`, the rest of the last one and the next line. The surest
--- text, and the only one a search finds its pattern in: `c/five` ends right before the "five", or at the end of the
--- line above it. The cursor is at its start, then at its end for a command that goes back (`cb`, `c?two`). It can
--- lack what the command needs to see around it (the parentheses of `ci(`).
local function samples(entry, deleted, behind)
  local tries = {}
  if deleted then
    -- A register's line has a NUL character as a line break, which no line of a buffer may have.
    local lines = vim.tbl_map(function(line) return (line:gsub('\n', '\0')) end, deleted)
    local at_end = { #lines, #lines[#lines] }
    lines[#lines] = lines[#lines] .. behind[1]
    lines[#lines + 1] = behind[2]
    tries = { { lines, { 1, 0 } }, { lines, at_end } }
  end
  local char = entry:match('[fFtT]([^\128-\255%c])c?$') or entry:match('[fFtT]([\194-\244][\128-\191]+)c?$') or 'x'
  local wide, tall = ('x '):rep(200), {}
  for i = 1, 41 do
    tall[i] = wide
  end
  for _, lines in ipairs({ { '' }, { char:rep(9) .. ' ' .. char:rep(9) }, { '"x"' }, { "'x'" }, { '`x`' }, { '((x))' },
    { '[[x]]' }, { '{{x}}' }, { '<<x>>' }, { '<a><a>x</a></a>' }, tall }) do
    tries[#tries + 1] = { lines, { math.ceil(#lines / 2), math.floor(#lines[1] / 2) } } -- the middle
  end
  return tries
end

--- Runs `entry`, `typed`, <Esc> in the hidden buffer, which has the text `sample`. Mappings and abbreviations do not
--- count (`normal!`).
local function run(sample, entry, typed)
  if vim.fn.mode():match('^[vV]') then
    vim.cmd('normal! \27') -- a selection whose motion failed is still there
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, sample[1])
  vim.api.nvim_win_set_cursor(0, sample[2])
  pcall(vim.cmd, { cmd = 'normal', bang = true, args = { entry .. typed .. '\27' }, mods = { keeppatterns = true } })
end

-- Typed in place of the text, to see where it would go; <Cmd> runs in any mode and types nothing.
local ASK_MODE = vim.keycode("<Cmd>lua package.loaded['neovim4eclipse.dot_repeat'].mode = vim.fn.mode()<CR>")

--- Fills the redo buffer: runs `entry` with `typed` where it begins an insert. A command that fails ends there, and
--- the text after it would run as commands ("dd" typed), so it is tried without the text first.
local function type_again(entry, typed, tries)
  for _, sample in ipairs(tries) do
    M.mode = nil
    run(sample, entry, ASK_MODE)
    if M.mode == 'i' then
      run(sample, entry, typed)
      break
    end
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '' })
end

--- Runs `f` in the hidden buffer and leaves no trace of it: the clipboard is not touched (`'clipboard'` "unnamedplus"
--- sends a `c`'s text there), and the registers a `c` writes, the character `;` looks for and how the last search
--- went are put back. (Its pattern and history stay by themselves: `:keeppatterns` in run().)
local function untraced(register, f)
  local clipboard, registers = vim.o.clipboard, {}
  local char, forward, highlighted = vim.fn.getcharsearch(), vim.v.searchforward, vim.v.hlsearch
  local names = { '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', '-' }
  if register and register:match('%a') then
    names[#names + 1] = register:lower() -- "A appends to a
  end
  -- Last: it only points to one of the others. Not if that is the clipboard ("+yw before the insert): setting it
  -- copies the old text there again, over what another program copied since. Nothing moved it then: a command that
  -- writes a register had moved it off the clipboard itself, before the insert.
  local points_to = vim.fn.getreginfo('"').points_to
  if points_to ~= '+' and points_to ~= '*' then
    names[#names + 1] = '"'
  end
  for i, name in ipairs(names) do
    registers[i] = vim.fn.getreginfo(name)
  end
  vim.o.clipboard = ''
  local ok, problem = pcall(function()
    if not (scratch and vim.api.nvim_buf_is_loaded(scratch)) then
      scratch = vim.api.nvim_create_buf(false, true)
      vim.bo[scratch].undolevels = -1
      vim.bo[scratch].modifiable = true -- a user's `:set nomodifiable` holds for new buffers too
      -- The text has its line breaks and indents as Eclipse typed them (InsertReplay.ENTER).
      vim.bo[scratch].autoindent = false
      vim.bo[scratch].indentexpr = ''
      vim.bo[scratch].textwidth = 0
    end
    vim.api.nvim_buf_call(scratch, f)
  end)
  for i, name in ipairs(names) do
    vim.fn.setreg(name, registers[i])
  end
  vim.fn.setcharsearch(char)
  vim.v.searchforward, vim.v.hlsearch = forward, highlighted
  vim.o.clipboard = clipboard
  if not ok then
    error(problem, 0)
  end
end

--- Runs `f` with no autocommand hearing of it, and no message ("5 fewer lines" of a `c5j`). (:noautocmd, not 'eventignore' set and put back: that is an
--- OptionSet itself.)
local function unheard(f)
  M.job = function()
    M.job = nil -- it holds the text
    f()
  end
  vim.api.nvim_cmd({ cmd = 'lua', args = { "package.loaded['neovim4eclipse.dot_repeat'].job()" },
    mods = { noautocmd = true, silent = true } }, {})
end

--- `atoms`: the commands that are over since the insert's end, its own first. `after`: the buffer, its
--- `b:changedtick` as the insert's handlers were done, and the text `behind` the insert: its line's, and the next line.
local function record(atoms, typed, after)
  local mode = vim.api.nvim_get_mode()
  if mode.mode ~= 'n' or mode.blocking then
    return
  end
  if vim.api.nvim_buf_is_valid(after.buf) and vim.api.nvim_buf_get_changedtick(after.buf) ~= after.tick then
    return
  end
  for i = 2, #atoms do -- in another buffer
    if atoms[i].changed then
      return
    end
  end
  local insert = atoms[1]
  if insert.atoms and #insert.atoms > 0 then
    insert = insert.atoms[#insert.atoms] -- a mapping's last command
  end
  local entry, register, change = known_entry(insert.keys or '')
  if entry then
    -- What the command deleted is in its register ("_ gives one empty line).
    local deleted = change and vim.fn.getreginfo(register or '"').regcontents
    local tries = samples(entry, deleted and #deleted > 0 and #deleted <= MOST_LINES and deleted, after.behind)
    unheard(function()
      untraced(register, function() type_again(entry, typed, tries) end)
    end)
  end
end

--- An insert is ending whose text Neovim never saw as keys: `typed`, as `normal!` types it. To be called in
--- InsertLeavePre. The command is not over yet; its CmdAtom comes later, with those of the commands a mapping runs
--- behind it, all at once. If it has none (an insert a plug-in began by itself), the listening ends once Neovim waits for
--- a key: no command may run while anybody listens without need (`change_pending`).
function M.expect(typed)
  local atoms, over = {}, false
  local line, col = unpack(vim.api.nvim_win_get_cursor(0))
  local after = { buf = vim.api.nvim_get_current_buf(), behind = vim.api.nvim_buf_get_lines(0, line - 1, line + 1, false) }
  after.behind[1] = after.behind[1]:sub(col + 1)
  local function forget()
    over = true
    vim.api.nvim_clear_autocmds({ group = group })
  end
  local function look()
    after.tick = vim.api.nvim_buf_get_changedtick(after.buf)
  end
  look()
  vim.api.nvim_clear_autocmds({ group = group })
  -- What the insert's own handlers change does not count: Neovim keeps the insert for `.` then, as in a terminal.
  -- Made now, these run behind them; ModeChanged is the last event of an insert's end.
  vim.api.nvim_create_autocmd({ 'InsertLeave', 'ModeChanged' }, { group = group, buffer = after.buf, once = true,
    callback = look })
  vim.api.nvim_create_autocmd('InsertEnter', { group = group, callback = forget })
  -- Keys that already wait run before the CmdAtom comes. One of them may wipe the buffer it began in: this one, or
  -- another one it goes to first (`q:`, `:q`).
  vim.api.nvim_create_autocmd({ 'BufLeave', 'BufWipeout' }, { group = group, buffer = after.buf, callback = forget })
  vim.api.nvim_create_autocmd('SafeState', { group = group, callback = function()
    if vim.fn.mode(1) == 'n' then
      vim.schedule(function() -- behind the CmdAtom, which can still be on its way
        if #atoms == 0 and not over then
          forget()
        end
      end)
    end
  end })
  vim.api.nvim_create_autocmd('CmdAtom', { group = group, callback = function(event)
    atoms[#atoms + 1] = event.data
    if #atoms == 1 then
      vim.schedule(function() -- behind the others
        if not over then
          forget()
          record(atoms, typed, after)
        end
      end)
    end
  end })
end

package.loaded['neovim4eclipse.dot_repeat'] = M
