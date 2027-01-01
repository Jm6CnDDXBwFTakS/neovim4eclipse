-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.SETUP, the session's first script, and IDE_KEYS after it: the keys only the IDE can
-- carry out (eclipse_action; the table is core/IdeKeys, IdeKeysTest),
-- the yank hook (eclipse_yank) and Eclipse as Neovim's clipboard provider (eclipse_clipboard_copy,
-- the eclipse_clipboard_paste request). What Eclipse does with them is NotificationBridgeTest and
-- ClipboardRegistersTest; paste round trips through the session stay in ClipboardIntegrationTest.

local t = ...

t.test('gd, Ctrl-], K, gt and gT go to the IDE, with the count typed before them', function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'a', 'b' })
  t.type('gt')
  t.type('3gT')
  t.type('gd')
  t.type('<C-]>')
  t.type('K')
  t.eq({ { 'next_tab', 0 }, { 'previous_tab', 3 }, { 'definition', 0 }, { 'definition', 0 }, { 'hover', 0 } },
    t.sent('eclipse_action'))
  t.type('ggjdd') -- the g prefix still works for Neovim's own commands
  t.eq({ 'a' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
end)

t.test("Neovim's language keys grn, gra, grr, gri, grt and gO go to the IDE; gra in visual mode too", function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one two' })
  for _, key in ipairs({ 'grn', 'gra', 'grr', 'gri', 'grt', 'gO' }) do
    t.type(key)
  end
  t.eq({ { 'rename', 0 }, { 'quick_fix', 0 }, { 'references', 0 }, { 'implementation', 0 },
    { 'type_definition', 0 }, { 'outline', 0 } }, t.sent('eclipse_action'))
  t.forget()
  local mode = t.during('0vegra', function() return vim.api.nvim_get_mode().mode end)
  t.eq({ { 'quick_fix', 0 } }, t.sent('eclipse_action'), 'visual gra')
  t.eq('v', mode, 'the selection stays, for Quick Assist to work on')
  t.eq('Eclipse: Quick Fix', vim.fn.maparg('gra', 'x', false, true).desc)
  t.ok(not vim.fn.maparg('grx', 'n', false, true).desc:find('Eclipse', 1, true),
    "grx (a code lens) has no Eclipse counterpart and stays Neovim's")
end)

t.test('g:neovim4eclipse_ide_keys = 0 or v:false leaves those keys to Neovim', function()
  for _, off in ipairs({ 0, false }) do
    vim.g.neovim4eclipse_ide_keys = off
    t.setup()
    t.eq('', vim.fn.maparg('gd', 'n'), 'gd is not mapped with ' .. vim.inspect(off))
    t.ok(not (vim.fn.maparg('grn', 'n', false, true).desc or ''):find('Eclipse', 1, true),
      "grn is Neovim's own (its language server key)")
    t.type('gt') -- Neovim's own gt: one tab page, nothing happens
    t.eq({}, t.sent('eclipse_action'))
  end
end)

t.test('ZZ and ZQ close the editor even with the IDE keys off; fZ is Neovim\'s', function()
  vim.g.neovim4eclipse_ide_keys = 0
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'aZb' })
  t.type('0fZx')
  t.eq({ 'ab' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'fZ found the Z, x deleted it')
  t.eq({}, t.sent('eclipse_action'), 'fZ is no file command')
  t.run('HOST_COMMANDS', t.host_rules)
  t.type('ZZ')
  t.type('ZQ')
  t.eq({ { 'xit', false, {} }, { 'quit', true, {} } }, t.commands(), ':x and :q!, with the buffer they ran in')
  t.eq(vim.api.nvim_get_current_buf(), t.sent('eclipse_command')[1][5])
end)

-- ZR (Neovim 0.13) and :restart would quit the embedded Neovim and start one no editor follows:
-- both reach Eclipse as `restart` (HostCommand.Kind.RESTART, Neovim > Restart Neovim...), and Neovim
-- itself goes on, whatever follows on the line.
t.test('ZR and :restart reach Eclipse as its Restart Neovim, and Neovim does not quit', function()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  local left = false
  vim.api.nvim_create_autocmd('VimLeavePre', { callback = function() left = true end })
  t.type('ZR')
  t.type(':restart<CR>')
  t.type(':restart! +qall<CR>')
  t.eq({ { 'restart', false, {} }, { 'restart', false, {} }, { 'restart', true, { '+qall' } } }, t.commands())
  t.eq(false, left, 'Neovim did not begin to quit')
end)

