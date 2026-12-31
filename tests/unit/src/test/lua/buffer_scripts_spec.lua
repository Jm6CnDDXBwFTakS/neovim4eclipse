-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- The small scripts the session runs on a document's buffer: LOAD_WITHOUT_UNDO (the first load is no
-- undo step, and moves no mark) and SET_MODIFIED ('modified' follows Eclipse's dirty flag). When the session runs them is
-- Java (NeovimBufferIntegrationTest keeps those round trips).

local t = ...

local function lines()
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

t.test('loading without undo leaves nothing to undo, and the buffer unmodified', function()
  vim.bo.undolevels = 50
  t.run('LOAD_WITHOUT_UNDO', { 'one', 'two' })
  t.eq({ 'one', 'two' }, lines())
  t.eq(false, vim.bo.modified)
  t.eq(50, vim.bo.undolevels, 'the buffer\'s own value is back')
  t.type('u')
  t.eq({ 'one', 'two' }, lines(), 'u undoes nothing')
end)

t.test('a load also clears the history before it, but a later change is undone as usual', function()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'old' })
  t.run('LOAD_WITHOUT_UNDO', { 'loaded' })
  t.type('dd')
  t.type('u')
  t.eq({ 'loaded' }, lines())
  t.type('u')
  t.eq({ 'loaded' }, lines(), 'the text from before the load does not come back')
end)

t.test('the global undolevels stays global after a load', function()
  t.eq(-123456, vim.bo.undolevels, 'Neovim\'s "use the global value"')
  t.run('LOAD_WITHOUT_UNDO', { 'x' })
  t.eq(-123456, vim.bo.undolevels)
end)

t.test('a load keeps the marks on their lines (a reused buffer, BUFFER_NUMBERS.md X10)', function()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '' }) -- reloaded: one empty line, marks from before
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '1', '2', '3' })
  vim.api.nvim_buf_set_mark(0, 'a', 2, 0, {})
  vim.cmd('lockmarks call nvim_buf_set_lines(0, 0, -1, v:false, [""])')
  t.run('LOAD_WITHOUT_UNDO', { 'one', 'two', 'three', 'four' })
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(0, 'a'), 'not moved down by the lines replacing the empty one')
  t.eq(nil, vim.g.neovim4eclipse_load, 'nothing left in g:')
end)

t.test('modified is set and cleared on request, for a buffer that exists', function()
  local buf = vim.api.nvim_get_current_buf()
  t.run('SET_MODIFIED', tostring(buf), '1', 'unix')
  t.eq(true, vim.bo[buf].modified)
  t.run('SET_MODIFIED', tostring(buf), '0', 'unix')
  t.eq(false, vim.bo[buf].modified)
  t.run('SET_MODIFIED', '999', '1', 'unix') -- gone already (Eclipse closed it): nothing to do, no error
end)

-- Neovim compares 'fileformat' with the one at the last `nomodified` to say whether a buffer changed, so its
-- change alone must not leave the buffer modified. Eclipse is not asked to convert what it just told.
t.test("'fileformat' comes along with modified, and asks Eclipse nothing", function()
  t.setup()
  local buf = t.document('F.txt', { 'a' })
  for _, state in ipairs({ { '0', 'dos' }, { '1', 'mac' }, { '0', 'unix' } }) do
    t.run('SET_MODIFIED', tostring(buf), state[1], state[2])
    t.eq(state[2], vim.bo[buf].fileformat)
    t.eq(state[1] == '1', vim.bo[buf].modified, state[2])
  end
  vim.bo[buf].modifiable = false -- an old revision
  t.run('SET_MODIFIED', tostring(buf), '0', 'dos')
  t.eq('dos', vim.bo[buf].fileformat)
  t.eq(false, vim.bo[buf].modifiable, 'as it was')
  t.eq({}, t.sent('eclipse_file_format'))
end)

