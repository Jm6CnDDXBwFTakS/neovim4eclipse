-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Eclipse's folds mirrored into Neovim (docs/design/FOLDING.md): LuaScripts.FOLDS (the module and
-- the opt-out), SET_FOLDS (Eclipse's regions become manual folds, with the list's number),
-- REOPEN_FOLDS (a collapse Eclipse ignored, undone in Neovim) and the snapshot's fold elements
-- (which folds are closed, and the number of the list they index into). Which regions Eclipse sends and how Neovim's answer becomes "collapse
-- these, expand those" is FoldRegionsTest; keys through the session, NeovimSessionIntegrationTest.


local t = ...

local h = assert(loadfile(t.spec_dir .. '/folds_helpers.lua'))(t)
local lines = h.lines
local set_folds = h.set_folds
local shown_closed = h.shown_closed
local snapshot_folds = h.snapshot_folds
local snapshot_list = h.snapshot_list
local enabled = h.enabled
local reopen = h.reopen
local skip_list = h.skip_list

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
  skip_list() -- list had + 1, which Neovim skipped: its indexes say nothing about list had's marks
  set_folds({ { 3, 8, false, 0 }, { 10, 15, false, 1 } }, had + 1)
  t.eq({ '3-8' }, shown_closed(), 'by lines: 3-8 was closed; index 0 (1-20, open) is not read')
end)

t.test('matched by lines, a kept state is read from Neovim\'s fold, also after its last line was deleted', function()
  enabled()
  lines(30)
  local had = set_folds({ { 1, 20, false }, { 3, 9, false }, { 3, 8, false } })
  t.type('8Gdd') -- folds 1-19, 3-8 and 3-7; the inner mark still ends at 8
  t.type('3Gzc') -- closes the inner one, 3-7
  skip_list() -- list had + 1, which Neovim skipped: by lines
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
  local number = set_folds({ { 1, 20, false }, { 3, 8, true } })
  t.eq(number, snapshot_list())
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
  t.eq({}, modes, 'no ModeChanged: an autocommand would take insert mode as ended')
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
  t.eq({}, during.changes, 'no ModeChanged: an autocommand would take insert mode as ended')
  t.eq({ '8-12' }, during.closed)
  t.eq(0, during.level, 'the old fold is gone')
end)