-- ZZ in a document is Neovim's :x, then Eclipse's :q (HOST_COMMANDS' write_quit): a write Eclipse
-- refuses keeps the editor, and its reason is shown as an error (raised from the key's callback
-- it would show no text).
t.test('ZZ whose write fails keeps the editor and shows why', function()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  t.answer('eclipse_write', function()
    return { "E212: Can't open file for writing: no such file or directory (:w ++p creates it)", '' }
  end)
  local buf = t.document('new.txt', { 'typed' })
  vim.bo[buf].modified = true
  vim.v.errmsg = ''
  pcall(t.type, 'ZZ')
  t.eq({}, t.commands(), 'no quit')
  t.ok(vim.v.errmsg:find('E212', 1, true), 'the reason: ' .. vim.v.errmsg)
end)

t.test('a yank goes to Eclipse once: "+y through the provider, other yanks through the hook', function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one', 'two' })
  t.type('"+yy')
  -- Neovim gives the provider a linewise copy with an empty last item: the final line break.
  t.eq({ { '+', { 'one', '' }, 'V' } }, t.sent('eclipse_clipboard_copy'))
  t.eq({}, t.sent('eclipse_yank'), 'the hook stands down for "+ and "*: a second write would race')
  t.type('jyy')
  t.eq({ { { 'two' }, 'V' } }, t.sent('eclipse_yank'))
  t.type('"*yl')
  t.eq({ '*', { 't' }, 'v' }, t.sent('eclipse_clipboard_copy')[2])
end)

t.test('with clipboard=unnamedplus the provider is the only writer', function()
  t.setup()
  vim.o.clipboard = 'unnamedplus'
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abc' })
  t.type('yy')
  t.eq({ { '+', { 'abc', '' }, 'V' } }, t.sent('eclipse_clipboard_copy'))
  t.eq({}, t.sent('eclipse_yank'))
end)

t.test('"+p asks Eclipse for the text and pastes it with its kind', function()
  t.setup()
  t.answer('eclipse_clipboard_paste', function(reg)
    return reg == '+' and { { 'from', 'elsewhere' }, 'V' } or { { '' }, 'v' }
  end)
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abc' })
  t.type('"+p')
  t.eq({ 'abc', 'from', 'elsewhere' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
end)

t.test('a user\'s own g:clipboard is kept: Eclipse is no provider then', function()
  -- One in memory. Never Neovim's "use the built-in tools" (false): "+yy would then replace what the
  -- developer copied (CONTRIBUTING.md, "The clipboard in tests").
  local copied = {}
  local function copy(lines) copied[#copied + 1] = lines end
  local function paste() return { '' } end
  vim.g.clipboard = { name = 'mine', copy = { ['+'] = copy, ['*'] = copy }, paste = { ['+'] = paste, ['*'] = paste } }
  t.setup()
  t.eq('mine', vim.g.clipboard.name)
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abc' })
  t.type('"+yy')
  t.eq({ { 'abc', '' } }, copied, 'the user\'s provider gets the yank')
  t.eq({}, t.sent('eclipse_clipboard_copy'))
end)

t.test('the user\'s config sees g:neovim4eclipse before the setup sets the channel', function()
  -- The harness starts Neovim as the plug-in does, with --cmd "let g:neovim4eclipse=1".
  t.eq(1, vim.g.neovim4eclipse)
  t.eq(nil, vim.g.neovim4eclipse_channel, 'set only by the setup, after init.lua')
  t.setup()
  t.eq(t.channel, vim.g.neovim4eclipse_channel)
end)

t.test('Ctrl-O and Ctrl-I are Neovim\'s while its jump history goes on, then Eclipse\'s Back and Forward', function()
  t.setup()
  vim.cmd('clearjumps')
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'a', 'b', 'c' })
  t.type('gg')
  vim.cmd('clearjumps')
  t.type('<C-o>') -- no older jump: an editor switch made in Eclipse is in Eclipse's history only
  t.eq({ { 'history_back', 0, 1 } }, t.sent('eclipse_action'), 'with the id of its Back step')
  t.forget()
  t.type('G<C-o>') -- G is a jump: Neovim's own Ctrl-O goes back to line 1
  t.eq(1, vim.fn.line('.'))
  t.eq({}, t.sent('eclipse_action'))
  t.type('<C-i>') -- and Ctrl-I forward again, to line 3
  t.eq(3, vim.fn.line('.'))
  t.eq({}, t.sent('eclipse_action'))
  t.type('2<C-i>') -- nothing newer: Forward, with the count (no step: G forgot the Back)
  t.eq({ { 'history_forward', 2, 0 } }, t.sent('eclipse_action'))
  t.eq(3, vim.fn.line('.'))
end)

t.test('a Ctrl-O mapped in init.lua is left alone', function()
  vim.keymap.set('n', '<C-o>', '<Nop>')
  t.setup()
  t.eq('<Nop>', vim.fn.maparg('<C-o>', 'n'))
  t.eq(true, vim.fn.maparg('<C-i>', 'n') ~= '', 'Ctrl-I, not mapped by the user, still falls back')
end)

t.test('the IDE keys switch does not cover Ctrl-O and Ctrl-I: they still fall back', function()
  vim.g.neovim4eclipse_ide_keys = 0
  t.setup()
  vim.cmd('clearjumps')
  t.type('<C-o><C-i>')
  t.eq({ { 'history_back', 0, 1 }, { 'history_forward', 0, 1 } }, t.sent('eclipse_action'))
end)

t.test('a count larger than the jump history does nothing, as in Neovim', function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '1', '2', '3', '4', '5', '6', '7', '8', '9' })
  vim.cmd('clearjumps')
  t.type('3G6G9G')
  t.forget()
  t.type('5<C-o>')
  t.eq(9, vim.fn.line('.'))
  t.eq({}, t.sent('eclipse_action'), 'some older jump exists: Neovim\'s key, which does nothing')
end)