-- An old revision's text: Neovim refuses every change of its own; Eclipse's text still comes in, on each way.
t.test('a text Eclipse only shows is changed by Eclipse alone', function()
  local buf = vim.api.nvim_get_current_buf()
  local name = tostring(buf)
  t.run('RELOAD_DOCUMENT_BUFFER', name, { 'one', 'two' }, true)
  local ok, err = pcall(vim.cmd, 'normal! dd')
  t.eq(false, ok)
  t.eq(true, err:find('E21', 1, true) ~= nil, err)
  t.eq({ 'one', 'two' }, lines())
  t.eq({ 'changed' }, t.run('SET_LINES_MARKED', buf, 0, 0, { 'one', '2' }, false))
  t.eq('changed', t.run('SET_DOCUMENT_LINES', name, { 'one', 'a\rb' }))
  t.run('SPLIT_LINE_BREAKS', name, tostring(vim.api.nvim_get_current_win()), { { 2, { 'a', 'b' } } })
  t.eq({ 'one', 'a', 'b' }, lines())
  t.eq(false, vim.bo[buf].modifiable, 'still after each')
  t.run('SET_SHOWN_ONLY', buf, false)
  t.eq(true, vim.bo[buf].modifiable)
  t.run('SET_SHOWN_ONLY', buf, true)
  t.run('RELOAD_DOCUMENT_BUFFER', name, { 'x' }, false)
  t.eq(true, vim.bo[buf].modifiable, 'reused for a text that can be changed')
  vim.bo[buf].modifiable = false -- the user's own :set noma
  t.run('RELOAD_DOCUMENT_BUFFER', name, { 'y' }, false)
  t.eq({ 'y' }, lines())
  t.eq(false, vim.bo[buf].modifiable)
  vim.bo[buf].modifiable = true
  t.run('SET_SHOWN_ONLY', 9999, true) -- gone: nothing
end)

-- SHOW_BUFFER: the plug-in's own switch to a buffer shows no file info message, also for a user whose
-- 'shortmess' lacks F (common in configs from Vim). Neovim decides about the message while entering the
-- buffer, so F must be in 'shortmess' then; the user's value is back afterwards.
t.test('showing a buffer enters it with F in shortmess and puts the user\'s value back', function()
  vim.o.shortmess = 'filnxtToOI'
  local other = vim.api.nvim_create_buf(true, true)
  local during
  local id = vim.api.nvim_create_autocmd('BufEnter', { callback = function() during = vim.o.shortmess end })
  t.run('SHOW_BUFFER', tostring(other))
  vim.api.nvim_del_autocmd(id)
  t.eq(other, vim.api.nvim_get_current_buf())
  t.eq('filnxtToOIF', during, 'F added while entering')
  t.eq('filnxtToOI', vim.o.shortmess, 'the user\'s value afterwards')
end)

t.test('showing a buffer that is gone fails, and the user\'s shortmess is still put back', function()
  vim.o.shortmess = 'ltToOC'
  local ok = pcall(t.run, 'SHOW_BUFFER', '999')
  t.eq(false, ok)
  t.eq('ltToOC', vim.o.shortmess)
end)

-- CREATE_DOCUMENT_BUFFER: a document's buffer named as :e names one, not "not edited" as
-- nvim_buf_set_name leaves it; loaded and empty without reading the file, and without the events of
-- entering it.
local function file_info(buf)
  return vim.api.nvim_buf_call(buf, function() return vim.fn.execute('file') end)
end

