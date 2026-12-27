-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.INSERT_END (core/lua/insert_end.lua): the text Eclipse typed is in Neovim as a plug-in ends the
-- insert, before any handler runs. Eclipse's side is answered here; EditorEndToEndTest has the real one.
local t = ...

local function lines()
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

local function setup()
  t.setup()
  t.run('TYPED_CARET')
  t.run('DOT_REPEAT')
  t.run('INSERT_END', t.script('SET_LINES_MARKED'))
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'alpha', 'beta', 'gamma' })
end

--- An insert at rest at the start of the buffer, Eclipse's caret at `caret` ({ line, col }), whose text Eclipse answers
--- with `typed` ({ lines, line, col, keys }, or nil), and which ends as `stop` does.
local function insert(caret, typed, stop)
  t.forget()
  t.answer('eclipse_typed_text', function(...)
    t.asked = { ... }
    return typed or vim.NIL
  end)
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  t.during('i', function()
    vim.api.nvim_exec_autocmds('SafeState', {})
    t.run('PLACE_TYPED_CARET', 0, caret[1], caret[2])
    if stop then
      stop()
    end
    vim.cmd.stopinsert()
  end)
end

t.test('the typed text is there before the handlers of the insert\'s end', function()
  setup()
  local seen = {}
  for _, event in ipairs({ 'InsertLeavePre', 'InsertLeave' }) do
    vim.api.nvim_create_autocmd(event, { callback = function() seen[#seen + 1] = lines()[1] end })
  end
  insert({ 1, 2 }, { { 'ABalpha', 'beta', 'gamma' }, 1, 2, '' })
  t.eq({ 'ABalpha', 'ABalpha' }, seen)
  t.eq({ 'ABalpha', 'beta', 'gamma' }, lines())
  t.eq({ 1, 1 }, vim.api.nvim_win_get_cursor(0), "one to the left of Eclipse's caret, as Esc leaves it")
  t.eq({ vim.api.nvim_get_current_win(), vim.api.nvim_get_current_buf(), false }, t.asked)
  t.eq({ { true, '' } }, t.sent('eclipse_typed_text_written'))
  -- Eclipse's own change must not come back to the document.
  local buf = vim.api.nvim_get_current_buf()
  t.eq({ { buf, true }, { buf, false } }, t.sent('eclipse_echo'))
  vim.cmd.undo()
  t.eq('alpha', lines()[1], 'one undo takes the insert back')
end)

t.test('nothing is written when Eclipse has nothing to give, or does not answer', function()
  setup()
  insert({ 1, 0 }, nil)
  t.answer('eclipse_typed_text', function() error('the session closed') end)
  t.during('i', function() vim.api.nvim_exec_autocmds('SafeState', {}) end)
  t.eq({ 'alpha', 'beta', 'gamma' }, lines())
  t.eq({}, t.sent('eclipse_typed_text_written'))
  t.eq('n', vim.api.nvim_get_mode().mode)
end)

t.test('a cursor the plug-in moved before it ended the insert stays', function()
  setup()
  insert({ 1, 2 }, { { 'ABalpha', 'beta', 'gamma' }, 1, 2, '' }, function() vim.api.nvim_win_set_cursor(0, { 3, 2 }) end)
  t.eq({ 3, 1 }, vim.api.nvim_win_get_cursor(0))
end)

-- Neovim carries out what Eclipse sent before while it waits for the answer.
t.test('a caret move on its way does not undo that', function()
  setup()
  t.forget()
  t.answer('eclipse_typed_text', function()
    t.run('PLACE_TYPED_CARET', 0, 1, 1)
    return { { 'ABalpha', 'beta', 'gamma' }, 1, 2, '' }
  end)
  t.during('i', function()
    vim.api.nvim_exec_autocmds('SafeState', {})
    t.run('PLACE_TYPED_CARET', 0, 1, 0)
    vim.api.nvim_win_set_cursor(0, { 3, 2 })
    vim.cmd.stopinsert()
  end)
  t.eq({ 3, 1 }, vim.api.nvim_win_get_cursor(0))
end)

t.test('text that cannot be written is told, and the insert ends', function()
  setup()
  local set = vim.api.nvim_buf_set_lines
  vim.api.nvim_buf_set_lines = function() error('E21: no', 0) end
  insert({ 1, 2 }, { { 'ABalpha', 'beta', 'gamma' }, 1, 2, '' })
  vim.api.nvim_buf_set_lines = set
  t.eq({ { false, 'E21: no' } }, t.sent('eclipse_typed_text_written'))
  t.eq('n', vim.api.nvim_get_mode().mode)
end)

t.test('the keys go to the repeat only when the text was written', function()
  setup()
  local expected = {}
  package.loaded['neovim4eclipse.dot_repeat'].expect = function(keys) expected[#expected + 1] = keys end
  insert({ 1, 2 }, { { 'ABalpha', 'beta', 'gamma' }, 1, 2, 'AB' })
  insert({ 1, 2 }, { { 'ABalpha', 'beta', 'gamma' }, 1, 2, '' }) -- nothing `.` could repeat
  t.eq({ 'AB' }, expected)
end)