-- The trail of Ctrl-O steps (SETUP): Ctrl-I undoes the newest first. Here Back lands nowhere (no
-- Eclipse), so the window still has its newer jumps when Ctrl-I comes; without the trail, Ctrl-I
-- would take them first, before undoing the Back.
local function lines_and_jumps()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '1', '2', '3', '4', '5', '6' })
  t.type('gg')
  vim.cmd('clearjumps')
  t.type('3G6G')
  t.forget()
end

local function trail()
  return package.loaded['neovim4eclipse.history'].trail()
end

t.test('Ctrl-I undoes a Back before the jumps Ctrl-O made before it', function()
  lines_and_jumps()
  t.type('<C-o><C-o>')
  t.eq(1, vim.fn.line('.'))
  t.type('<C-o>') -- no older jump: Back step 1
  t.eq({ { 'history_back', 0, 1 } }, t.sent('eclipse_action'))
  t.forget()
  t.type('<C-i>')
  t.eq({ { 'history_forward', 0, 1 } }, t.sent('eclipse_action'), 'the Back first, by its id')
  t.eq(1, vim.fn.line('.'))
  t.forget()
  t.type('<C-i><C-i>')
  t.eq(6, vim.fn.line('.'), 'then the two jumps')
  t.eq({}, t.sent('eclipse_action'))
end)

t.test('a count is that many steps, each Back step with its own id', function()
  lines_and_jumps()
  t.type('2<C-o>')
  t.eq(1, vim.fn.line('.'))
  t.type('3<C-o>')
  t.eq({ { 'history_back', 3, 1 } }, t.sent('eclipse_action'), 'steps 1, 2 and 3')
  t.eq({ { 'jump', 2, vim.api.nvim_get_current_win() }, { 'back', 1 }, { 'back', 2 }, { 'back', 3 } }, trail())
  t.forget()
  t.type('2<C-i>')
  t.eq({ { 'history_forward', 2, 2 } }, t.sent('eclipse_action'), 'undo steps 3 and 2')
  t.forget()
  t.type('<C-i>')
  t.eq({ { 'history_forward', 0, 1 } }, t.sent('eclipse_action'))
  t.type('<C-i>')
  t.eq(3, vim.fn.line('.'), 'one of the two jump steps')
end)