t.test('a document buffer is named, loaded, empty and not marked "not edited"', function()
  local name = vim.fn.tempname() .. '-a.txt'
  vim.fn.writefile({ 'on disk' }, name) -- not read: Eclipse pushes its own text
  local buf, named, reused = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq(true, named)
  t.eq(false, reused, 'a new buffer')
  t.same_file(name, vim.api.nvim_buf_get_name(buf))
  t.eq(true, vim.api.nvim_buf_is_loaded(buf))
  t.eq({ '' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'the file was not read')
  t.eq(true, vim.bo[buf].buflisted)
  t.eq(false, vim.bo[buf].swapfile)
  t.eq('hide', vim.bo[buf].bufhidden)
  vim.bo[buf].buftype = 'acwrite' -- as DOCUMENT_BUFFER sets it
  t.eq(nil, file_info(buf):find('[Not edited]', 1, true), file_info(buf))
end)

t.test("a document buffer is made despite an error in a plug-in's BufNew handler", function()
  local ran = 0
  vim.api.nvim_create_autocmd('BufNew', { callback = function()
    ran = ran + 1
    error('mine ' .. ran)
  end })
  local name = vim.fn.tempname() .. '-new.txt'
  local buf, named, reused = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq({ true, false }, { named, reused })
  t.same_file(name, vim.api.nvim_buf_get_name(buf))
  t.eq({ true, true, 'nofile' }, { vim.api.nvim_buf_is_loaded(buf), vim.bo[buf].buflisted, vim.bo[buf].buftype })
  t.ok(vim.fn.execute('messages'):find('mine 1', 1, true), 'the error is shown')

  local buffers = #vim.api.nvim_list_bufs()
  local untitled, has_name = unpack(t.run('CREATE_DOCUMENT_BUFFER', ''))
  t.eq({ false, '' }, { has_name, vim.api.nvim_buf_get_name(untitled) })
  t.eq({ true, 'nofile' }, { vim.bo[untitled].buflisted, vim.bo[untitled].buftype })
  t.eq(buffers + 1, #vim.api.nvim_list_bufs(), 'one buffer, which is the answer')
  t.eq(2, ran, 'the handler ran for each buffer once')
end)

t.test('creating a document buffer neither reads the file nor enters the buffer', function()
  local fired = {}
  vim.api.nvim_create_autocmd({ 'BufReadCmd', 'BufReadPre', 'BufReadPost', 'BufEnter', 'BufWinEnter', 'FileType' }, {
    callback = function(ev) table.insert(fired, ev.event) end,
  })
  t.run('CREATE_DOCUMENT_BUFFER', vim.fn.tempname() .. '-b.java')
  t.eq({}, fired)
end)

t.test('a name another document\'s buffer has already gives a new, unnamed buffer', function()
  local name = vim.fn.tempname() .. '-c.txt'
  local existing = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  vim.bo[existing].buftype = 'acwrite' -- a document now (DOCUMENT_BUFFER)
  local buf, named = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq(false, named)
  t.ok(buf ~= existing, 'a buffer of its own')
  t.eq('', vim.api.nvim_buf_get_name(buf))
end)

t.test('the file\'s buffer kept from before is reused, as :e reuses the one :bd kept', function()
  local name = vim.fn.tempname() .. '-d.txt'
  vim.fn.writefile({ 'on disk' }, name)
  vim.cmd('edit ' .. vim.fn.fnameescape(name))
  local kept = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_mark(kept, 'a', 1, 0, {})
  vim.cmd('enew | bdelete ' .. kept) -- unloaded and unlisted, number and marks kept
  local buf, named, reused = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq({ kept, true, true }, { buf, named, reused }, 'the same number, reused')
  t.eq(true, vim.api.nvim_buf_is_loaded(buf))
  t.eq(true, vim.bo[buf].buflisted)
  t.eq('nofile', vim.bo[buf].buftype)
  t.eq({ 1, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'))
end)

t.test('a buffer Neovim loaded from disk itself (:b, Ctrl-^) is reused as it is', function()
  local name = vim.fn.tempname() .. '-e.txt'
  vim.fn.writefile({ 'on disk' }, name)
  vim.cmd('edit ' .. vim.fn.fnameescape(name))
  local loaded = vim.api.nvim_get_current_buf()
  local buf = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq(loaded, buf)
  t.eq(false, vim.bo[buf].swapfile)
  t.eq({ 'on disk' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'Eclipse\'s text comes next')
end)

-- A file Neovim changed before it had an editor (`:cfdo %s/foo/BAR/`), read by the read hook.
local function changed_before(text, change)
  t.run('PROJECT_FILES')
  local name = vim.fn.tempname() .. '-f.txt'
  vim.fn.writefile(vim.split(text, '\n'), name, 'b')
  vim.cmd('edit ' .. vim.fn.fnameescape(name))
  vim.cmd(change)
  return name
end

t.test('a file Neovim changed before it had an editor hands its text over', function()
  t.eq({ 'BAR', 'two' }, t.run('CREATE_DOCUMENT_BUFFER', changed_before('foo\ntwo\n', 'silent %s/foo/BAR/'))[4])
  t.eq(false, t.run('CREATE_DOCUMENT_BUFFER', changed_before('foo\n', 'let g:x = 1'))[4], 'unchanged')
  local name = changed_before('foo\n', 'silent %s/foo/BAR/ | silent update | silent %s/BAR/BAZ/')
  t.eq({ 'BAZ' }, t.run('CREATE_DOCUMENT_BUFFER', name)[4], 'the file is the one Neovim wrote')
end)

t.test('a CRLF in a file with both kinds is a line break there too', function()
  t.eq({ 'BAR', 'b', 'c' }, t.run('CREATE_DOCUMENT_BUFFER', changed_before('foo\r\nb\r\nc\n', 'silent %s/foo/BAR/'))[4])
end)

t.test('not when another program changed the file since, nor when it was not read', function()
  local name = changed_before('foo\n', 'silent %s/foo/BAR/')
  vim.fn.writefile({ 'pulled', 'text' }, name)
  t.eq('stale', t.run('CREATE_DOCUMENT_BUFFER', name)[4])
  t.ok(vim.wait(1000, function() return vim.fn.execute('messages'):find('may have changed on disk', 1, true) ~= nil end), 'it is said')
  if vim.fn.has('win32') == 0 then
    local refused = vim.fn.tempname() .. 'a\nb.txt'
    vim.fn.writefile({ 'precious' }, refused)
    local buf = vim.fn.bufadd(refused)
    vim.fn.bufload(buf)
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, { ';' })
    t.eq(false, t.run('CREATE_DOCUMENT_BUFFER', refused)[4])
  end
end)

-- GO_TO_LAST_POSITION: the first push into a reused buffer puts the cursor where its window left it.
t.test('the cursor goes to the buffer\'s last position, if it has one inside the text', function()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '1', '2', '3' })
  vim.api.nvim_buf_set_mark(0, '"', 3, 0, {})
  t.eq(false, t.run('GO_TO_LAST_POSITION', 'false', tostring(vim.api.nvim_get_current_buf()), tostring(vim.api.nvim_get_current_win())), 'a buffer not reused: the caret\'s place')
  t.eq(true, t.run('GO_TO_LAST_POSITION', 'true', tostring(vim.api.nvim_get_current_buf()), tostring(vim.api.nvim_get_current_win())))
  t.eq({ 3, 0 }, vim.api.nvim_win_get_cursor(0))
  -- The file got shorter while it was closed: the mark stays on line 3 of a one-line text.
  vim.cmd('lockmarks call nvim_buf_set_lines(0, 0, -1, v:false, ["only"])')
  t.eq(false, t.run('GO_TO_LAST_POSITION', 'true', tostring(vim.api.nvim_get_current_buf()), tostring(vim.api.nvim_get_current_win())), 'past the end: the caret\'s place instead')
end)

-- The attach's steps name the document's buffer and window: Neovim may be in a plug-in's float.
t.test('the last position and the indentation go to the named buffer, with Neovim in a float', function()
  local doc, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.api.nvim_buf_set_lines(doc, 0, -1, false, { '1', '2', '3' })
  vim.api.nvim_buf_set_mark(doc, '"', 3, 0, {})
  local float_buf = vim.api.nvim_create_buf(false, true)
  vim.api.nvim_buf_set_lines(float_buf, 0, -1, false, { 'float' })
  local float = vim.api.nvim_open_win(float_buf, true, { relative = 'editor', row = 1, col = 1, width = 9, height = 1 })
  local before = vim.bo[float_buf].tabstop
  t.run('SET_INDENTATION', tostring(doc), '3', '0', '3', '0', '')
  t.eq(3, vim.bo[doc].tabstop)
  t.eq(before, vim.bo[float_buf].tabstop, "the float's buffer keeps its options")
  t.eq(true, t.run('GO_TO_LAST_POSITION', 'true', tostring(doc), tostring(win)))
  t.eq({ 3, 0 }, vim.api.nvim_win_get_cursor(win))
  t.eq({ 1, 0 }, vim.api.nvim_win_get_cursor(float), "the float's cursor stays")
  t.run('RELOAD_DOCUMENT_BUFFER', tostring(doc), { 'loaded' })
  t.eq({ 'loaded' }, vim.api.nvim_buf_get_lines(doc, 0, -1, false))
  t.eq({ 'float' }, vim.api.nvim_buf_get_lines(float_buf, 0, -1, false), "the float's text stays")
  vim.api.nvim_win_close(float, true)
end)

-- SET_DOCUMENT_LINES: a document's buffer made equal to the document, only the lines that differ
-- replaced, with the echo marked by two notifications (see its Java comment).

t.test('a document write replaces only the lines that differ, between the two echo notifications', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'one', 'two', 'three' })
  vim.api.nvim_buf_set_mark(buf, 'a', 3, 0, {})
  t.eq('changed', t.run('SET_DOCUMENT_LINES', tostring(buf), { 'one', 'TWO', 'three' }))
  t.eq({ 'one', 'TWO', 'three' }, lines())
  t.eq({ 3, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'), 'an unchanged line keeps its mark')
  t.eq({ { buf, true }, { buf, false } }, t.sent('eclipse_echo'))
end)

t.test('a document write of equal lines sets nothing and marks no echo', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'same' })
  local tick = vim.api.nvim_buf_get_changedtick(buf)
  t.eq('equal', t.run('SET_DOCUMENT_LINES', tostring(buf), { 'same' }))
  t.eq(tick, vim.api.nvim_buf_get_changedtick(buf))
  t.eq({}, t.sent('eclipse_echo'))
end)

