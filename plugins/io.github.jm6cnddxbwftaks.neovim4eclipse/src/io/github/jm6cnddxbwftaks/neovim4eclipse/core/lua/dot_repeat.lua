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
--     (`c:call Pay()<CR>`), a search or a mapping's function, which would then run twice;
--   * not a Visual `c`, `c/word` or `cgn`: their keys are not among the known ones;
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

--- `keys` without the <Esc> that ended the insert, if they are a command that only begins an insert, and the register
--- named in it: '"aciw<Esc>' gives '"aciw', 'a'. Else nil. The keys are as typed without mappings.
local function known_entry(keys)
  local entry = keys:match('^(.*)\27$')
  if not entry then
    return nil
  end
  -- Not the clipboard's registers, + and *: the hidden buffer's text would be in the clipboard for a moment.
  local register, command = entry:match('^"([%w_%-"])(.*)$')
  command = (command or entry):gsub('^%d+', '')
  if command:match('^[iIaAoOsSC]$') or command:match('^g[iI]$') then
    return entry, register
  end
  local motion = command:match('^c%d*(.+)$')
  if motion and (motion:match('^[cwWeEbBhljkGHLM0^$%%{}()+_|-]$') or motion:match('^g[geE0^$mM_jk]$')
      or motion:match('^[ia][%w"\'`()%[%]{}<>]$')
      or motion:match('^[fFtT][^\128-\255%c]$') or motion:match('^[fFtT][\194-\244][\128-\191]+$')) then
    return entry, register
  end
  return nil
end

--- Texts to run the command on, until one lets it begin its insert: `ci(` needs a pair of parentheses, `cfx` an `x`
--- behind the cursor, `c10j` ten lines. The cursor goes to the middle.
local function samples(entry)
  local char = entry:match('[fFtT]([^\128-\255])$') or entry:match('[fFtT]([\194-\244][\128-\191]+)$') or 'x'
  local wide, tall = ('x '):rep(200), {}
  for i = 1, 41 do
    tall[i] = wide
  end
  return { { '' }, { char:rep(9) .. ' ' .. char:rep(9) }, { '"x"' }, { "'x'" }, { '`x`' }, { '(x)' }, { '[x]' },
    { '{x}' }, { '<x>' }, { '<a>x</a>' }, tall }
end

--- Runs `entry`, `typed`, <Esc> in the hidden buffer, which has the lines `sample`. Mappings and abbreviations do not
--- count (`normal!`).
local function run(sample, entry, typed)
  vim.api.nvim_buf_set_lines(0, 0, -1, false, sample)
  vim.api.nvim_win_set_cursor(0, { math.ceil(#sample / 2), math.floor(#sample[1] / 2) })
  pcall(vim.cmd, { cmd = 'normal', bang = true, args = { entry .. typed .. '\27' } })
end

-- Typed in place of the text, to see where it would go; <Cmd> runs in any mode and types nothing.
local ASK_MODE = vim.keycode("<Cmd>lua package.loaded['neovim4eclipse.dot_repeat'].mode = vim.fn.mode()<CR>")

--- Fills the redo buffer: runs `entry` with `typed` where it begins an insert. A command that fails ends there, and
--- the text after it would run as commands ("dd" typed), so it is tried without the text first.
local function type_again(entry, typed)
  for _, sample in ipairs(samples(entry)) do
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
--- sends a `c`'s text there), and the registers a `c` writes and the character `;` looks for are put back.
local function untraced(register, f)
  local clipboard, registers = vim.o.clipboard, {}
  local char = vim.fn.getcharsearch()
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
  vim.o.clipboard = clipboard
  if not ok then
    error(problem, 0)
  end
end

--- Runs `f` with no autocommand hearing of it, and no message ("5 fewer lines" of a `c5j`). (:noautocmd, not 'eventignore' set and put back: that is an
--- OptionSet itself.)
local function unheard(f)
  M.job = f
  vim.api.nvim_cmd({ cmd = 'lua', args = { "package.loaded['neovim4eclipse.dot_repeat'].job()" },
    mods = { noautocmd = true, silent = true } }, {})
end

--- `atoms`: the commands that are over since the insert's end, its own first. `after`: the buffer and its
--- `b:changedtick` as the insert's handlers were done.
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
  local entry, register = known_entry(insert.keys or '')
  if entry then
    unheard(function()
      untraced(register, function() type_again(entry, typed) end)
    end)
  end
end

--- An insert is ending whose text Neovim never saw as keys: `typed`, as `normal!` types it. To be called in
--- InsertLeavePre. The command is not over yet; its CmdAtom comes later, with those of the commands a mapping runs
--- behind it, all at once.
function M.expect(typed)
  local atoms, over = {}, false
  local after = { buf = vim.api.nvim_get_current_buf() }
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