t.test('a count past the newest run of one kind does nothing', function()
  lines_and_jumps()
  t.type('<C-o><C-o><C-o>') -- two jumps, a Back
  t.forget()
  t.type('2<C-i>')
  t.eq({}, t.sent('eclipse_action'), 'one Back, then jumps: no Forward')
  t.eq(1, vim.fn.line('.'), 'and no jump')
  t.type('<C-i>3<C-i>')
  t.eq(1, vim.fn.line('.'), 'two jumps in the run, not three')
  t.type('2<C-i>')
  t.eq(6, vim.fn.line('.'))
end)

t.test('a key typed between forgets the trail', function()
  lines_and_jumps()
  t.type('<C-o><C-o><C-o>')
  t.forget()
  t.type('l<C-i>')
  t.eq({}, t.sent('eclipse_action'), 'Neovim\'s own Ctrl-I: the window has a newer jump')
  t.eq(3, vim.fn.line('.'))
end)

t.test('Back steps Eclipse could not take leave the trail by their ids', function()
  lines_and_jumps()
  t.type('<C-o><C-o><C-o><C-o><C-o>') -- at once, as a key held down sends them: two jumps, steps 1-3
  t.run('HISTORY_NOWHERE', '2', '2') -- what Eclipse reports at the start of its history: 2 and 3
  t.eq({ { 'jump', 2, vim.api.nvim_get_current_win() }, { 'back', 1 } }, trail())
  t.forget()
  t.type('<C-i>')
  t.eq({ { 'history_forward', 0, 1 } }, t.sent('eclipse_action'))
  t.run('HISTORY_NOWHERE', '1', '1') -- late, after Ctrl-I took step 1: nothing else goes
  t.eq({ { 'jump', 2, vim.api.nvim_get_current_win() } }, trail())
end)

t.test('Eclipse\'s forget, after an editor switch of the user\'s, clears the trail', function()
  lines_and_jumps()
  t.type('<C-o><C-o><C-o>')
  t.run('HISTORY_FORGET')
  t.eq({}, trail())
  t.forget()
  t.type('<C-i>')
  t.eq({}, t.sent('eclipse_action'), 'Neovim\'s own Ctrl-I: the window has a newer jump')
  t.eq(3, vim.fn.line('.'))
end)

t.test('a jump step whose window is no longer current forgets the trail', function()
  lines_and_jumps()
  t.type('<C-o>')
  vim.cmd('new | clearjumps') -- another window, as after an editor switch in Eclipse
  t.forget()
  t.type('<C-i>')
  t.eq({ { 'history_forward', 0, 0 } }, t.sent('eclipse_action'), 'the new window has no jumps: Forward')
  t.eq({}, trail())
end)

t.test('BufEnter says whether the move is in the jump history', function()
  t.setup()
  local a = vim.api.nvim_get_current_buf()
  local b = vim.api.nvim_create_buf(true, false)
  local c = vim.api.nvim_create_buf(true, false)
  vim.cmd('clearjumps')
  t.forget()
  vim.cmd('buffer ' .. b)
  vim.cmd('keepjumps buffer ' .. c)
  local win = vim.api.nvim_get_current_win()
  t.eq({ { b, win, true, '', false, false }, { c, win, false, '', false, false } }, t.sent('eclipse_buf_enter'), ':b is a jump, :keepjumps b not')
  t.eq(true, a > 0)
end)

