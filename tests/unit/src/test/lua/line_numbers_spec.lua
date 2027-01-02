-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.LINE_NUMBERS: how each window numbers its lines, and in which colors, sent to the
-- editors that draw the numbers (editor/LineNumberColumn). How the Java side reads it is
-- LineNumbersTest; a real editor's column is LineNumbersEndToEndTest.

local t = ...

--- The windows and the colors of the last notification.
local function last()
  local sent = t.sent('eclipse_line_numbers')
  return sent[#sent][1], sent[#sent][2], #sent
end

--- Runs `change`, and waits for the one notification it causes.
local function after(change)
  local _, _, before = last()
  change()
  t.wait_for('eclipse_line_numbers', function() return #t.sent('eclipse_line_numbers') > before end)
  local windows, colors, now = last()
  t.eq(before + 1, now, 'one notification')
  return windows, colors
end

local function cmd(command)
  return function() vim.cmd(command) end
end

t.test('the options init.lua set are sent at the start, and again when one changes', function()
  vim.o.relativenumber = true
  t.run('LINE_NUMBERS')
  local win = vim.api.nvim_get_current_win()
  t.eq({ { win, false, true, 4, false } }, (last()))
  t.eq({ { win, true, true, 4, false } }, (after(cmd('set number'))))
  t.eq({ { win, true, true, 6, false } }, (after(cmd('set numberwidth=6'))))
  t.eq({ { win, false, false, 6, false } }, (after(cmd('set nonumber norelativenumber'))), 'two options, one notification')
end)

t.test('every window has its own, and one that closed is gone', function()
  t.run('LINE_NUMBERS')
  local first = vim.api.nvim_get_current_win()
  local buf = vim.api.nvim_create_buf(true, false)
  local second
  after(function() second = vim.api.nvim_tabpage_get_win(vim.api.nvim_open_tabpage(buf, true, {})) end)
  -- The option of a window that is not the current one, as plug-ins set it.
  local windows = after(function() vim.wo[first].number = true end)
  table.sort(windows, function(a, b) return a[1] < b[1] end)
  t.eq({ { first, true, false, 4, false }, { second, false, false, 4, false } }, windows)
  t.eq({ { first, true, false, 4, false } }, (after(cmd('tabclose'))))
end)

t.test('a floating window is not sent: no editor shows one', function()
  t.run('LINE_NUMBERS')
  local win = vim.api.nvim_get_current_win()
  vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), true, { relative = 'editor', row = 1, col = 1, width = 9, height = 2 })
  vim.wo.number = true
  vim.cmd('wincmd p')
  t.eq({ { win, false, false, 5, false } }, (after(cmd('set numberwidth=5'))))
end)

-- Neovim draws the cursor's line in CursorLineNr only with 'cursorline' and number or both in 'cursorlineopt'.
t.test('CursorLineNr as cursorline and cursorlineopt say', function()
  t.run('LINE_NUMBERS')
  local function look(windows) return windows[1][5] end
  t.eq(true, look((after(cmd('set cursorline')))), 'both is the default')
  t.eq(false, look((after(cmd('set cursorlineopt=line')))))
  t.eq(true, look((after(cmd('set cursorlineopt=screenline,number')))))
  t.eq(false, look((after(cmd('set nocursorline')))))
end)

t.test('the colors are the colorscheme\'s, a link followed, reverse swapped', function()
  t.run('LINE_NUMBERS')
  local function scheme()
    vim.api.nvim_set_hl(0, 'LineNr', { fg = 0x112233, bg = 0x445566, italic = true })
    vim.api.nvim_set_hl(0, 'LineNrAbove', { link = 'LineNr' })
    vim.api.nvim_set_hl(0, 'LineNrBelow', { fg = 0x010203, bg = 0x0a0b0c, reverse = true })
    vim.api.nvim_set_hl(0, 'CursorLineNr', { bold = true })
    vim.api.nvim_exec_autocmds('ColorScheme', {}) -- as :colorscheme does at its end
  end
  local _, colors = after(scheme)
  t.eq({ { 0x112233, 0x445566, false, true }, { 0x112233, 0x445566, false, true },
         { 0x0a0b0c, 0x010203, false, false }, { -1, -1, true, false } }, colors)
end)

-- Chosen for Neovim's background, not Eclipse's: the editor takes Eclipse's own color for line numbers.
for _, background in ipairs({ 'dark', 'light' }) do
  t.test('the built-in gray is sent as no color, a colorscheme\'s own as it is: ' .. background, function()
    vim.o.background = background
    t.run('LINE_NUMBERS')
    t.eq({ { -1, -1, false, false }, { -1, -1, false, false }, { -1, -1, false, false }, { -1, -1, true, false } },
      select(2, last()))
    local _, colors = after(function()
      vim.api.nvim_set_hl(0, 'LineNrAbove', { fg = 0x112233 })
      vim.cmd('doautocmd ColorScheme')
    end)
    t.eq({ { -1, -1, false, false }, { 0x112233, -1, false, false } }, { colors[1], colors[2] })
  end)
end

t.test('a set no event tells of is sent at the next SafeState', function()
  t.run('LINE_NUMBERS')
  local win = vim.api.nvim_get_current_win()
  -- As in many configs, on InsertEnter and InsertLeave: an autocommand without `nested`.
  vim.api.nvim_create_autocmd('User', { pattern = 'Toggle', command = 'set relativenumber' })
  vim.cmd('doautocmd User Toggle')
  local _, _, before = last()
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.eq({ { win, false, true, 4, false } }, (last()))
  vim.cmd('highlight LineNr guifg=#112233')
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.eq(0x112233, select(2, last())[1][1])
  vim.api.nvim_exec_autocmds('SafeState', {})
  t.eq(before + 2, select(3, last()), 'nothing new, nothing sent')
end)

t.test('an event that changes nothing sends nothing', function()
  t.run('LINE_NUMBERS')
  local _, _, before = last()
  vim.cmd('doautocmd WinEnter')
  vim.cmd('set nonumber')
  local done = false
  vim.schedule(function() done = true end) -- behind the one the events scheduled
  t.wait_for('the scheduled send', function() return done end)
  t.eq(before, select(3, last()))
end)