t.test('a document write adds and removes lines at the end, and an empty document is one empty line', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a' })
  t.run('SET_DOCUMENT_LINES', tostring(buf), { 'a', 'b', 'c' })
  t.eq({ 'a', 'b', 'c' }, lines())
  t.run('SET_DOCUMENT_LINES', tostring(buf), { 'a' })
  t.eq({ 'a' }, lines())
  t.run('SET_DOCUMENT_LINES', tostring(buf), {})
  t.eq({ '' }, lines())
end)

t.test('a document write to a buffer that is gone does nothing', function()
  local gone = vim.api.nvim_create_buf(false, true)
  vim.api.nvim_buf_delete(gone, { force = true })
  t.eq('gone', t.run('SET_DOCUMENT_LINES', tostring(gone), { 'x' }))
  t.eq({}, t.sent('eclipse_echo'))
end)

t.test('a document write marks its echo on every channel when the channel is not known', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.g.neovim4eclipse_channel = nil
  t.eq('changed', t.run('SET_DOCUMENT_LINES', tostring(buf), { 'x' }))
  t.eq({ 'x' }, lines())
  t.eq({ { buf, true }, { buf, false } }, t.sent('eclipse_echo'))
end)

-- SET_LINES_MARKED: a push into the attached buffer, read, compared and set in one script, with its
-- line events marked as its echo.
t.test('a push into the attached buffer sets only the lines that differ and marks its echo', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'alpha', 'beta', 'gamma' })
  vim.api.nvim_buf_set_mark(buf, 'a', 3, 0, {})
  t.eq({ 'changed', { 'alpha', 'beta', 'gamma' } }, t.run('SET_LINES_MARKED', buf, 0, 0, { 'beta', 'gamma' }, true))
  t.eq({ 'beta', 'gamma' }, lines())
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'), 'an unchanged line keeps its mark')
  t.eq({ { buf, true }, { buf, false } }, t.sent('eclipse_echo'))