-- harpoon's jump: bufload() on a file no window shows, then nvim_set_current_buf(). Neovim loads
-- the buffer in its hidden autocommand window, whose BufEnter Eclipse would answer by sending
-- Neovim back, after the jump. Only the jump's own BufEnter, in the editor's window, is reported.
t.test('a BufEnter in Neovim\'s autocommand window (bufload, nvim_buf_call) is not reported', function()
  t.setup()
  local file = vim.fn.tempname()
  vim.fn.writefile({ 'one' }, file)
  local win = vim.api.nvim_get_current_win()
  t.forget()
  local buf = vim.fn.bufadd(file)
  vim.fn.bufload(buf)
  vim.api.nvim_buf_call(vim.api.nvim_create_buf(true, false), function() vim.cmd('doautocmd BufEnter') end)
  t.eq({}, t.sent('eclipse_buf_enter'), 'nothing from the autocommand window')
  vim.api.nvim_set_current_buf(buf)
  local reported = t.sent('eclipse_buf_enter')
  t.eq(1, #reported, 'one BufEnter: the jump\'s')
  t.eq({ buf, win }, { reported[1][1], reported[1][2] }, 'the jump, in the editor\'s window')
end)

-- File-by-file security review of 0.2.1: Neovim 0.12.6's R Markdown syntax ran a crafted chunk
-- header's backticks in a shell (Vim advisory GHSA-x2w5-pj55-7hpc), so SETUP turned the chunk
-- language guessing off. Neovim 0.12.7 has the fix, and so has every Neovim the plug-in runs since (its
-- syntax/rmd.vim keeps only the word characters of a chunk's language), so SETUP leaves the
-- setting to Neovim, and this checks the pinned Neovim itself, guessing on: a later pin that lost
-- the fix fails here.
t.test('an Rmd file with a crafted chunk header runs nothing, with the chunk guessing on', function()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  local mark = dir .. '/MARK'
  local file = dir .. '/t.Rmd'
  -- {r, an overlong NUL (C0 80) the old syntax file's pattern took as the end, then backticks
  vim.fn.writefile({ '```{r' .. string.char(0xC0, 0x80) .. '`touch ' .. mark .. '`}', 'x', '```' }, file)
  t.setup()
  t.eq(nil, vim.g.rmd_dynamic_fenced_languages, 'SETUP leaves the setting to Neovim')
  vim.cmd('syntax on')
  vim.cmd.edit(vim.fn.fnameescape(file))
  t.eq('rmd', vim.bo.filetype)
  t.eq(true, vim.g.rmd_dynamic_fenced_languages, 'the syntax file guessed the chunk languages')
  t.eq(0, vim.fn.filereadable(mark), 'the backticks did not run')
end)

t.test('Lua modules are not loaded from the working folder (a project\'s)', function()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.fn.writefile({ 'vim.g.loaded_from_folder = true', 'return {}' }, dir .. '/n4e_probe_module.lua')
  vim.fn.chdir(dir)
  t.setup()
  t.ok(not package.path:find('^%./') and not package.path:find(';%./'), 'no ./ in package.path')
  t.ok(not package.cpath:find('^%./') and not package.cpath:find(';%./'), 'no ./ in package.cpath')
  t.eq(false, (pcall(require, 'n4e_probe_module')))
  t.eq(nil, vim.g.loaded_from_folder)
end)

-- A plug-in's preview float on the open file (snacks.nvim's picker): nvim_win_set_buf on a window
-- Neovim does not enter fires BufEnter, which SETUP reports with that window, current only for the
-- moment of the call. STAYS_AFTER_ENTER, asked once the call is over (as Eclipse does before sending
-- Neovim back), says Neovim is in another window, a plug-in's float: it stays there. For the window
-- named itself, a plain window, or a hidden float, it says no, and Neovim goes back as before.
t.test('a BufEnter in a preview float leaves Neovim in the plug-in\'s float it is in', function()
  t.setup()
  local doc = vim.api.nvim_get_current_buf()
  local home = t.run('WINDOWS', tostring(doc)) -- WINDOWS' focused_float, which the script asks
  local input = vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), true,
    { relative = 'editor', row = 1, col = 1, width = 20, height = 1 })
  local preview = vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), false,
    { relative = 'editor', row = 3, col = 1, width = 20, height = 3 })
  t.forget()
  vim.api.nvim_win_set_buf(preview, doc)
  local reported = t.sent('eclipse_buf_enter')
  t.eq(1, #reported)
  t.eq({ doc, preview }, { reported[1][1], reported[1][2] }, 'the enter names the preview float')
  t.eq(input, vim.api.nvim_get_current_win(), 'Neovim stays in the input')
  t.eq(true, t.run('STAYS_AFTER_ENTER', tostring(preview)), 'in another float: it stays')
  t.eq(false, t.run('STAYS_AFTER_ENTER', tostring(input)), 'in the window named: it goes back')
  vim.api.nvim_win_set_config(input, { hide = true })
  t.eq(false, t.run('STAYS_AFTER_ENTER', tostring(preview)), 'a hidden float: it goes back')
  vim.api.nvim_set_current_win(home)
  t.eq(false, t.run('STAYS_AFTER_ENTER', tostring(preview)), 'a plain window: it goes back')
end)

