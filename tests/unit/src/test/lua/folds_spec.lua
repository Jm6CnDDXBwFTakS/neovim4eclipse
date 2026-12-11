-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Eclipse's folds mirrored into Neovim (docs/design/FOLDING.md): LuaScripts.FOLDS (the module and
-- the opt-out), SET_FOLDS (Eclipse's regions become manual folds, with the list's number),
-- REOPEN_FOLDS (a collapse Eclipse ignored, undone in Neovim) and the snapshot's fold elements
-- (which folds are closed, and the number of the list they index into). Which regions Eclipse sends and how Neovim's answer becomes "collapse
-- these, expand those" is FoldRegionsTest; keys through the session, NeovimSessionIntegrationTest.

local t = ...

-- The snapshot's fold element, by position (see the STATE_SNAPSHOT comment).
local FOLDS, FOLDS_LIST = 13, 16

local function lines(n)
  local list = {}
  for i = 1, n do
    list[i] = 'line ' .. i
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, list)
  return vim.api.nvim_get_current_buf()
end

local lists_sent = 0

--- Runs SET_FOLDS for the current buffer with { first, last, collapsed, was } folds (`was`, which
--- may be left out, is the fold's index in the list before, whose state Neovim keeps), numbered as
--- editor/FoldMirror numbers its lists (each list a new number; the list before is the one sent
--- last unless `previous` says otherwise). Returns the number, and what SET_FOLDS returned ('set',
--- 'kept' or nothing).
-- An empty list is an editor that cannot fold, as Eclipse sends it; `folding` true sends an empty
-- one for an editor that folds and has no fold yet.
local function set_folds(folds, previous, folding)
  local before = previous or lists_sent
  lists_sent = lists_sent + 1
  if folding == nil then
    folding = #folds > 0
  end
  local args = { tostring(vim.api.nvim_get_current_buf()), tostring(lists_sent), tostring(before),
    folding and '1' or '0' }
  for _, f in ipairs(folds) do
    vim.list_extend(args, { tostring(f[1]), tostring(f[2]), f[3] and '1' or '0', tostring(f[4] or -1) })
  end
  return lists_sent, t.run('SET_FOLDS', args)
end

--- The closed folds Neovim shows, outermost only, as 'first-last' strings.
local function shown_closed()
  local found, line = {}, 1
  while line <= vim.fn.line('$') do
    if vim.fn.foldclosed(line) == line then
      found[#found + 1] = line .. '-' .. vim.fn.foldclosedend(line)
      line = vim.fn.foldclosedend(line) + 1
    else
      line = line + 1
    end
  end
  return found
end

local function snapshot_folds()
  return t.run('STATE_SNAPSHOT', '0', '1')[FOLDS]
end

--- The snapshot's number of the fold list its folds index into.
local function snapshot_list()
  return t.run('STATE_SNAPSHOT', '0', '1')[FOLDS_LIST]
end

local function enabled()
  return t.run('FOLDS')
end

-- ---- the opt-out ----

t.test('folding is on unless the config says 0 or false', function()
  t.eq(true, enabled(), 'not set')
  vim.g.neovim4eclipse_folds = 0
  t.eq(false, enabled(), '0')
  vim.g.neovim4eclipse_folds = false
  t.eq(false, enabled(), 'false')
  vim.cmd('let g:neovim4eclipse_folds = v:false')
  t.eq(false, enabled(), 'v:false')
  vim.g.neovim4eclipse_folds = 1
  t.eq(true, enabled(), '1')
end)

t.test('with folding off there is no module, and the snapshot reports no folds', function()
  vim.g.neovim4eclipse_folds = 0
  enabled()
  t.eq(nil, package.loaded['neovim4eclipse.folds'])
  lines(10)
  set_folds({ { 2, 5, true } }) -- not sent by the session then; harmless if it were
  t.eq({}, shown_closed())
  t.eq({}, snapshot_folds())
end)

-- ---- SET_FOLDS ----

t.test('nested folds and folds sharing a first line get the right levels', function()
  enabled()
  lines(20)
  -- A class 1-20, a method 3-8 with its Javadoc 3-5, a method 10-15 (FoldRegions' order).
  set_folds({ { 1, 20, false }, { 3, 8, false }, { 3, 5, false }, { 10, 15, false } })
  local levels = {}
  for line = 1, 16 do
    levels[#levels + 1] = vim.fn.foldlevel(line)
  end
  t.eq({ 1, 1, 3, 3, 3, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1 }, levels)
  t.eq({}, shown_closed(), 'all open')
  t.eq('manual', vim.wo.foldmethod)
  t.eq(0, vim.wo.foldminlines)
end)

t.test('exactly the collapsed folds are closed, inner and outer', function()
  enabled()
  lines(20)
  set_folds({ { 1, 20, false }, { 3, 8, true }, { 10, 15, true } })
  t.eq({ '3-8', '10-15' }, shown_closed())
  set_folds({ { 1, 20, true }, { 3, 8, true }, { 10, 15, false } })
  t.eq({ '1-20' }, shown_closed())
  vim.cmd('1foldopen')
  t.eq({ '3-8' }, shown_closed(), 'the inner fold was closed too, the open one stays open')
end)

t.test('a collapsed fold whose first lines are an open fold is closed on its handle line', function()
  enabled()
  lines(20)
  set_folds({ { 1, 20, true }, { 1, 8, false } })
  t.eq({ '1-20' }, shown_closed())
  vim.cmd('1foldopen')
  t.eq({}, shown_closed(), 'the inner fold is open')
end)

t.test('a collapsed fold inside a collapsed fold sharing its first line', function()
  enabled()
  lines(12)
  set_folds({ { 2, 10, true }, { 2, 4, true } })
  t.eq({ '2-10' }, shown_closed())
  vim.cmd('normal! 2Gzo')
  t.eq({ '2-4' }, shown_closed())
end)

t.test('the cursor and the view are kept', function()
  enabled()
  lines(100)
  vim.fn.winrestview({ topline = 40, lnum = 50, col = 2 })
  set_folds({ { 60, 70, true } })
  local view = vim.fn.winsaveview()
  t.eq({ 40, 50, 2 }, { view.topline, view.lnum, view.col })
end)

t.test('folds past the end of the buffer are cut or left out', function()
  enabled()
  lines(10)
  set_folds({ { 2, 30, true }, { 12, 14, true } })
  t.eq({ '2-10' }, shown_closed())
  t.eq({ 0 }, snapshot_folds())
end)

t.test('a resend replaces the folds', function()
  enabled()
  lines(20)
  set_folds({ { 2, 5, true } })
  set_folds({ { 8, 12, true } })
  t.eq({ '8-12' }, shown_closed())
  t.eq(0, vim.fn.foldlevel(3), 'the old fold is gone')
end)

t.test('an editor that cannot fold turns folding off in the window and clears the marks and the flag', function()
  enabled()
  local buf = lines(20)
  set_folds({ { 2, 5, true } })
  t.eq(true, vim.b.neovim4eclipse_folds)
  set_folds({})
  t.eq(false, vim.wo.foldenable)
  t.eq(nil, vim.b.neovim4eclipse_folds)
  t.eq({}, vim.api.nvim_buf_get_extmarks(buf, vim.api.nvim_create_namespace('neovim4eclipse_folds'), 0, -1, {}))
  t.eq({}, snapshot_folds())
end)

t.test('a global foldmethod=indent is replaced in the window only, and an empty list hides it', function()
  enabled()
  vim.o.shiftwidth = 4
  vim.o.foldmethod = 'indent'
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'class A {', '    int x;', '    int y;', '}' })
  set_folds({})
  t.eq({}, shown_closed(), 'nofoldenable: the indent fold hides nothing')
  set_folds({ { 1, 4, false } })
  t.eq('manual', vim.wo.foldmethod)
  t.eq('indent', vim.go.foldmethod, 'the global value is the user\'s')
end)

t.test('a kept fold takes Neovim\'s state from the fold it was in the list before', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, false }, { 10, 15, false } })
  t.type('3Gzc') -- Eclipse has not heard this yet: its report named the list before
  local _, answer = set_folds({ { 1, 20, false, 0 }, { 3, 8, false, 1 }, { 22, 25, true } })
  t.eq({ '3-8', '22-25' }, shown_closed(), 'the method as Neovim had it; the new fold as Eclipse sent it')
  t.eq('kept', answer, 'a kept state differs from Eclipse\'s: Eclipse is told')
  t.eq(true, vim.wo.foldenable, 'folding stays on')
  _, answer = set_folds({ { 1, 20, false, 0 }, { 3, 8, true, 1 }, { 22, 25, true, 2 } })
  t.eq('set', answer, 'kept, as Eclipse has it: nothing to tell')
  set_folds({ { 1, 20, false, 0 }, { 3, 8, false }, { 22, 25, true, 2 } })
  t.eq({ '22-25' }, shown_closed(), 'a fold not kept (Eclipse changed it) takes Eclipse\'s state')