end)

-- Eclipse's Rename or Format: changes far apart, in one push. For the attached buffer and for one in the
-- background.
t.test('a push that changes lines in several places keeps the marks and jumps between them, and is one undo step', function()
  local buf = vim.api.nvim_get_current_buf()
  for _, script in ipairs({ 'SET_LINES_MARKED', 'SET_DOCUMENT_LINES' }) do
    local before = {}
    for i = 1, 60 do
      before[i] = 'line ' .. i
    end
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, before)
    vim.bo.undolevels = vim.bo.undolevels -- the push is a step of its own (:help undo-break)
    vim.cmd('normal! gg')
    vim.cmd('clearjumps')
    vim.cmd('normal! 20Gma30Gmb40G')
    local after = vim.list_extend({}, before)
    after[5], after[50] = 'LINE 5', 'LINE 50'
    table.insert(after, 25, 'new')
    table.remove(after, 11) -- line 11
    if script == 'SET_LINES_MARKED' then
      t.eq({ 'changed' }, t.run(script, buf, 0, 0, after, false))
    else
      t.eq('changed', t.run(script, tostring(buf), after))
    end
    t.eq(after, lines())
    t.eq({ 19, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'), script)
    t.eq({ 30, 0 }, vim.api.nvim_buf_get_mark(buf, 'b'), script)
    t.eq({ 1, 19, 30 }, vim.tbl_map(function(jump) return jump.lnum end, vim.fn.getjumplist()[1]), script)
    vim.cmd('silent undo')
    t.eq(before, lines(), script)
  end
end)

-- Any lines to any others, so many equal ones that Neovim's diff has a choice.
t.test('a push leaves exactly the lines pushed', function()
  local buf = vim.api.nvim_get_current_buf()
  math.randomseed(5) -- the same lines in every run
  local function some()
    local list = {}
    for i = 1, math.random(1, 9) do
      list[i] = ({ '', 'a', 'b', 'c' })[math.random(4)]
    end
    return list
  end
  for _ = 1, 500 do
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, some())
    local pushed = some()
    t.run('SET_LINES_MARKED', buf, 0, 0, pushed, false)
    t.eq(pushed, lines())
  end
end)