-- The command-line window is a split Neovim enters. Its BufEnter comes before CmdwinEnter marks it
-- as that window, so SETUP reports it as any window's; once q: is over, Neovim knows it, and
-- STAYS_AFTER_ENTER keeps Neovim there instead of sending it back to the editor's window.
t.test('q: is reported as any window, and Neovim stays in the command-line window', function()
  t.setup()
  local doc = vim.api.nvim_get_current_buf()
  local home = t.run('WINDOWS', tostring(doc))
  t.forget()
  t.type('q:')
  local cmdwin = vim.api.nvim_get_current_win()
  t.eq('command', vim.fn.win_gettype(cmdwin))
  local reported = t.sent('eclipse_buf_enter')
  t.eq(cmdwin, reported[#reported][2], 'its BufEnter named the new window')
  t.eq(true, t.run('STAYS_AFTER_ENTER', tostring(cmdwin)), 'in the command-line window: it stays')
  vim.cmd('quit')
  t.eq(home, vim.api.nvim_get_current_win())
  t.eq(false, t.run('STAYS_AFTER_ENTER', tostring(cmdwin)), 'back in the editor: it goes back')
end)

-- Neovim deletes the command-line window's buffer as it closes, and where no other buffer is listed
-- (a help page's editor) that left an empty window instead of closing it. SETUP's CmdwinLeave closes
-- the windows showing that buffer first.
t.test('Enter in q: leaves no window behind where no other buffer is listed', function()
  t.setup()
  local editor = vim.api.nvim_get_current_win()
  vim.bo.buflisted = false
  vim.g.from_cmdwin = nil
  t.type('q:')
  t.eq('command', vim.fn.win_gettype())
  vim.api.nvim_buf_set_lines(0, -2, -1, false, { 'let g:from_cmdwin = 1' })
  t.type('<CR>')
  t.eq(1, vim.g.from_cmdwin, 'the line ran')
  t.eq(editor, vim.api.nvim_get_current_win())
  local plain = vim.tbl_filter(function(w) return vim.api.nvim_win_get_config(w).relative == '' end,
    vim.api.nvim_tabpage_list_wins(0))
  t.eq({ editor }, plain, 'no empty window left')
end)

-- Eclipse closes the command-line window (a click elsewhere) by its type, wherever Neovim's cursor
-- is: Neovim 0.13 lets Ctrl-W leave it for the editor's window. With none open, nothing happens.
t.test('the command-line window is closed by its type, from any window', function()
  t.setup()
  local editor = vim.api.nvim_get_current_win()
  t.type('q:')
  local cmdwin = vim.api.nvim_get_current_win()
  t.eq('command', vim.fn.win_gettype(cmdwin))
  vim.api.nvim_set_current_win(editor)
  package.loaded['neovim4eclipse.cmdwin'].close()
  t.eq(false, vim.api.nvim_win_is_valid(cmdwin), 'closed though the cursor was in the editor')
  t.eq(editor, vim.api.nvim_get_current_win())
  package.loaded['neovim4eclipse.cmdwin'].close()
  t.eq({ editor }, vim.tbl_filter(function(w) return vim.api.nvim_win_get_config(w).relative == '' end,
    vim.api.nvim_tabpage_list_wins(0)), 'none open: nothing closed')
end)

-- ModeChanged does not fire for a mode changed inside another autocommand that is not ++nested:
-- here a plug-in's `:normal! v` in a User event leaves Neovim in Visual mode, unreported. SETUP
-- reports the mode again at SafeState, as Neovim is about to wait for a key, and also when it is
-- the mode it reported last: an nvim_get_mode answer of Eclipse's may have caught a passing mode in
-- between (core/StateSync, "A report beats an answer").
t.test('the mode is reported at SafeState, also one no ModeChanged told', function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abc def' })
  vim.api.nvim_create_autocmd('User', { pattern = 'N4eVisual', once = true, callback = function()
    vim.cmd('normal! v')
  end })
  t.forget()
  vim.api.nvim_exec_autocmds('User', { pattern = 'N4eVisual' })
  t.eq('v', vim.api.nvim_get_mode().mode)
  t.eq({}, t.sent('eclipse_mode'), 'no ModeChanged heard it')
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.eq({ { 'v', false } }, t.sent('eclipse_mode'), 'SafeState does')
  t.forget()
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.eq({ { 'v', false } }, t.sent('eclipse_mode'), 'the same mode again')
end)

--- The modes reported since the last t.forget(). (SafeState is fired by hand below: Neovim fires none
--- while keys a test fed are left.)
local function modes_told()
  return vim.tbl_map(function(report) return report[1] end, t.sent('eclipse_mode'))
end

--- How many inserts were said to be ending since the last t.forget().
local function endings_told()
  return #t.sent('eclipse_insert_ending')
end

-- `:normal` in an insert passes through other modes, and Neovim comes back with no ModeChanged of
-- its own. The last commands are inserts inside the insert; `cw` changes the mode to n and i again.
t.test("the modes a plug-in's :normal passes through in an insert are not told", function()
  t.setup()
  for _, command in ipairs({ 'l', 'zz', 'viwy', 'dw', 'ix', 'cwx', 'Rx', 'ix' .. vim.keycode('<C-o>') .. 'l' }) do
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abc def' })
    t.during('i', function()
      t.forget()
      vim.cmd('normal! ' .. command)
      t.eq('i', vim.api.nvim_get_mode().mode)
      t.eq({}, modes_told(), command)
      t.eq(0, endings_told(), command)
      vim.api.nvim_exec_autocmds('SafeState', {})
      t.eq({ 'i' }, modes_told(), command)
    end)
  end
end)

t.test('the end of an insert is told at once, before InsertLeave', function()
  t.setup()
  for keys, left in pairs({ ['<Esc>'] = 'n', ['<C-c>'] = 'n', ['<C-o>l'] = 'niI' }) do
    local at_leave
    vim.api.nvim_create_autocmd({ 'InsertLeave', 'CursorMoved' }, { once = true, callback = function()
      at_leave = at_leave or modes_told()
    end })
    t.forget()
    t.type('iab' .. keys)
    t.eq({ 'i', left }, vim.list_slice(modes_told(), 1, 2), keys)
    if keys ~= '<C-c>' then -- it fires no InsertLeave
      t.eq({ 'i', left }, at_leave, keys)
    end
    t.eq({ { false } }, vim.list_slice(t.sent('eclipse_insert_ending'), 1, 1), keys)
  end
end)

-- Neovim's last mode is n by then, so it fires no ModeChanged for the real end; with :noautocmd none
-- told of that n either. An InsertLeave handler that asks for a password must find the end told.
t.test("the end of an insert is told also after a plug-in's :normal in it", function()
  t.setup()
  local at_leave
  vim.api.nvim_create_autocmd('InsertLeave', { callback = function() at_leave = endings_told() end })
  for _, command in ipairs({ 'normal! zz', 'noautocmd normal! zz' }) do
    at_leave = nil
    t.during('i', function()
      vim.cmd(command)
      vim.api.nvim_exec_autocmds('SafeState', {})
      t.forget()
      vim.cmd.stopinsert()
    end)
    t.eq(1, at_leave, command)
    t.eq(1, endings_told(), command)
  end
end)

t.test('an insert right after another is told as a new one', function()
  t.setup()
  for key, mode in pairs({ A = 'i', R = 'R' }) do
    t.forget()
    t.during('iab<Esc>' .. key, function()
      t.eq({ 'i', 'n', mode }, modes_told())
    end)
  end
end)

-- Eclipse types only once Neovim is at rest in the insert. A macro of ten thousand inserts must not wait for as many
-- answers; and an insert inside the insert (a plug-in's `:normal`) does not end it.
t.test('Eclipse is asked for its text only at the end of an insert in which Neovim waited for a key', function()
  t.setup()
  local ends = {}
  package.loaded['neovim4eclipse.insert_end'] = { hand_over = function(float) ends[#ends + 1] = float end }
  t.type('iab<Esc>')
  t.eq({ {}, 1 }, { ends, endings_told() })
  t.during('i', function()
    vim.api.nvim_exec_autocmds('SafeState', {})
    vim.cmd('normal! ix')
    t.eq({}, ends)
    vim.cmd.stopinsert()
  end)
  t.eq({ { false }, 1 }, { ends, endings_told() })
  t.type('iab<Esc>')
  t.eq({ 1, 2 }, { #ends, endings_told() }, 'the next insert starts over')
end)

-- A prompt does not pass by, as a `:normal` does: its keys are typed while the insert goes on behind it.
t.test('a prompt opened in an insert is told', function()
  t.setup()
  t.during('i', function()
    t.forget()
    vim.schedule(function() vim.g.told_in_prompt = modes_told() vim.api.nvim_input('<Esc>') end)
    vim.fn.input('Name: ')
  end)
  t.eq({ 'c' }, vim.g.told_in_prompt)
end)

-- An insert's begin or end that fired no event ('eventignore') must not leave every later mode unreported.
t.test('SafeState sets a missed begin or end of an insert right', function()
  t.setup()
  vim.o.eventignore = 'InsertLeavePre'
  t.type('iab<Esc>')
  vim.o.eventignore = ''
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.forget()
  t.type('v<Esc>')
  t.eq({ 'v', 'n' }, modes_told())

  vim.o.eventignore = 'InsertLeavePre'
  t.type('iab<Esc>')
  vim.o.eventignore = ''
  t.forget()
  local get_mode = vim.api.nvim_get_mode
  vim.api.nvim_get_mode = function() return { mode = 't', blocking = false } end -- it has no SafeState
  local ok, problem = pcall(vim.api.nvim_exec_autocmds, 'ModeChanged', {})
  vim.api.nvim_get_mode = get_mode
  t.eq(true, ok, problem)
  t.eq({ 't' }, modes_told())

  vim.o.eventignore = 'InsertEnter'
  t.during('i', function()
    vim.o.eventignore = ''
    vim.api.nvim_exec_autocmds('SafeState', {})
    t.forget()
    vim.cmd('normal! zz')
    t.eq({}, modes_told())
  end)
end)

t.test('the search options stay as init.lua set them', function()
  -- As a user's init.lua, which runs before SETUP.
  vim.o.hlsearch = false
  vim.o.ignorecase = false
  vim.o.smartcase = false
  vim.o.wrapscan = false
  vim.o.incsearch = false
  t.setup()
  t.eq({ false, false, false, false, false },
    { vim.o.hlsearch, vim.o.ignorecase, vim.o.smartcase, vim.o.wrapscan, vim.o.incsearch })
end)

-- Neovim 0.13's multiple cursors are cleared as an insert begins (setup.lua, before the
-- CursorMoved report): Eclipse types an insert at one caret, so an insert Neovim repeated at
-- the other cursors would leave the two copies of the text different.
t.test('an insert begun with multicursors clears them and lands at the main cursor only', function()
  t.setup()
  local ns = vim.api.nvim_create_namespace('nvim.multicursor')
  local function marks()
    return #vim.api.nvim_buf_get_extmarks(0, ns, 0, -1, {})
  end
  for _, case in ipairs({
    { 'ggQjA!<Esc>', { 'alpha', 'beta!', 'gamma' } },
    { 'ggVjQI#<Esc>', { 'alpha', '#beta', 'gamma' } },
    { 'ggQj3A!<Esc>', { 'alpha', 'beta!!!', 'gamma' } },
    { 'ggQjRxy<Esc>', { 'alpha', 'xyta', 'gamma' } },
    { 'ggzqjcwX<Esc>', { 'X', 'beta', 'gamma' } },
  }) do
    vim.api.nvim_buf_set_lines(0, 0, -1, true, { 'alpha', 'beta', 'gamma' })
    vim.api.nvim_buf_clear_namespace(0, ns, 0, -1)
    vim.api.nvim_win_set_cursor(0, { 1, 0 }) -- gg keeps the column ('startofline' is off)
    local keys = case[1]:gsub('<Esc>$', '')
    t.eq(true, t.during(keys, marks) == 0, case[1] .. ': no cursor left while the insert runs')
    t.type('<Esc>')
    t.eq(case[2], vim.api.nvim_buf_get_lines(0, 0, -1, true), case[1])
  end
  -- Normal-mode commands still act at every cursor (MulticursorEndToEndTest: Neovim repeats them
  -- for keys that arrive as input, not for feedkeys); the insert leaves the cursors made after it.
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  t.type('Qj')
  t.eq(1, marks(), 'a cursor made in Normal mode stays')
end)

t.test("'showmode' stays as init.lua has it, on or off", function()
  for _, wanted in ipairs({ true, false }) do
    vim.o.showmode = wanted
    t.setup()
    t.eq(wanted, vim.o.showmode)
  end
end)