end)

t.test('a kept fold whose lines Eclipse now counts differently keeps its state, by index', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, false } })
  t.type('3Gzc')
  set_folds({ { 1, 20, false, 0 }, { 3, 7, false, 1 } }) -- a reconcile that ends the method a line earlier
  t.eq({ '3-7' }, shown_closed())
end)

t.test('a kept fold whose last line was deleted keeps its state, by index', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, false } })
  t.type('8Gdd') -- Neovim's fold is 3-7 now; its mark still ends at old line 9's start
  t.type('3Gzc')
  local _, answer = set_folds({ { 1, 19, false, 0 }, { 3, 7, false, 1 } })
  t.eq({ '3-7' }, shown_closed(), 'the zc kept')
  t.eq('kept', answer)
end)

t.test('when the buffer has another list than the one before, a kept state is matched by lines', function()
  enabled()
  lines(30)
  local had = set_folds({ { 1, 20, false }, { 3, 8, false } })
  t.type('3Gzc')
  lists_sent = lists_sent + 1 -- list had + 1, which Neovim skipped: its indexes say nothing about list had's marks
  set_folds({ { 3, 8, false, 0 }, { 10, 15, false, 1 } }, had + 1)
  t.eq({ '3-8' }, shown_closed(), 'by lines: 3-8 was closed; index 0 (1-20, open) is not read')
end)

t.test('matched by lines, a kept state is read from Neovim\'s fold, also after its last line was deleted', function()
  enabled()
  lines(30)
  local had = set_folds({ { 1, 20, false }, { 3, 9, false }, { 3, 8, false } })
  t.type('8Gdd') -- folds 1-19, 3-8 and 3-7; the inner mark still ends at 8
  t.type('3Gzc') -- closes the inner one, 3-7
  lists_sent = lists_sent + 1 -- list had + 1, which Neovim skipped: by lines
  set_folds({ { 1, 19, false, 0 }, { 3, 8, false, 1 }, { 3, 7, false, 2 } }, had + 1)
  t.eq({ '3-7' }, shown_closed(), 'the inner fold closed, the outer one (the inner mark\'s old lines) open')
  vim.cmd('3foldopen')
  t.eq({}, shown_closed())
end)

t.test('an unload drops the list: the report names none, and a set keeps nothing', function()
  enabled()
  local file = vim.fn.tempname()
  local text = {}
  for i = 1, 30 do
    text[i] = 'line ' .. i
  end
  vim.fn.writefile(text, file)
  vim.cmd('edit ' .. file)
  set_folds({ { 1, 20, false }, { 3, 8, true } })
  t.eq(lists_sent, snapshot_list())
  vim.cmd('edit!') -- a plug-in's reload: Neovim's folds are gone, the marks moved
  t.eq(-1, snapshot_list(), 'a report now names no list, and Eclipse drops it')
  local _, answer = set_folds({ { 1, 20, false, 0 }, { 3, 8, true, 1 } })
  t.eq({ '3-8' }, shown_closed(), 'Eclipse\'s states, none read from the moved marks')
  t.eq('set', answer)
  vim.cmd('bwipeout! ' .. file)
end)

t.test('during zn a kept state is not reported as differing: Eclipse shows every fold open', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, true } })
  t.type('zn')
  local _, answer = set_folds({ { 1, 20, false, 0 }, { 3, 8, false, 1 } })
  t.eq('set', answer)
  t.type('zi')
  t.eq({ '3-8' }, shown_closed(), 'kept for zi')
end)

t.test('during zn a fold Eclipse sends collapsed is told, shown open, and closed for zi', function()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type('zn')
  -- A fold made with :fold during zn: Eclipse collapsed it, Neovim shows every fold open.
  local _, answer = set_folds({ { 3, 8, false, 0 }, { 10, 12, true } })
  t.eq('kept', answer, 'told: the read that follows expands it in Eclipse')
  t.eq(false, vim.wo.foldenable, 'still zn')
  t.type('zi')
  t.eq({ '10-12' }, shown_closed(), 'closed for zi, as Vim\'s :fold makes it')
end)

t.test('during zn a fold Eclipse collapses (a ruler click) is told, and Neovim keeps it open', function()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type('zn')
  local _, answer = set_folds({ { 3, 8, true, 0 } })
  t.eq('kept', answer, 'told: the read that follows expands it in Eclipse')
  t.type('zi')
  t.eq({}, shown_closed(), 'Neovim kept its own state, open')
end)

t.test('during zn a resend with every fold open tells nothing', function()
  enabled()
  lines(20)
  set_folds({ { 3, 8, true } })
  t.type('zn')
  local _, answer = set_folds({ { 3, 8, false }, { 10, 12, false } })
  t.eq('set', answer)
end)

t.test('a buffer that is not current is left alone', function()
  enabled()
  local other = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_buf_set_lines(other, 0, -1, false, { 'a', 'b', 'c' })
  lines(10)
  t.eq(nil, t.run('SET_FOLDS', { tostring(other), '1', '0', '1', '1', '3', '1', '-1' }), 'skipped: returns nothing')
  t.eq('set', select(2, set_folds({ { 1, 3, false } })), 'set: returns \'set\'')
  t.eq(nil, vim.b[other].neovim4eclipse_folds)
end)