t.test('a push with very many changed parts sets them as one', function()
  local buf = vim.api.nvim_get_current_buf()
  local before, after = {}, {}
  for i = 1, 2002 do
    before[i] = 'line ' .. i
    after[i] = i % 2 == 0 and before[i] or 'LINE ' .. i
  end
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, before)
  local changes = 0
  vim.api.nvim_buf_attach(buf, false, { on_lines = function() changes = changes + 1 end })
  t.run('SET_LINES_MARKED', buf, 0, 0, after, false)
  t.eq(after, lines())
  t.eq(1, changes)
end)

t.test('a push over a very long stretch sets it as one, with lines added or removed too', function()
  local buf = vim.api.nvim_get_current_buf()
  local short, long = { 'top', 'end' }, { 'top' }
  for i = 1, 20001 do
    long[#long + 1] = 'line ' .. i
  end
  long[#long + 1] = 'end'
  for _, pushed in ipairs({ long, short, long }) do
    t.run('SET_LINES_MARKED', buf, 0, 0, pushed, false)
    t.eq(true, vim.deep_equal(pushed, lines()))
  end
end)

t.test('a push over long lines sets them as one, as one over many lines', function()
  local buf = vim.api.nvim_get_current_buf()
  local long = string.rep('x', 600000)
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a', 'keep', long, 'b' })
  vim.api.nvim_buf_set_mark(buf, 'm', 2, 0, {})
  t.run('SET_LINES_MARKED', buf, 0, 0, { 'A', 'keep', long, 'B' }, false)
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'm'), '1.2 MB for both: each part on its own')
  local longer = { 'a', 'keep', long, long, 'b' }
  t.run('SET_LINES_MARKED', buf, 0, 0, longer, false)
  vim.api.nvim_buf_set_mark(buf, 'm', 2, 0, {})
  longer[1], longer[5] = 'A', 'B'
  t.run('SET_LINES_MARKED', buf, 0, 0, longer, false)
  t.eq(true, vim.deep_equal(longer, lines()))
  t.eq({ 0, 0 }, vim.api.nvim_buf_get_mark(buf, 'm'), '2.4 MB: as one, which takes the mark')
end)

