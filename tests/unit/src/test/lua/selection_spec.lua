-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- FOLLOW_SELECTION: after a change of Eclipse's own (Move Lines), Neovim's visual selection is
-- Eclipse's again. Example: Vj on "three" and "four", moved one line down.

local t = ...
local ESC = string.char(27)

--- Selects with `keys` on line 3 of `lines`, then follows Eclipse's selection: its first and last
--- character and the place after it as { line, column }, no `last` for none, `upward` with the caret at the start.
local function follow(keys, eclipse, lines)
  vim.api.nvim_buf_set_lines(0, 0, -1, false, lines or { 'one', 'two', 'five', 'three', 'four', 'six' })
  vim.api.nvim_win_set_cursor(0, { 3, 0 })
  vim.cmd('normal! ' .. keys)
  local first, last, after = eclipse[1], eclipse[2] or eclipse[1], eclipse[3] or eclipse[1]
  return t.run('FOLLOW_SELECTION', '0', tostring(first[1]), tostring(first[2]), tostring(last[1]), tostring(last[2]),
    tostring(after[1]), tostring(after[2]), eclipse[2] ~= nil, eclipse.upward or false)
end

--- The mode, the end the selection was begun at, and the cursor; ends visual mode.
local function selection()
  local v, c = vim.fn.getpos('v'), vim.fn.getpos('.')
  local result = { vim.fn.mode(), v[2], v[3], c[2], c[3] }
  vim.cmd('normal! ' .. ESC)
  return result
end

local MOVED = { { 4, 0 }, { 5, 3 }, { 5, 4 } } -- "three" and "four"

t.test('a V and a v selection take both of Eclipse\'s ends', function()
  t.eq({ 5, 3 }, follow('Vj', MOVED))
  t.eq({ 'V', 4, 1, 5, 4 }, selection())
  t.eq({ 5, 2 }, follow('vj', { { 4, 1 }, { 5, 2 }, { 5, 3 } }))
  t.eq({ 'v', 4, 2, 5, 3 }, selection())
end)

t.test('a selection made upward keeps its cursor at the top', function()
  t.eq({ 4, 0 }, follow('jVk', { MOVED[1], MOVED[2], MOVED[3], upward = true }))
  t.eq({ 'V', 5, 4, 4, 1 }, selection())
end)

t.test('a block, or nothing selected in Eclipse, ends visual mode', function()
  t.eq(false, follow(string.char(22) .. 'j', MOVED))
  t.eq({ 'n', 4, 1, 4, 1 }, selection())
  t.eq(false, follow('Vj', { { 2, 0 } }))
  t.eq({ 'n', 2, 1, 2, 1 }, selection())
end)

t.test("with 'selection' exclusive the end is the place after the last character", function()
  vim.o.selection = 'exclusive'
  follow('vl', { { 4, 0 }, { 4, 1 }, { 4, 2 } })
  vim.cmd('normal! d')
  t.eq('ree', vim.fn.getline(4))
  follow('vj', { { 4, 0 }, { 4, 4 }, { 4, 5 } }) -- to the end of the line
  vim.cmd('normal! d')
  t.eq('', vim.fn.getline(4))
  vim.o.selection = 'inclusive'
end)

-- Eclipse marks no character of an empty line: its selection of V on lines 3 and 4 ends at line 4's start.
t.test('an empty line at the end of a V selection, stays selected, one alone does not', function()
  local lines = { 'one', 'two', 'five', '', 'six' }
  follow('Vj', { { 3, 0 }, { 3, 4 }, { 4, 0 } }, lines)
  vim.cmd('normal! d')
  t.eq({ 'one', 'two', 'six' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  follow('V', { { 3, 0 }, { 3, 4 }, { 4, 0 } }, lines)
  vim.cmd('normal! d')
  t.eq({ 'one', 'two', '', 'six' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'V on one line has only that')
  t.eq(false, follow('jV', { { 4, 0 } }, lines), 'as after a Cut of the whole line')
  t.eq('n', selection()[1])
end)