-- ---- REOPEN_FOLDS: a collapse Eclipse ignored ----

--- Runs REOPEN_FOLDS for these indexes, into the list the buffer has unless `list` is given.
local function reopen(ids, buf, list)
  buf = buf or vim.api.nvim_get_current_buf()
  local args = { tostring(buf), tostring(list or vim.b[buf].neovim4eclipse_folds_list or -1) }
  for _, id in ipairs(ids) do
    args[#args + 1] = tostring(id)
  end
  return t.run('REOPEN_FOLDS', args)
end

t.test('only the listed folds open, one level: the folds inside keep their state', function()
  enabled()
  lines(30)
  -- A class 1-20 with methods 3-8 and 10-15 (indexes 0, 1, 2), and a fold 22-25 (index 3).
  set_folds({ { 1, 20, false }, { 3, 8, false }, { 10, 15, false }, { 22, 25, false } })
  t.type('zM')
  t.eq({ '1-20', '22-25' }, shown_closed())
  reopen({ 3 }) -- Eclipse collapsed the class, not 22-25
  t.eq({ '1-20' }, shown_closed(), 'only 22-25 opened')
  reopen({ 0 })
  t.eq({ '3-8', '10-15' }, shown_closed(), 'the class opened one level: zM had closed its methods')
  t.eq({ 1, 2 }, snapshot_folds(), 'and the snapshot read next lists them')
end)

t.test('a fold and one inside it, both listed: one level still', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, true }, { 3, 8, true } })
  reopen({ 0, 1 })
  t.eq({ '3-8' }, shown_closed(), 'the method was hidden when the class was opened: it stays closed')
end)

t.test('a reopen into a list the buffer no longer has does nothing', function()
  enabled()
  lines(30)
  local old = set_folds({ { 1, 20, true }, { 22, 25, true } })
  local new = set_folds({ { 22, 25, true } })
  t.eq(new, snapshot_list(), 'the snapshot names the list its indexes point into')
  reopen({ 1 }, nil, old) -- index 1 was 22-25 in the old list; in the new one it is nothing
  reopen({ 0 }, nil, old) -- index 0 was 1-20; in the new one it is 22-25
  t.eq({ '22-25' }, shown_closed())
  reopen({ 0 }, nil, new)
  t.eq({}, shown_closed())
end)

t.test('the snapshot names no list where no folds were set', function()
  enabled()
  lines(10)
  t.eq(-1, snapshot_list())
  set_folds({ { 2, 5, false } })
  set_folds({})
  t.eq(-1, snapshot_list(), 'folding turned off: no list')
end)

t.test('a reopen in insert mode leaves insert mode alone', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, true }, { 22, 25, false } })
  local modes = {}
  t.during('25Go', function()
    local id = vim.api.nvim_create_autocmd('ModeChanged', {
      callback = function()
        modes[#modes + 1] = vim.v.event.new_mode
      end,
    })
    reopen({ 0 })
    vim.api.nvim_del_autocmd(id)
    t.eq('i', vim.api.nvim_get_mode().mode, 'still inserting')
  end)
  t.eq({}, modes, 'no ModeChanged: the plug-in would take insert mode as ended')
  t.eq({}, shown_closed(), 'the class opened')
end)

t.test('a listed fold that is open, inside a closed fold or unknown is left alone', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, true }, { 3, 8, true }, { 22, 25, false } })
  reopen({ 1, 2, 7 }) -- 3-8 is hidden in the closed class, 22-25 is open, 7 is no fold
  t.eq({ '1-20' }, shown_closed())
  vim.cmd('1foldopen')
  t.eq({ '3-8' }, shown_closed(), 'the method kept its state')
end)

t.test('reopen does nothing during zn, in another buffer, or where no folds were set', function()
  enabled()
  local other = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_buf_set_lines(other, 0, -1, false, { 'a', 'b', 'c' })
  lines(20)
  set_folds({ { 3, 8, true } })
  reopen({ 0 }, other, vim.b.neovim4eclipse_folds_list) -- this buffer's list number, another buffer
  t.eq({ '3-8' }, shown_closed(), 'another buffer named: nothing here changes')
  t.type('zn')
  reopen({ 0 })
  t.type('zi')
  t.eq({ '3-8' }, shown_closed(), 'zi brings back the fold zn hid')
  set_folds({})
  reopen({ 0 }) -- folding off: no error
end)

-- ---- the snapshot's fold element ----

t.test('the snapshot lists the outermost closed folds by their index', function()
  enabled()
  lines(20)
  set_folds({ { 1, 20, false }, { 3, 8, true }, { 10, 15, false } })
  t.eq({ 1 }, snapshot_folds())
  t.type('10Gzc')
  t.eq({ 1, 2 }, snapshot_folds())
  t.type('zM')
  t.eq({ 0 }, snapshot_folds(), 'inside the closed class nothing is listed')
  t.type('zR')
  t.eq({}, snapshot_folds())
end)

-- ---- the redraw trigger: fold changes without a key ----
-- Headless Neovim draws nothing, so the decoration provider never runs here; the specs call its
-- scheduled callback, poll_after_redraw, as it runs after a redraw. The UI test
-- FoldingEndToEndTest covers the redraw itself.

local function after_redraw()
  return package.loaded['neovim4eclipse.folds'].poll_after_redraw()
end

