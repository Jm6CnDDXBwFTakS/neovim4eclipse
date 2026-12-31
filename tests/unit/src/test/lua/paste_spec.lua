-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.PASTE_IN_INSERT: Eclipse's Paste into an insert Neovim types, also with a plug-in's vim.paste in the way.

local t = ...

local TEXT = 'P\r\nQ\rR\nS'

local function lines()
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

-- Pastes behind the "x" of an insert before "ab". Returns the script's answer and the lines.
local function paste(override)
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'ab' })
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  local original, answer = vim.paste, nil
  if override then
    vim.paste = override(original)
  end
  local ok, err = pcall(function()
    answer = t.during('ix', function() return { pcall(t.run, 'PASTE_IN_INSERT', TEXT) } end)
  end)
  vim.paste = original
  assert(ok, err)
  return answer, lines()
end

t.test('the text goes in at the cursor, with a line break for a CRLF, a CR and an LF', function()
  local answer, text = paste()
  t.eq({ true }, answer)
  t.eq({ 'xP', 'Q', 'R', 'Sab' }, text)
end)

t.test('if vim.paste fails the text goes in the same way, and the answer says why', function()
  local answer, text = paste(function() return function() error('no paste') end end)
  t.eq(true, answer[1])
  t.eq(true, answer[2]:find('no paste', 1, true) ~= nil, answer[2])
  t.eq({ 'xP', 'Q', 'R', 'Sab' }, text)
end)

t.test('if vim.paste inserts the text and fails then, it is there once', function()
  local _, text = paste(function(original)
    return function(...) original(...) error('too late') end
  end)
  t.eq({ 'xP', 'Q', 'R', 'Sab' }, text)
end)

t.test('if vim.paste changes something else and fails, the text goes in', function()
  local _, text = paste(function()
    return function() vim.api.nvim_buf_set_lines(0, -1, -1, false, { 'P', 'S' }) error('no paste') end
  end)
  t.eq({ 'xP', 'Q', 'R', 'Sab', 'P', 'S' }, text)
end)

t.test('if the same text stood before the cursor already, a failed vim.paste did not put it there', function()
  t.setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abab' })
  vim.api.nvim_win_set_cursor(0, { 1, 2 })
  local original = vim.paste
  vim.paste = function()
    vim.api.nvim_buf_set_lines(0, -1, -1, false, { 'other' })
    error('no paste')
  end
  local ok, err = pcall(t.during, 'i', function() return t.run('PASTE_IN_INSERT', 'ab') end)
  vim.paste = original
  assert(ok, err)
  t.eq({ 'ababab', 'other' }, lines())
end)

t.test('if vim.paste goes to another buffer and fails, the script fails, and Eclipse pastes', function()
  local before = vim.api.nvim_get_current_buf()
  local answer, text = paste(function()
    return function() vim.cmd('enew!') error('no paste') end
  end)
  vim.cmd('buffer! ' .. before)
  t.eq(false, answer[1])
  t.eq({ '' }, text)
end)

t.test('in a buffer that is not modifiable the script fails', function()
  local answer, text = paste(function()
    return function() vim.bo.modifiable = false error('no paste') end
  end)
  vim.bo.modifiable = true
  t.eq(false, answer[1])
  t.eq({ 'xab' }, text)
end)
