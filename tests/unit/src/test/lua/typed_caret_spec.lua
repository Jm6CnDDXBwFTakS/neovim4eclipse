-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.TYPED_CARET (core/lua/typed_caret.lua): whether a plug-in moved the cursor as it ended an
-- insert Eclipse types. EditorEndToEndTest runs it with the editor.
local t = ...

local function lines(...)
  if select('#', ...) > 0 then
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { ... })
  end
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

local function cursor()
  return vim.api.nvim_win_get_cursor(0)
end

--- An insert in which Eclipse's caret was last placed at line, col, then `keys`, as a plug-in feeds them.
--- Returns whether the cursor was moved.
local function after_insert(line, col, keys)
  t.during('i', function() t.run('PLACE_TYPED_CARET', 0, line, col, false, false) end)
  t.type(keys)
  return t.run('TYPED_CARET_MOVED', 0)
end

local function setup()
  t.setup()
  t.run('TYPED_CARET')
end

t.test('the end of an insert alone is no move of the cursor', function()
  setup()
  for _, case in ipairs({
    { 'alpha', 0 }, { 'alpha', 3 },
    { 'alpha', 9 }, -- typed at the end: Neovim's line is shorter
    { 'aé', 3 }, { 'ae\u{301}', 4 }, -- one character, of two and of three bytes
    { '日本語', 5 }, { '日本語', 4 }, { 'a“b”', 2 }, { '😀x', 3 }, -- typed before: inside a character of Neovim's line
    { '', 0 },
  }) do
    lines(case[1], 'beta')
    t.eq(false, after_insert(1, case[2], ''), vim.inspect(case))
    t.eq(false, after_insert(1, case[2], 'a<Esc>'), 'and of the next at the same place: ' .. vim.inspect(case))
  end
end)

t.test('a cursor moved elsewhere is a move, on the same line number too', function()
  setup()
  for _, keys in ipairs({ 'j', 'o<Esc>', 'O<Esc>', '$', '0', 'G' }) do
    lines('alpha', 'beta')
    t.eq(true, after_insert(1, 3, keys), keys)
  end
end)

t.test('lines a plug-in adds or removes above move the cursor and the mark alike', function()
  setup()
  lines('top', 'alpha', 'beta')
  vim.api.nvim_win_set_cursor(0, { 2, 0 })
  t.during('i', function() t.run('PLACE_TYPED_CARET', 0, 2, 0, false, false) end)
  vim.api.nvim_buf_set_lines(0, 1, 1, false, { 'a', 'b' })
  t.eq({ 4, 0 }, cursor())
  t.eq(false, t.run('TYPED_CARET_MOVED', 0))
  vim.api.nvim_buf_set_lines(0, 0, 2, false, {})
  t.eq(false, t.run('TYPED_CARET_MOVED', 0))
end)

t.test('a formatter that writes the whole buffer anew moves no cursor', function()
  setup()
  for _, line in ipairs({ 1, 2 }) do
    lines('alpha', 'beta', 'gamma')
    vim.api.nvim_win_set_cursor(0, { line, 0 })
    t.during('i', function() t.run('PLACE_TYPED_CARET', 0, line, 2, false, false) end)
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'alpha', 'beta', 'GAMMA' })
    t.eq(false, t.run('TYPED_CARET_MOVED', 0), 'line ' .. line)
  end
end)

t.test('without a caret placed in the buffer nothing is a move', function()
  setup()
  vim.cmd.enew()
  lines('alpha', 'beta')
  vim.api.nvim_win_set_cursor(0, { 2, 1 })
  t.eq(false, t.run('TYPED_CARET_MOVED', 0))
  t.eq(false, t.run('KEEP_MOVED_CURSOR', 2))
end)

t.test('a caret past the last line goes to its end', function()
  setup()
  lines('alpha', 'beta')
  t.during('i', function()
    t.eq({ 2, 4 }, t.run('PLACE_TYPED_CARET', 0, 3, 0, false, false))
    t.eq({ 2, 4 }, cursor())
  end)
end)

t.test('a caret move sent in an insert that ended does not undo a move of the cursor', function()
  setup()
  local function place(again, ended)
    lines('alpha', 'beta')
    after_insert(1, 2, 'j')
    t.run('PLACE_TYPED_CARET', 0, 1, 3, again, ended)
    return cursor()[1]
  end
  t.eq(2, place(true, true))
  t.eq(2, place(true, false), 'Eclipse has not heard of the end: the mode says so')
  t.eq(1, place(false, true), 'the mark is of another insert')

  lines('alpha', 'beta')
  after_insert(1, 2, '')
  t.run('PLACE_TYPED_CARET', 0, 1, 4, true, true)
  t.eq({ 1, 4 }, cursor(), 'the plug-in moved nothing')
  t.during('i', function()
    t.run('PLACE_TYPED_CARET', 0, 1, 1, false, false)
    vim.api.nvim_win_set_cursor(0, { 2, 0 })
    t.run('PLACE_TYPED_CARET', 0, 1, 2, true, false)
    t.eq({ 1, 2 }, cursor(), 'while the insert goes on, the caret decides')
  end)
end)

-- Eclipse typed; then the plug-in's keys; then the typed text is written, as a push does.
t.test('a moved cursor stays on its character once the typed text is there', function()
  setup()
  for _, case in ipairs({
    -- keys, the first line written, the cursor in Normal mode after it
    { '$', 'ABalpha', { 1, 6 } },
    { 'A<Esc>', 'ABalpha', { 1, 6 } },
    { '$', 'alABpha', { 1, 6 } },
    { '0', 'alABpha', { 1, 0 } },
    { '$', 'alp', { 1, 2 } }, -- Backspace was typed
    { 'j', 'alABpha', { 2, 2 } },
  }) do
    lines('alpha', 'beta')
    t.eq(true, after_insert(1, 3, case[1]), case[1])
    vim.api.nvim_buf_set_lines(0, 0, 1, false, { case[2] })
    t.eq(true, t.run('KEEP_MOVED_CURSOR', 1), case[1])
    t.eq(case[3], cursor(), case[1] .. ' ' .. case[2])
    t.eq(false, t.run('KEEP_MOVED_CURSOR', 1), 'once')
  end
end)

t.test('a cursor moved within the line below a typed line break belongs at the caret', function()
  setup()
  lines('alpha', 'beta', 'gamma')
  t.eq(true, after_insert(2, 0, '$')) -- "AB", Enter: the caret is on "alpha", line 2 by now; Neovim's is "beta"
  vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'AB' })
  t.eq(false, t.run('KEEP_MOVED_CURSOR', 2))

  lines('alpha', 'beta', 'gamma')
  t.eq(true, after_insert(2, 0, 'G')) -- another line: the plug-in's choice
  vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'AB' })
  t.eq(true, t.run('KEEP_MOVED_CURSOR', 2))
  t.eq('gamma', vim.api.nvim_get_current_line())
end)

t.test('placing the caret changes no text, so an undo has nothing of it', function()
  setup()
  lines('alpha', 'beta')
  local before = vim.api.nvim_buf_get_changedtick(0)
  t.during('i', function() t.run('PLACE_TYPED_CARET', 0, 1, 2, false, false) end)
  t.eq(before, vim.api.nvim_buf_get_changedtick(0))
end)