t.test('a fold closed without a key is told to Eclipse once, with no state in the notice', function()
  t.setup()
  enabled()
  local buf = lines(20)
  set_folds({ { 3, 8, false }, { 10, 15, false } })
  snapshot_folds() -- what Eclipse heard last: nothing closed
  t.forget()
  vim.cmd('10foldclose') -- as a plug-in's timer does it
  t.eq(true, after_redraw())
  local told = t.sent('eclipse_folds_changed')
  t.eq(1, #told)
  t.eq(buf, told[1][1])
  local number = told[1][2]
  t.eq(package.loaded['neovim4eclipse.folds'].notices(), number, 'numbered: the snapshot says the last one')
  t.eq(false, after_redraw(), 'the same list again: nothing more')
  t.eq(1, #t.sent('eclipse_folds_changed'))
  t.eq({ 1 }, snapshot_folds(), 'Eclipse reads the state itself')
  vim.cmd('10foldopen')
  after_redraw()
  t.eq(number + 1, t.sent('eclipse_folds_changed')[2][2], 'the next notice, the next number')
end)

t.test('a change a key\'s snapshot already reported is not told again', function()
  t.setup()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type('3Gzc')
  t.eq({ 0 }, snapshot_folds())
  t.forget()
  t.eq(false, after_redraw())
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('a first poll with nothing closed tells nothing: the folds were just set', function()
  t.setup()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.forget()
  t.eq(false, after_redraw(), 'as after attach, or in a new window on the buffer')
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('a buffer whose folds are not mirrored tells nothing', function()
  t.setup()
  enabled()
  lines(20)
  vim.cmd('3,8fold')
  t.forget()
  t.eq(false, after_redraw())
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('two folds starting on one line are told apart', function()
  enabled()
  lines(12)
  set_folds({ { 2, 10, false }, { 2, 4, false } })
  t.type('2Gzc')
  t.eq({ 1 }, snapshot_folds(), 'zc closes the inner one first')
  t.type('zc')
  t.eq({ 0 }, snapshot_folds())
end)

t.test('a fold whose last line was deleted is still named when closed, and reopened', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, false } })
  t.type('8Gdd') -- the fold is 3-7; its mark, which ends at the start of its last line, ends at 8
  t.type('3Gzc')
  t.eq({ 1 }, snapshot_folds(), 'Neovim\'s fold on the mark\'s first line is closed')
  reopen({ 1 })
  t.eq({}, shown_closed())
end)

t.test('two folds starting on one line, the inner one\'s last line deleted, are still told apart', function()
  enabled()
  lines(12)
  set_folds({ { 2, 10, false }, { 2, 4, false } })
  t.type('4Gdd') -- folds 2-9 and 2-3; the inner mark still ends at 4
  t.type('2Gzc')
  t.eq({ 1 }, snapshot_folds(), 'the inner one: its mark\'s end is nearest the closed fold\'s')
  t.type('zc')
  t.eq({ 0 }, snapshot_folds())
end)

t.test('folds move with edits above them', function()
  enabled()
  lines(20)
  set_folds({ { 5, 8, true } })
  vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'new 1', 'new 2' })
  t.eq({ '7-10' }, shown_closed())
  t.eq({ 0 }, snapshot_folds())
end)

t.test('zn reports nothing closed and zi brings the same folds back', function()
  enabled()
  lines(20)
  set_folds({ { 1, 20, false }, { 3, 8, true }, { 10, 15, true } })
  t.type('zn')
  t.eq({}, snapshot_folds())
  t.type('zi')
  t.eq({ 1, 2 }, snapshot_folds())
end)

t.test('a resend during zn keeps Neovim\'s states for zi', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, true }, { 10, 15, false } })
  t.type('zM') -- class closed (and both methods inside it)
  t.type('zn')
  -- Eclipse shows everything expanded during zn, so a reconcile resends all open, plus a new fold.
  set_folds({ { 1, 20, false }, { 3, 8, false }, { 10, 15, false }, { 22, 25, true } })
  t.eq(false, vim.wo.foldenable, 'still zn')
  t.type('zi')
  t.eq({ '1-20', '22-25' }, shown_closed(), 'the class as zM left it; the new fold as Eclipse sent it')
  t.type('1Gzo')
  t.eq({ '3-8', '10-15', '22-25' }, shown_closed(), 'zM had closed both methods')
end)

t.test('the User autocommand fires when the closed folds change', function()
  enabled()
  local buf = lines(20)
  local seen = {}
  vim.api.nvim_create_autocmd('User', {
    pattern = 'Neovim4EclipseFolds',
    callback = function(ev)
      seen[#seen + 1] = { ev.data.buf, ev.data.closed }
    end,
  })
  set_folds({ { 3, 8, false }, { 10, 15, false } })
  snapshot_folds()
  t.eq({}, seen, 'nothing closed yet: no change')
  t.type('3Gzc')
  snapshot_folds()
  snapshot_folds()
  t.eq({ { buf, { 0 } } }, seen, 'once per change, not once per key')
  t.type('zo')
  snapshot_folds()
  t.eq({ buf, {} }, seen[2])
end)

-- ---- folds by hand: the commands name their lines to Eclipse ----
-- What Eclipse does with them is HandFoldsTest and FoldMirrorTest; here, which command each key or
-- line sends, and that Neovim makes and deletes no fold itself.

--- SETUP (the channel the commands go to), then HOST_COMMANDS, as the session runs it before FOLDS
--- (the fold module registers its :fold hook there).
local function enabled_with_host_commands()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  return enabled()
end

--- The fold commands sent to Eclipse since the last t.forget(), each as { buf, kind, first, last }.
-- The fold commands sent, by buffer, kind and lines (the lines' texts, which go along, are checked
-- in their own test).
local function fold_commands()
  local commands = {}
  for _, c in ipairs(t.sent('eclipse_fold_command')) do
    commands[#commands + 1] = { c[1], c[2], c[3], c[4] }
  end
  return commands
end

t.test('zf keeps the user\'s operatorfunc; an empty one is kept as the plug-in\'s, for .', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  vim.o.operatorfunc = 'MyOperator'
  t.type('10Gzfj')
  t.eq('MyOperator', vim.o.operatorfunc, 'put back once zf ran')
  vim.o.operatorfunc = ''
  t.forget()
  t.type('10Gzfj')
  t.forget()
  t.type('12G.')
  t.eq(1, #fold_commands(), '. makes another fold')
end)

t.test('zf given up puts the user\'s operatorfunc back; a lambda funcref does not break zf', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  vim.o.operatorfunc = 'MyOperator'
  t.type('10Gzf\27')
  vim.api.nvim_exec_autocmds('SafeState', {}) -- as Neovim does once it waits for a key
  t.eq('MyOperator', vim.o.operatorfunc, 'back after zf<Esc>')
  vim.cmd('let &operatorfunc = {t -> 0}')
  t.forget()
  t.type('10Gzfj')
  t.type('12Gzfj')
  t.eq({ { vim.api.nvim_get_current_buf(), 'zf', 10, 11 }, { vim.api.nvim_get_current_buf(), 'zf', 12, 13 } },
    fold_commands(), 'zf still works')
end)

t.test('zf with a search motion folds: the user\'s operatorfunc waits while the operator is pending', function()
  enabled_with_host_commands()
  local buf = lines(20)
  vim.api.nvim_buf_set_lines(buf, 12, 13, false, { 'target' })
  set_folds({ { 3, 8, false } })
  vim.o.operatorfunc = 'MyOperator'
  t.forget()
  vim.api.nvim_create_autocmd('CmdlineEnter', { once = true, callback = function()
    vim.api.nvim_exec_autocmds('SafeState', {}) -- as Neovim does on the search's command line
  end })
  t.type('10Gzf/target\r')
  -- 10-12: an exclusive motion that ends at a line's start leaves that line out (:h exclusive-linewise)
  t.eq({ { buf, 'zf', 10, 12 } }, fold_commands())
  t.eq('MyOperator', vim.o.operatorfunc)
end)

t.test('under zn, zd goes to Eclipse: Neovim\'s own would delete its copy of the fold', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, false } })
  t.forget()
  t.type('5Gznzd')
  t.eq({ { buf, 'zd', 5, 5 } }, fold_commands())
  vim.cmd('normal! zN')
  t.eq(1, vim.fn.foldlevel(5), 'the fold is still there in Neovim')
end)