t.test('an error of a plug-in\'s handler in one part does not keep the others out', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a', 'b', 'c' })
  local throws = true
  vim.api.nvim_buf_attach(buf, false, { on_bytes = function()
    if throws then
      throws = false
      error('a faulty plug-in')
    end
  end })
  t.eq(false, (pcall(t.run, 'SET_LINES_MARKED', buf, 0, 0, { 'x', 'b', 'y' }, false)))
  t.eq({ 'x', 'b', 'y' }, lines())
end)

t.test('a push of equal lines sets nothing and marks no echo', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'same' })
  local tick = vim.api.nvim_buf_get_changedtick(buf)
  t.eq({ 'equal' }, t.run('SET_LINES_MARKED', buf, 0, 0, { 'same' }, false))
  t.eq(tick, vim.api.nvim_buf_get_changedtick(buf))
  t.eq({}, t.sent('eclipse_echo'))
end)

t.test('a push of a part changes only that part, and one outside the buffer nothing', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a', 'b', 'c' })
  t.eq({ 'changed' }, t.run('SET_LINES_MARKED', buf, 1, 1, { 'B', 'b2' }, false))
  t.eq({ 'a', 'B', 'b2', 'c' }, lines())
  t.eq({ 'outside' }, t.run('SET_LINES_MARKED', buf, 3, 2, { 'x' }, false))
  t.eq({ 'a', 'B', 'b2', 'c' }, lines())
end)

t.test('a whole push of equal lines answers the old lines, for the repair check', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a', 'b' })
  t.eq({ 'equal', { 'a', 'b' } }, t.run('SET_LINES_MARKED', buf, 0, 0, { 'a', 'b' }, true))
end)

t.test('a push of a part deletes its lines, and one of an empty part inserts', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a', 'b', 'c', 'd' })
  t.eq({ 'changed' }, t.run('SET_LINES_MARKED', buf, 1, 1, {}, false)) -- b and c go
  t.eq({ 'a', 'd' }, lines())
  t.eq({ 'changed' }, t.run('SET_LINES_MARKED', buf, 1, 1, { 'x' }, false)) -- first + keep == count
  t.eq({ 'a', 'x', 'd' }, lines())
end)

t.test('a failed push into the attached buffer still ends its echo, then fails', function()
  local buf = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'one' })
  local ok = pcall(t.run, 'SET_LINES_MARKED', buf, 0, 0, { 'two\nlines' }, false) -- a line break in a line
  t.eq(false, ok)
  t.eq({ 'one' }, lines())
  t.eq({ { buf, true }, { buf, false } }, t.sent('eclipse_echo'))
end)

-- SPLIT_LINE_BREAKS: a line holding carriage returns becomes the lines Eclipse's document shows it as
-- (the parts come from the document), and the cursor goes onto the part it was in (sync/SplitLines).
t.test('a carriage return inside a line splits it, and the cursor follows its part', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'alpha', 'beta1\r2x', 'x\ry\rz', 'gamma' })
  vim.api.nvim_win_set_cursor(win, { 2, 7 }) -- on the x after the carriage return
  local cursor = t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win),
    { { 2, { 'beta1', '2x' } }, { 3, { 'x', 'y', 'z' } } })
  t.eq({ 3, 1 }, cursor)
  t.eq({ 'alpha', 'beta1', '2x', 'x', 'y', 'z', 'gamma' }, lines())
  t.eq({ 3, 1 }, vim.api.nvim_win_get_cursor(win))
end)

