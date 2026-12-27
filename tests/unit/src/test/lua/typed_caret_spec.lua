-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.TYPED_CARET (core/lua/typed_caret.lua): whether a plug-in moved the cursor as it ended an
-- insert Eclipse types. insert_end_spec.lua and EditorEndToEndTest use it as an insert ends.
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

local function caret()
  return package.loaded['neovim4eclipse.typed_caret']
end

--- An insert in which Eclipse's caret was last placed at line, col, then `move` runs, as a plug-in does before it
--- ends the insert. Returns whether the cursor was moved, asked while the insert goes on.
local function after_insert(line, col, move)
  local moved
  t.during('i', function()
    t.run('PLACE_TYPED_CARET', 0, line, col)
    if move then
      move()
    end
    moved = caret().moved()
  end)
  return moved
end

local function normal(keys)
  return function() vim.cmd('normal! ' .. keys) end
end

local function setup()
  t.setup()
  t.run('TYPED_CARET')
end

t.test('a caret placed is no move of a plug-in, nor is a :normal that leaves it there', function()
  setup()
  for _, case in ipairs({
    { 'alpha', 0 }, { 'alpha', 3 },
    { 'alpha', 9 }, -- typed at the end: Neovim's line is shorter
    { 'aé', 3 }, { 'ae\u{301}', 4 }, -- one character, of two and of three bytes
    { '日本語', 5 }, { '日本語', 4 }, { 'a“b”', 2 }, { '😀x', 3 }, -- typed before: inside a character of Neovim's line
    { '', 0 },
  }) do
    lines(case[1], 'beta')
    t.eq(false, after_insert(1, case[2]), vim.inspect(case))
    t.eq(false, after_insert(1, case[2], normal('zz')), vim.inspect(case))
  end
end)

t.test('a cursor moved elsewhere is a move, on the same line too', function()
  setup()
  for _, keys in ipairs({ 'j', '$', '0', 'G' }) do
    lines('alpha', 'beta')
    t.eq(true, after_insert(1, 3, normal(keys)), keys)
  end
end)

t.test('lines a plug-in adds or removes above move the cursor and the mark alike', function()
  setup()
  lines('top', 'alpha', 'beta')
  t.eq(false, after_insert(2, 0, function()
    vim.api.nvim_buf_set_lines(0, 1, 1, false, { 'a', 'b' })
    t.eq({ 4, 0 }, cursor())
    t.eq(false, caret().moved())
    vim.api.nvim_buf_set_lines(0, 0, 2, false, {})
  end))
end)

t.test('a formatter that writes the whole buffer anew moves no cursor', function()
  setup()
  for _, line in ipairs({ 1, 2 }) do
    lines('alpha', 'beta', 'gamma')
    t.eq(false, after_insert(line, 2, function()
      vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'alpha', 'beta', 'GAMMA' })
    end), 'line ' .. line)
  end
end)

t.test('without a caret placed in the insert nothing is a move', function()
  setup()
  lines('alpha', 'beta')
  after_insert(1, 1)
  vim.api.nvim_win_set_cursor(0, { 2, 1 })
  t.during('i', function()
    t.eq(false, caret().moved(), 'the mark is of the insert before')
    t.eq(false, caret().keep(2))
  end)
end)

t.test('a caret past the last line goes to its end', function()
  setup()
  lines('alpha', 'beta')
  t.during('i', function()
    t.eq({ 2, 4 }, t.run('PLACE_TYPED_CARET', 0, 3, 0))
    t.eq({ 2, 4 }, cursor())
  end)
end)

-- Such a move is on its way as the insert ends; the caret came with the typed text by then.
t.test('a caret move that comes after the insert, or while its text is asked for, does nothing if text was typed', function()
  setup()
  lines('alpha', 'beta')
  t.during('i', function()
    t.run('PLACE_TYPED_CARET', 0, 1, 2)
    vim.api.nvim_win_set_cursor(0, { 2, 0 })
    caret().hold()
    t.eq({ 2, 0 }, t.run('PLACE_TYPED_CARET', 0, 1, 3))
    t.eq(true, caret().moved())
    caret().release(true)
    t.eq({ 2, 0 }, cursor())
  end)
  vim.api.nvim_win_set_cursor(0, { 2, 0 })
  t.eq({ 2, 0 }, t.run('PLACE_TYPED_CARET', 0, 1, 3))
  t.eq({ 2, 0 }, cursor())
end)

-- No caret came then, so a click of the user's would be lost.
t.test('with nothing typed such a move counts', function()
  setup()
  lines('alpha', 'beta')
  t.during('i', function()
    caret().hold()
    t.eq({ 1, 0 }, t.run('PLACE_TYPED_CARET', 0, 2, 3), 'not while Neovim asks')
    caret().release(false)
    t.eq({ 2, 3 }, cursor())
  end)
  t.type('<Esc>')
  t.eq({ 1, 3 }, t.run('PLACE_TYPED_CARET', 0, 1, 3))
  t.eq({ 1, 3 }, cursor())
end)

-- Eclipse typed; then the plug-in moved the cursor; then the typed text is written, as insert_end.lua does.
t.test('a moved cursor stays on its character once the typed text is there', function()
  setup()
  for _, case in ipairs({
    -- keys, the first line written, the cursor after it
    { '$', 'ABalpha', { 1, 6 } },
    { '$', 'alABpha', { 1, 6 } },
    { '0', 'alABpha', { 1, 0 } },
    { '$', 'alp', { 1, 2 } }, -- Backspace was typed
    { 'j', 'alABpha', { 2, 3 } },
  }) do
    lines('alpha', 'beta')
    t.during('i', function()
      t.run('PLACE_TYPED_CARET', 0, 1, 3)
      vim.cmd('normal! ' .. case[1])
      t.eq(true, caret().moved(), case[1])
      vim.api.nvim_buf_set_lines(0, 0, 1, false, { case[2] })
      t.eq(true, caret().keep(1), case[1])
      t.eq(case[3], cursor(), case[1] .. ' ' .. case[2])
      t.eq(false, caret().keep(1), 'once')
    end)
  end
end)

t.test('a cursor moved within the line below a typed line break belongs at the caret', function()
  setup()
  for keys, kept in pairs({ ['$'] = false, G = true }) do -- G: another line, the plug-in's choice
    lines('alpha', 'beta', 'gamma')
    t.during('i', function() -- "AB", Enter: the caret is on "alpha", line 2 by now; Neovim's is "beta"
      t.run('PLACE_TYPED_CARET', 0, 2, 0)
      vim.cmd('normal! ' .. keys)
      t.eq(true, caret().moved())
      vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'AB' })
      t.eq(kept, caret().keep(2), keys)
      t.eq(kept and 'gamma' or 'beta', vim.api.nvim_get_current_line())
    end)
  end
end)

t.test('placing the caret changes no text, so an undo has nothing of it', function()
  setup()
  lines('alpha', 'beta')
  local before = vim.api.nvim_buf_get_changedtick(0)
  after_insert(1, 2)
  t.eq(before, vim.api.nvim_buf_get_changedtick(0))
end)