t.test('zd where Neovim shows no fold is Neovim\'s own: E490 stops a macro, nothing is sent', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  vim.fn.setreg('q', 'zddd')
  t.forget()
  vim.v.errmsg = ''
  pcall(t.type, '15G@q')
  t.eq({}, fold_commands())
  t.eq(20, vim.fn.line('$'), 'the macro stopped at the error: dd did not run')
  t.eq('E490', vim.v.errmsg:sub(1, 4))
end)

t.test('Eclipse\'s own list is told back after the redraw: the read brings the cursor back', function()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  package.loaded['neovim4eclipse.folds'].poll_after_redraw()
  set_folds({ { 3, 8, true } }) -- Eclipse collapsed it, maybe around Neovim's cursor
  t.eq(true, package.loaded['neovim4eclipse.folds'].poll_after_redraw())
  t.eq(false, package.loaded['neovim4eclipse.folds'].poll_after_redraw(), 'once')
end)

t.test('a fold command carries its first and last line\'s text, a NUL as Eclipse has it', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, false } })
  vim.api.nvim_buf_set_lines(buf, 9, 11, false, { 'ten\0with a NUL', 'eleven' })
  t.forget()
  t.type('10Gzfj')
  t.eq({ { buf, 'zf', 10, 11, 'ten\0with a NUL', 'eleven' } }, t.sent('eclipse_fold_command'))
end)

t.test('zf, zF, zd, zD and zE name their lines to Eclipse and change no fold in Neovim', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, true } })
  for _, case in ipairs({
    { '10Gzfj', 'zf', 10, 11 },
    { '10G2zfj', 'zf', 10, 12 }, -- the count goes to the motion, as in Vim
    { '10Gzfip', 'zf', 1, 20 }, -- a text object: the paragraph is every line
    { '3Gzfj', 'zf', 3, 9 }, -- from a closed fold: j steps over it, and the fold counts whole
    { '10GzF', 'zf', 10, 10 }, -- one line: Eclipse makes no fold of it
    { '10G3zF', 'zf', 10, 12 },
    { '3GzF', 'zf', 3, 8 }, -- on a closed fold: the fold's lines
    { '3Gzd', 'zd', 3, 3 },
    { '3GzD', 'zD', 3, 3 },
    { '1GzE', 'zE', 1, 1 },
  }) do
    t.forget()
    t.type(case[1])
    t.eq({ { buf, case[2], case[3], case[4] } }, fold_commands(), case[1])
    t.eq({ '3-8' }, shown_closed(), case[1] .. ' changed no fold in Neovim')
    t.eq(0, vim.fn.foldlevel(11), case[1] .. ' made no fold in Neovim')
  end
end)

t.test('in visual mode they name the selected lines and leave visual mode', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, true } })
  for _, case in ipairs({
    { '10GVjzf', 'zf', 10, 11 },
    { '11GVkzF', 'zf', 10, 11 }, -- zF in visual mode is zf; a selection made upwards
    { '10GVjzd', 'vzd', 10, 11 },
    { '10GVjzD', 'vzD', 10, 11 },
    { '10GVzE', 'zE', 10, 10 },
    { '2GVjzf', 'zf', 2, 8 }, -- onto a closed fold: all of it
  }) do
    t.forget()
    t.type(case[1])
    t.eq({ { buf, case[2], case[3], case[4] } }, fold_commands(), case[1])
    t.eq('n', vim.api.nvim_get_mode().mode, case[1] .. ' left visual mode')
    t.eq({ '3-8' }, shown_closed(), case[1])
  end
end)

t.test('in a macro, the keys after a visual zf run in normal mode, as after Vim\'s zf', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, false } })
  vim.fn.setreg('q', 'Vjzfjdd')
  t.forget()
  t.type('10G@q')
  t.eq({ { buf, 'zf', 10, 11 } }, fold_commands())
  t.eq(19, vim.fn.line('$'), 'dd deleted one line, not a selection')
  t.eq({ 'line 10', 'line 12' }, vim.api.nvim_buf_get_lines(0, 9, 11, false),
    'zf put the cursor on line 10, where the selection starts; j, then dd: line 11 is gone')
end)

t.test('the fold keys in visual mode leave the cursor where the selection starts, as Vim\'s do', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  -- Probed with Neovim's own zf in a buffer of its own: { keys, cursor after }.
  for _, case in ipairs({
    { '10G4|Vjzf', { 10, 0 } },
    { '11G6|Vkzf', { 10, 5 } },
    { '10G4|V6|zf', { 10, 0 } },
    { '10G4|vjzf', { 10, 3 } },
    { '11G6|vkzf', { 10, 5 } },
    { '10G6|<C-v>j2|zf', { 10, 1 } },
    { '11G6|Vkzd', { 10, 5 } },
  }) do
    t.type(case[1])
    t.eq('n', vim.api.nvim_get_mode().mode, case[1])
    t.eq(case[2], vim.api.nvim_win_get_cursor(0), case[1])
  end
end)

t.test('after a visual fold key the selection is kept for gv, and a block starts at its screen column', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 6, true } })
  t.type('10G4|Vjzf')
  t.eq({ 10, 11 }, { vim.fn.line("'<"), vim.fn.line("'>") }, 'both lines, as Neovim\'s own zf keeps them')
  -- Probed with Neovim's own zf: { keys, cursor after }. A tab and multibyte characters before the
  -- block's left edge, `$`, and a start inside the closed fold 3-6.
  vim.api.nvim_buf_set_lines(buf, 10, 15, false, { '\tabc def', 'aé€bcdefghij', 'xy', '\t\tfoo bar baz', 'abcdefghijklmnop' })
  for _, case in ipairs({
    { '12G$<C-v>kzf', { 11, 4 } },
    { '15G10|<C-v>kkkzf', { 12, 12 } },
    { '12G6|<C-v>j$zf', { 12, 3 } },
    { '5GVjzf', { 3, 0 } },
  }) do
    t.type(case[1])
    t.eq(case[2], vim.api.nvim_win_get_cursor(0), case[1])
  end
end)

t.test('. after zf in a buffer Eclipse does not fold makes Neovim\'s own fold there', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type('10Gzfj')
  local other = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_buf_set_lines(other, 0, -1, false, { 'a', 'b', 'c', 'd' })
  vim.api.nvim_win_set_buf(0, other)
  vim.wo.foldmethod = 'manual'
  t.forget()
  t.type('2G.')
  t.eq({}, fold_commands(), 'nothing for Eclipse')
  t.eq(2, vim.fn.foldclosed(2), 'Neovim folded lines 2-3 itself')
  t.eq(3, vim.fn.foldclosedend(2))
end)

t.test(':fold names its lines to Eclipse as zf does, with a range, abbreviated or none', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, true } })
  for _, case in ipairs({ { ':10,12fold<CR>', 10, 12 }, { ':10,12fo<CR>', 10, 12 }, { '14G:fold<CR>', 14, 14 } }) do
    t.forget()
    vim.v.errmsg = ''
    t.type(case[1])
    t.eq({ { buf, 'zf', case[2], case[3] } }, fold_commands(), case[1])
    t.eq('', vim.v.errmsg, case[1])
    t.eq(0, vim.fn.foldlevel(11), case[1] .. ' made no fold in Neovim')
  end
  t.eq({}, t.commands(), 'no command for Eclipse to run: only the fold command')