t.test('the lines below a split carry the cursor down', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { '\ra', 'b' })
  vim.api.nvim_win_set_cursor(win, { 2, 0 })
  t.eq({ 3, 0 }, t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { '', 'a' } } }))
  t.eq({ '', 'a', 'b' }, lines())
end)

t.test('a carriage return Eclipse keeps in a CRLF stays at the end of the last part', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'x\ra\r' })
  t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { 'x', 'a' } } })
  t.eq({ 'x', 'a\r' }, lines())
end)

t.test('a line a key changed since the parts were read is left alone', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'a\rbc' })
  t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { 'a', 'b' } }, { 5, { 'p', 'q' } } })
  t.eq({ 'a\rbc' }, lines())
end)

-- The split must not be an undo step of its own: one u after the insert puts back the line from
-- before it, not the "x1\r2" that Eclipse would split again (a u that never gets past the split).
-- Example: A, Ctrl-R Ctrl-R a (the register holds "1\r2"), Esc, u. During the insert Neovim keeps
-- every change in the insert's undo step anyway; the split usually arrives after the Esc, though
-- (it is queued behind the keys), when the insert's step is closed.
t.test('one u undoes an insert together with the split made during it', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.bo.undolevels = 50
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'x' }) -- an undo step before the insert
  vim.fn.setreg('a', '1\r2')
  t.during('A<C-R><C-R>a', function()
    t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { 'x1', '2' } } })
  end)
  t.eq({ 'x1', '2' }, lines())
  t.type('u')
  t.eq({ 'x' }, lines())
end)

t.test('one u undoes an insert together with the split that arrived after its Esc', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.bo.undolevels = 50
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'x' })
  vim.fn.setreg('a', '1\r2')
  t.type('A<C-R><C-R>a<Esc>')
  t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { 'x1', '2' } } })
  t.eq({ 'x1', '2' }, lines())
  t.type('u')
  t.eq({ 'x' }, lines())
end)

-- Another buffer than the window's (the editor that asked is no longer the attached one): the split
-- and its undo join happen in that buffer, and the window's cursor is not touched.
t.test('a buffer not shown in the window is split and joined to its own last change', function()
  local win, other = vim.api.nvim_get_current_win(), vim.api.nvim_get_current_buf()
  vim.bo[other].undolevels = 50
  vim.api.nvim_buf_set_lines(other, 0, -1, true, { 'x' })
  vim.fn.setreg('a', '1\r2')
  t.type('A<C-R><C-R>a<Esc>') -- typed in one editor, which the user then leaves for another
  local shown = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_win_set_buf(win, shown)
  vim.api.nvim_buf_set_lines(shown, 0, -1, true, { 'shown' })
  vim.api.nvim_win_set_cursor(win, { 1, 3 })
  t.eq(nil, t.run('SPLIT_LINE_BREAKS', tostring(other), tostring(win), { { 1, { 'x1', '2' } } }))
  t.eq({ 'x1', '2' }, vim.api.nvim_buf_get_lines(other, 0, -1, true))
  t.eq({ 1, 3 }, vim.api.nvim_win_get_cursor(win))
  t.eq(shown, vim.api.nvim_win_get_buf(win))
  vim.api.nvim_buf_call(other, function() vim.cmd('silent undo') end)
  t.eq({ 'x' }, vim.api.nvim_buf_get_lines(other, 0, -1, true), 'the split went with the change')
end)

-- Outside an insert, after an undo, there is no change to join (Vim's E790): the split is then a
-- step of its own, and the script does not fail.
t.test('a split right after an undo still splits', function()
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  vim.bo.undolevels = 50
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'a' })
  t.type('ox<Esc>u')
  vim.api.nvim_buf_set_lines(buf, 0, -1, true, { 'p\rq' })
  t.type('ox<Esc>u') -- the last command is an undo: :undojoin would say E790
  t.run('SPLIT_LINE_BREAKS', tostring(buf), tostring(win), { { 1, { 'p', 'q' } } })
  t.eq({ 'p', 'q' }, lines())
end)