end)

t.test(':fold beside another command on a line refuses the whole line, as any command for Eclipse', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  for _, line in ipairs({ 'nohlsearch | 10,12fold', '10,12fold | let g:after = 2', 'let g:after = 2 | 10,12fold' }) do
    vim.g.after = nil
    vim.v.errmsg = ''
    pcall(t.type, ':' .. line .. '<CR>')
    t.eq(0, vim.fn.foldlevel(11), line .. ' made no fold')
    t.eq(nil, vim.g.after, line .. ': nothing of it ran')
    t.ok(vim.v.errmsg:find('alone on its line', 1, true), line .. ': ' .. vim.v.errmsg)
  end
end)

t.test('the folding commands that open and close folds stay Neovim\'s', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type(':3foldclose<CR>')
  t.eq({ '3-8' }, shown_closed())
  t.type(':3foldopen<CR>')
  t.eq({}, shown_closed())
  t.type(':3foldclose<CR>:%foldd normal! x<CR>') -- :foldd is :folddoopen (Neovim has no :folddelete)
  t.eq('ine 1', vim.fn.getline(1), 'ran on the open lines')
end)

t.test('in a buffer whose editor cannot fold, zf and :fold are Neovim\'s', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({})
  vim.wo.foldenable = true -- the user turns folding on there
  t.type('1Gzfj')
  t.eq(1, vim.fn.foldlevel(1), 'zf made a fold')
  t.type(':5,7fold<CR>')
  t.eq(1, vim.fn.foldlevel(6), ':fold made one')
end)

t.test('the mappings go when the editor stops folding, and z alone is never mapped', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({ { 3, 8, false } })
  for _, key in ipairs({ 'f', 'F', 'd', 'D', 'E' }) do
    t.ok(vim.fn.maparg('z' .. key, 'n', false, true).buffer == 1, 'z' .. key .. ' mapped while mirrored')
  end
  for _, key in ipairs({ 'f', 'F', 'd', 'D', 'E' }) do
    t.ok(vim.fn.maparg('z' .. key, 'x', false, true).buffer == 1, 'z' .. key .. ' in visual mode too')
  end
  t.eq({}, vim.fn.maparg('z', 'n', false, true), 'z alone is free: for the user\'s mappings, and a menu of z keys')
  -- What such a menu shows for each key: what it does here.
  t.eq('Create fold (in Eclipse too)', vim.fn.maparg('zf', 'n', false, true).desc)
  t.eq('Create fold for lines (in Eclipse too)', vim.fn.maparg('zF', 'n', false, true).desc)
  t.eq('Delete fold made with zf', vim.fn.maparg('zd', 'n', false, true).desc)
  t.eq('Delete folds made with zf, nested too', vim.fn.maparg('zD', 'x', false, true).desc)
  t.eq('Delete all folds made with zf', vim.fn.maparg('zE', 'n', false, true).desc)
  set_folds({})
  t.eq({}, vim.fn.maparg('zE', 'n', false, true), 'unmapped in buffer ' .. buf)
  t.eq({}, vim.fn.maparg('zf', 'x', false, true))
end)

-- The keys apart (the mapping of the two keys timed out, z is Neovim's own pending command) are
-- the key watcher's, which reads Neovim's pending command as 'showcmd' shows it. Neovim keeps that
-- text only while a UI is attached, and these specs run without one: NeovimFoldsIntegrationTest
-- covers the watcher, through a session.

t.test('an editor that folds but has no fold yet is mirrored: zf goes to Eclipse, Neovim folds nothing', function()
  enabled_with_host_commands()
  local buf = lines(20)
  set_folds({}, nil, true)
  t.eq(true, vim.b.neovim4eclipse_folds, 'mirrored')
  t.eq(true, vim.wo.foldenable)
  t.eq('manual', vim.wo.foldmethod)
  t.forget()
  t.type('3Gzfj')
  t.eq({ { buf, 'zf', 3, 4 } }, fold_commands())
  t.eq(0, vim.fn.foldlevel(3), 'no fold in Neovim: Eclipse makes it')
end)

t.test('in a buffer that is not mirrored zE is Neovim\'s again', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({})
  vim.wo.foldenable = true
  vim.cmd('3,8fold')
  t.type('zE')
  t.eq(0, vim.fn.foldlevel(3), 'zE deleted the user\'s own fold')
end)

t.test('a user mapping of z and several keys runs', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  vim.keymap.set('n', 'zxy', function() vim.g.user_zxy = 1 end)
  t.type('zxy')
  t.eq(1, vim.g.user_zxy)
  vim.keymap.del('n', 'zxy')
end)

t.test('showcmd is turned on again when it is turned off: the key watcher reads through it', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, true } })
  vim.o.showcmd = true
  vim.cmd('set noshowcmd')
  t.wait_for('showcmd on again', function() return vim.o.showcmd end)
  vim.cmd('set noshowcmd')
  t.wait_for('showcmd on again, the second time', function() return vim.o.showcmd end)
  local said = 0
  for _ in vim.fn.execute('messages'):gmatch("'showcmd' stays on in Eclipse") do
    said = said + 1
  end
  t.eq(1, said, 'the reason is given once')
end)

t.test('other z commands pass through, with their count', function()
  enabled_with_host_commands()
  lines(30)
  set_folds({ { 3, 5, false }, { 8, 10, false }, { 13, 15, false } })
  t.type('1G2zj')
  t.eq(8, vim.fn.line('.'), '2zj: the start of the second fold down')
  t.type('zc')
  t.eq({ '8-10' }, shown_closed())
  t.type('zo')
  t.eq({}, shown_closed())
  t.type('zM')
  t.eq({ '3-5', '8-10', '13-15' }, shown_closed())
  t.type('zR')
  t.eq({}, shown_closed())
end)

t.test('z as the argument of another command is not the mapping', function()
  enabled_with_host_commands()
  lines(5)
  vim.api.nvim_buf_set_lines(0, 0, 1, false, { 'abc zE xyz' })
  set_folds({ { 2, 4, false } })
  vim.v.errmsg = ''
  t.type('1G0fzx')
  t.eq('abc E xyz', vim.fn.getline(1), 'fz found the z, x deleted it')
  t.eq('', vim.v.errmsg)
end)

t.test('a user mapping of z and a key still runs, a function or a string', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, false } })
  vim.keymap.set('n', 'zR', function() vim.g.user_zr = (vim.g.user_zr or 0) + 1 end)
  vim.cmd('nnoremap zM :let g:user_zm = 1<CR>')
  t.type('zR')
  t.eq(1, vim.g.user_zr, 'the Lua mapping ran')
  t.type('zM')
  t.eq(1, vim.g.user_zm, 'the string mapping ran')
  t.eq({}, shown_closed(), 'instead of Neovim\'s zM')
end)

t.test('Esc after z does nothing, as with Neovim\'s z', function()
  enabled_with_host_commands()
  lines(20)
  set_folds({ { 3, 8, true } })
  vim.v.errmsg = ''
  t.type('z<Esc>')
  t.eq('n', vim.api.nvim_get_mode().mode)
  t.eq({ '3-8' }, shown_closed())
  t.eq('', vim.v.errmsg)
end)

t.test('after zn, zf, zF and visual zf turn folding on, as Vim\'s zf does; :fold and zd do not', function()
  enabled_with_host_commands()
  for _, case in ipairs({ { '10Gznzfj', true }, { '10Gzn3zF', true }, { '10GznVjzf', true },
    { 'zn:10,12fold<CR>', false }, { '5Gznzd', false }, { '5GznzD', false }, { '1GznzE', false } }) do
    vim.cmd('enew!')
    lines(20)
    set_folds({ { 3, 8, true } })
    t.type(case[1])
    t.eq(case[2], vim.wo.foldenable, case[1])
    if case[2] then
      t.eq({ '3-8' }, shown_closed(), case[1] .. ': the fold closed before zn is closed again')
    end
  end
end)

t.test('after zn, zf and zF turn folding on before their lines are read, as Vim\'s do', function()
  enabled_with_host_commands()
  -- Lines 3-8 closed before zn: Vim's zf turns folding on at the key, so its motion from line 5
  -- starts in the closed fold and takes it in whole. zf<Esc> makes no fold and leaves folding on.
  -- 5G2zF names lines 5-6, grown over the closed fold to 3-8 only once folding is on.
  for _, case in ipairs({ { '5Gznzfj', { 3, 9 } }, { '5Gzn2zF', { 3, 8 } }, { '5Gznzf<Esc>', nil } }) do
    vim.cmd('enew!')
    local buf = vim.api.nvim_get_current_buf()
    lines(20)
    set_folds({ { 3, 8, true } })
    t.forget()
    t.type(case[1])
    t.eq(true, vim.wo.foldenable, case[1])
    t.eq(case[2] and { { buf, 'zf', case[2][1], case[2][2] } } or {}, fold_commands(), case[1])
  end
end)

-- ---- the fold commands in every context: one table ----

-- Each hand-fold command (zf, zF, zd, zD, zE, :fold, in normal and visual mode), typed in each
-- context where Neovim's state differs: plain, in a macro, from :normal, after Ctrl-O in insert
-- mode, under zn, on a closed fold, with the user's own 'operatorfunc', in an editor with no fold
-- yet, and in one that cannot fold. Every row checks the same rules, not only its own result:
--  1. exactly the fold commands listed reach Eclipse (kind and lines), and no command for Eclipse
--     to run;
--  2. in a mirrored buffer Neovim's folds stay as they were (Eclipse makes and deletes them);
--  3. Neovim is in the mode the keys leave it in: normal mode, or insert mode after Ctrl-O (read
--     before the harness ends insert mode, t.during);
--  4. the user's 'operatorfunc' is the one they set (here 'MyOperator', never defined: should it
--     run, its E117 breaks rule 5), as soon as the keys are done, without waiting for SafeState
--     (none comes inside a macro); only a zf given up puts it back at the next SafeState;
--  5. E490 comes at once (before any SafeState) where Neovim's copy shows no fold, in normal mode
--     with folding on, so it
--     stops a macro as in Vim; elsewhere no error at once (in visual mode and under zn, where Vim
--     gives E490 at once too, Eclipse answers after the command: a documented difference).
-- A case found later is a row here: the table is the list of what was thought of. The rows marked
-- `gap` are documented limits (docs/design/FOLDING.md, "Folds by hand"): Neovim acts alone there,
-- and the row pins that, so a change to it is seen. The keys typed apart (the mapping timed out)
-- take the key watcher's route, which needs a UI: NeovimFoldsIntegrationTest's table.

--- Neovim's folds as one value: each line's fold level and the closed folds. Read with folding on
--- for the moment (under zn foldlevel() says 0 everywhere); turning it on and off changes no state.
local function fold_shape()
  local on = vim.wo.foldenable
  vim.api.nvim_set_option_value('foldenable', true, { scope = 'local', win = 0 })
  local levels = {}
  for line = 1, vim.fn.line('$') do
    levels[line] = vim.fn.foldlevel(line)
  end
  local shape = table.concat(levels, ',') .. ' closed ' .. table.concat(shown_closed(), ' ')
  vim.api.nvim_set_option_value('foldenable', on, { scope = 'local', win = 0 })
  return shape
end

-- { name, keys, sent (kind, first, last), options }. Options: folds (default one open fold over
-- 3-8), folding (false: an editor that cannot fold; nil/true: one that folds), macro (register q's
-- keys), err (the error expected), gap (Neovim folds alone: rule 2 is turned round, Neovim's folds
-- must change), given_up (a zf given up: rule 4 waits for SafeState), mode (the mode the keys leave
-- Neovim in, when not normal mode).
local OPEN, CLOSED = { { 3, 8, false } }, { { 3, 8, true } }
local CONTEXTS = {
  -- zf, the operator
  { 'zf typed', '10Gzfj', { { 'zf', 10, 11 } } },
  { 'zf with a count', '10G2zfj', { { 'zf', 10, 12 } } },
  { 'zf in a macro', '10G@q', { { 'zf', 10, 11 } }, { macro = 'zfj' } },
  { 'zf from :normal', ':normal 10Gzfj<CR>', { { 'zf', 10, 11 } } },
  { 'zf after Ctrl-O in insert mode', '10Gi<C-o>zfj', { { 'zf', 10, 11 } }, { mode = 'i' } },
  { 'zf under zn', '10Gznzfj', { { 'zf', 10, 11 } } },
  { 'zf from a closed fold', '5Gzfj', { { 'zf', 3, 9 } }, { folds = CLOSED } },
  { 'zf given up', '10Gzf<Esc>', {}, { given_up = true } },
  { 'zf with a search motion', '10Gzf/line 13<CR>', { { 'zf', 10, 12 } } },
  { 'zf in an editor with no fold yet', '10Gzfj', { { 'zf', 10, 11 } }, { folds = {} } },
  { 'zF with a count', '10G3zF', { { 'zf', 10, 12 } } },
  { 'zF on a closed fold', '5GzF', { { 'zf', 3, 8 } }, { folds = CLOSED } },
  -- :fold
  { ':fold typed', ':10,12fold<CR>', { { 'zf', 10, 12 } } },
  { ':fold in a macro', '@q', { { 'zf', 10, 12 } }, { macro = ':10,12fold\r' } },
  { ':fold without a range', '14G:fold<CR>', { { 'zf', 14, 14 } } },
  { ':fold from :normal', ':exe "normal :10,12fold\\r"<CR>', { { 'zf', 10, 12 } } },
  { ':fold from a mapping', '<F34>', { { 'zf', 10, 12 } }, { map = ':10,12fold<CR>' } },
  { ':fold under zn', 'zn:10,12fold<CR>', { { 'zf', 10, 12 } } },
  -- zd, zD, zE
  { 'zd on a fold', '5Gzd', { { 'zd', 5, 5 } } },
  { 'zd on a closed fold', '5Gzd', { { 'zd', 5, 5 } }, { folds = CLOSED } },
  { 'zd in a macro', '5G@q', { { 'zd', 5, 5 } }, { macro = 'zd' } },
  { 'zd after Ctrl-O in insert mode', '5Gi<C-o>zd', { { 'zd', 5, 5 } }, { mode = 'i' } },
  { 'zd where there is no fold', '15Gzd', {}, { err = 'E490' } },
  { 'zd where there is no fold, in a macro', '15G@q', {}, { macro = 'zd', err = 'E490' } },
  { 'zd under zn, where Neovim cannot see the fold', '5Gznzd', { { 'zd', 5, 5 } } },
  { 'zd under zn where there is no fold: Eclipse decides', '15Gznzd', { { 'zd', 15, 15 } } },
  { 'zd in an editor with no fold yet', '10Gzd', {}, { folds = {}, err = 'E490' } },
  { 'zD on a fold', '5GzD', { { 'zD', 5, 5 } } },
  { 'zD where there is no fold', '15GzD', {}, { err = 'E490' } },
  { 'zE anywhere', '15GzE', { { 'zE', 15, 15 } } },
  { 'zE in a macro', '@q', { { 'zE', 1, 1 } }, { macro = '1GzE' } },
  -- visual mode
  { 'visual zf', '10GVjzf', { { 'zf', 10, 11 } } },
  { 'visual zf onto a closed fold', '2GVjzf', { { 'zf', 2, 8 } }, { folds = CLOSED } },
  { 'visual zF', '10GVjzF', { { 'zf', 10, 11 } } },
  { 'visual zd', '10GVjzd', { { 'vzd', 10, 11 } } },
  { 'visual zD', '2GVjzD', { { 'vzD', 2, 3 } } },
  { 'visual zE', '10GVzE', { { 'zE', 10, 10 } } },
  { 'visual zd in a macro', '10G@q', { { 'vzd', 10, 11 } }, { macro = 'Vjzd' } },
  { 'visual zd where there is no fold: Eclipse decides', '14GVjzd', { { 'vzd', 14, 15 } } },
  -- where Neovim folds alone
  { 'zf in an editor that cannot fold', '10Gzfj', {}, { folds = {}, folding = false, gap = true } },
  { ':fold in an editor that cannot fold', ':10,12fold<CR>', {}, { folds = {}, folding = false, gap = true } },
  { 'gap: :normal! zf is Neovim\'s own', ':normal! 10Gzfj<CR>', {}, { gap = true } },
  { 'gap: :fold inside :g is Neovim\'s own', ':g/line 1[05]$/.,+1fold<CR>', {}, { gap = true } },
  { 'gap: a user\'s mapping to Neovim\'s own zf', '10G<F34>j', {}, { gap = true, map = 'zf', noremap = true } },
  { 'gap: vim.cmd.fold() from Lua', ':lua vim.cmd.fold({ range = { 10, 12 } })<CR>', {}, { gap = true } },
}

t.test('every fold command in every context keeps the rules (the table above)', function()
  enabled_with_host_commands()
  local failed = {}
  for _, row in ipairs(CONTEXTS) do
    local ok, why = pcall(function()
      local name, keys, sent, o = row[1], row[2], row[3], row[4] or {}
      vim.cmd('enew!')
      local buf = lines(20)
      local folding = o.folding ~= false
      set_folds(o.folds or OPEN, nil, folding)
      if not folding then
        vim.wo.foldenable = true -- the user's own folding, there to see that Neovim folds alone
      end
      vim.fn.setreg('q', o.macro or '')
      if o.map then -- F34: a key no keyboard sends
        vim.keymap.set('n', '<F34>', o.map, { buffer = buf, remap = not o.noremap })
      end
      vim.o.operatorfunc = 'MyOperator'
      local before = fold_shape()
      t.forget()
      vim.v.errmsg = ''
      -- What the keys leave, read before any SafeState: from a key after them where the mode must
      -- outlive them (t.type ends insert mode), else right after them (an error flushes the
      -- typeahead, and a key after them would never run).
      local function now()
        return { mode = vim.api.nvim_get_mode().mode, err = vim.v.errmsg, operatorfunc = vim.o.operatorfunc }
      end
      local left
      if o.mode then
        left = t.during(keys, now)
      else
        pcall(t.type, keys)
        left = now()
      end
      if not o.given_up then
        t.eq('MyOperator', left.operatorfunc, name .. ': the user\'s operatorfunc, at once (rule 4)')
      end
      vim.api.nvim_exec_autocmds('SafeState', {}) -- as Neovim does once it waits for a key again
      local expected = {}
      for _, c in ipairs(sent) do
        expected[#expected + 1] = { buf, c[1], c[2], c[3] }
      end
      t.eq(expected, fold_commands(), name .. ': the commands sent (rule 1)')
      t.eq({}, t.commands(), name .. ': no command for Eclipse to run (rule 1)')
      if not o.gap then
        t.eq(before, fold_shape(), name .. ': Neovim\'s folds unchanged (rule 2)')
      else
        t.ok(before ~= fold_shape(), name .. ': Neovim folded alone, the documented gap')
      end
      t.eq(o.mode or 'n', left.mode, name .. ': the mode (rule 3)')
      t.eq('MyOperator', vim.o.operatorfunc, name .. ': the user\'s operatorfunc (rule 4)')
      if o.err then
        t.eq(o.err, left.err:sub(1, #o.err), name .. ': Neovim\'s own error, at once (rule 5)')
      else
        t.eq('', vim.v.errmsg, name .. ': no error (rule 5)')
      end
    end)
    if not ok then
      failed[#failed + 1] = tostring(why) -- every failing row at once, not only the first
    end
  end
  t.eq({}, failed, 'rows that broke a rule')
end)

-- ---- folds sent while Neovim is in insert mode ----

t.test('SET_FOLDS in insert mode fires no ModeChanged and replaces the folds', function()
  enabled()
  lines(20)
  set_folds({ { 2, 5, false } })
  local modes = {}
  vim.api.nvim_create_autocmd('ModeChanged', {
    callback = function()
      modes[#modes + 1] = vim.v.event.old_mode .. ':' .. vim.v.event.new_mode
    end,
  })
  local during = t.during('3Go', function()
    modes = {}
    set_folds({ { 8, 12, true } })
    return { mode = vim.api.nvim_get_mode().mode, changes = vim.deepcopy(modes), closed = shown_closed(), level = vim.fn.foldlevel(3) }
  end)
  t.eq('i', during.mode, 'still in insert mode')
  t.eq({}, during.changes, 'no ModeChanged: the plug-in would take insert mode as ended')
  t.eq({ '8-12' }, during.closed)
  t.eq(0, during.level, 'the old fold is gone')
end)

