-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Neovim's window follows the editor (docs/design/VIEWPORT.md): LuaScripts.VIEWPORT (the module),
-- VIEWPORT_OVERHEAD (what the screen has besides the window's text) and SET_WRAP
-- ('wrap' and 'linebreak' from Eclipse's word wrap, D2 and D7). The grid size itself is
-- ViewportSizeTest; nvim_ui_try_resize needs an attached UI, so it is tested through the session
-- (NeovimSessionIntegrationTest).

local t = ...

--- The viewport module, installed as the session does: SETUP (the channel), then VIEWPORT.
local function start()
  t.setup()
  t.run('VIEWPORT')
  t.forget()
end

--- SET_WRAP as the session sends it: the buffer number and "1" or "0", as strings.
local function wrap(on)
  t.run('SET_WRAP', tostring(vim.api.nvim_get_current_buf()), on and '1' or '0')
end

local function wo(name)
  return vim.api.nvim_get_option_value(name, { scope = 'local', win = 0 })
end

local function messages()
  return vim.api.nvim_exec2('messages', { output = true }).output
end

t.test('the overhead is the status line rows and the number columns, as the user has them', function()
  start()
  -- Without a UI the command line keeps its row (with the plug-in's, ext_messages, 'cmdheight'
  -- is 0), so the rows are compared with laststatus=0, where only the command line is left.
  vim.o.laststatus = 0
  local base = t.run('VIEWPORT_OVERHEAD')
  t.eq(vim.o.lines - vim.fn.winheight(0), base[1], '&lines - winheight(0)')
  t.eq(0, base[2], 'no number column')
  vim.o.laststatus = 2
  t.eq({ base[1] + 1, 0 }, t.run('VIEWPORT_OVERHEAD'), 'the status line takes a row')
  vim.wo.number = true
  t.eq({ base[1] + 1, 4 }, t.run('VIEWPORT_OVERHEAD'), "set number: 'numberwidth' 4, three digits and a space")
end)

t.test("word wrap on sets 'linebreak' and turns off breakindent and showbreak; off gives the user's back", function()
  start()
  vim.wo.breakindent = true
  vim.wo.showbreak = '>> '
  wrap(true)
  t.eq(true, wo('wrap'))
  t.eq(true, wo('linebreak'), 'Eclipse breaks at words')
  t.eq(false, wo('breakindent'), 'Eclipse does not indent the wrapped part')
  t.eq('NONE', wo('showbreak'), 'nor marks it')
  wrap(false)
  t.eq(false, wo('wrap'))
  t.eq(false, wo('linebreak'))
  t.eq(true, wo('breakindent'), "the user's own value")
  t.eq('>> ', wo('showbreak'))
end)

t.test('what Eclipse sets is not sent back; a :set wrap typed in Neovim is', function()
  start()
  wrap(true)
  wrap(false)
  t.eq({}, t.sent('eclipse_wrap'), 'no echo')
  t.type(':set wrap<CR>')
  t.eq({ { vim.api.nvim_get_current_buf(), true, vim.api.nvim_get_current_win() } }, t.sent('eclipse_wrap'))
  t.eq(true, wo('linebreak'), 'wrap from Neovim breaks at words too')
  t.type(':set nowrap<CR>')
  t.eq({ vim.api.nvim_get_current_buf(), false, vim.api.nvim_get_current_win() }, t.sent('eclipse_wrap')[2])
end)

t.test("'nolinebreak' while wrap is on is set back, with a message only the first time", function()
  start()
  wrap(true)
  t.type(':set nolinebreak<CR>')
  t.eq(true, wo('linebreak'), 'set back')
  t.ok(messages():find("'linebreak' stays as it is while word wrap is on", 1, true), messages())
  vim.cmd('messages clear')
  t.type(':set breakindent<CR>')
  t.eq(false, wo('breakindent'), 'set back again')
  t.eq('', messages(), 'silently: a filetype plug-in would otherwise show it for every file')
  wrap(false)
  t.eq(false, wo('linebreak'), 'what the user asked for applies once wrap is off')
  t.eq(true, wo('breakindent'))
end)

t.test('a modeline that sets nolinebreak is set back too', function()
  start()
  local file = vim.fn.tempname() .. '.txt'
  vim.fn.writefile({ 'text', 'vim: set nolinebreak:' }, file)
  vim.o.modeline = true
  wrap(true)
  vim.cmd.edit(file)
  -- The window's local values come along to the new buffer; the modeline then runs OptionSet.
  t.eq(true, wo('wrap'))
  t.eq(true, wo('linebreak'), 'OptionSet fires for a modeline, so it is set back')
end)

t.test("a floating window keeps its own 'wrap', 'linebreak' and 'breakindent', and Eclipse is not told", function()
  start()
  wrap(true) -- the editor's word wrap is on: the float is still left alone
  -- As a hover or diagnostic float sets its options: 'wrap', then 'linebreak' and 'breakindent'.
  local buf = vim.lsp.util.open_floating_preview({ 'a long line of hover text' }, 'plaintext')
  local float = vim.iter(vim.api.nvim_list_wins()):find(function(w)
    return vim.api.nvim_win_get_buf(w) == buf
  end)
  vim.wo[float].linebreak = true
  vim.wo[float].breakindent = true
  t.eq(true, vim.wo[float].breakindent, 'the float kept its breakindent')
  t.eq(nil, vim.w[float].neovim4eclipse_saved, 'nothing kept for the float')
  t.eq({}, t.sent('eclipse_wrap'))
  t.ok(not messages():find('stays as it is'), 'no message')
end)

t.test('an option that changes the overhead tells Eclipse once per batch', function()
  start()
  t.type(':set number relativenumber<CR>')
  t.wait_for('the notification', function()
    return #t.sent('eclipse_viewport') > 0
  end)
  t.eq({ {} }, t.sent('eclipse_viewport'), 'two options, one notification')
end)

t.test('SET_WRAP leaves the window alone when it shows another buffer by now', function()
  start()
  vim.o.wrap = false -- global and local: Neovim's default is wrap, and a new buffer gets the global value
  local first = vim.api.nvim_get_current_buf()
  vim.api.nvim_buf_set_lines(first, 0, -1, false, { 'text' }) -- :enew would reuse an empty buffer
  vim.cmd.enew()
  t.ok(vim.api.nvim_get_current_buf() ~= first, 'another buffer')
  t.run('SET_WRAP', tostring(first), '1')
  t.eq(false, wo('wrap'))
end)

-- ---- the top line (commit 2: Neovim's window scrolls, the editor follows) ----

--- A buffer of `count` lines, "line 1" to "line {count}", with the cursor on line `cursor`.
local function long_buffer(count, cursor)
  local lines = {}
  for i = 1, count do
    lines[i] = 'line ' .. i
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, lines)
  vim.api.nvim_win_set_cursor(0, { cursor, 0 })
end

--- SET_TOPLINE as the session sends it: the buffer number and the 1-based line, as strings.
local function topline(line, buf)
  t.run('SET_TOPLINE', tostring(buf or vim.api.nvim_get_current_buf()), tostring(line), 'keep')
end

t.test("SET_TOPLINE scrolls the window to the editor's top line and keeps the cursor", function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 50)
  topline(40)
  t.eq(40, vim.fn.line('w0'), 'H now goes to line 40, as in the editor')
  t.eq(50, vim.fn.line('.'), 'the cursor stays')
end)

t.test('SET_TOPLINE cannot hide the cursor: Neovim keeps it on the screen', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 1)
  topline(100)
  t.eq(1, vim.fn.line('.'))
  t.eq(1, vim.fn.line('w0'), 'clamped; WinScrolled would report what Neovim chose')
end)

t.test("SET_TOPLINE leaves another buffer's window alone", function()
  start()
  long_buffer(200, 1)
  local other = vim.api.nvim_get_current_buf()
  vim.cmd.enew()
  long_buffer(200, 150)
  local before = vim.fn.line('w0')
  topline(140, other)
  t.eq(before, vim.fn.line('w0'), 'the window shows another editor\'s document by now')
end)

-- The cursor report's top line and WinScrolled's eclipse_topline come from autocmds that fire in
-- Neovim's main loop, which t.type's feedkeys does not reach: NeovimViewportIntegrationTest.

--- SET_TOPLINE for a scroll in the editor: the cursor is dragged into the new view.
local function scroll(line)
  t.run('SET_TOPLINE', tostring(vim.api.nvim_get_current_buf()), tostring(line), 'drag')
end

t.test('a scroll in the editor drags the cursor down into the view, as Ctrl-E does', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 5)
  scroll(40)
  t.eq(40, vim.fn.line('w0'), 'the view is the editor\'s, not clamped to the cursor')
  t.eq(40, vim.fn.line('.'), 'the cursor on the first line of the view')
end)

t.test("a scroll keeps 'scrolloff' lines between the dragged cursor and the edge", function()
  start()
  vim.o.scrolloff = 3
  long_buffer(200, 5)
  scroll(40)
  t.eq(40, vim.fn.line('w0'))
  t.eq(43, vim.fn.line('.'))
  vim.api.nvim_win_set_cursor(0, { 190, 0 })
  scroll(10)
  t.eq(10, vim.fn.line('w0'))
  t.eq(vim.fn.line('w$') - 3, vim.fn.line('.'), 'scrolled up: the cursor dragged up to the bottom')
  t.eq(-1, vim.api.nvim_get_option_value('scrolloff', { scope = 'local' }),
    'the window still follows the global value')
  vim.o.scrolloff = 8
  t.eq(8, vim.wo.scrolloff, 'a later :set scrolloff reaches it')
end)

t.test('a scroll that keeps the cursor in view leaves it where it is, column included', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 45)
  vim.api.nvim_win_set_cursor(0, { 45, 3 })
  scroll(40)
  t.eq(40, vim.fn.line('w0'))
  t.eq({ 45, 3 }, vim.api.nvim_win_get_cursor(0))
end)

--- SCROLL_LINES as the session sends it for the mouse wheel: the buffer number, the lines, and the last
--- top line the editor can show (without one: any).
local function wheel(n, last_top)
  t.run('SCROLL_LINES', tostring(vim.api.nvim_get_current_buf()), tostring(n), tostring(last_top or 9999))
end

t.test('the wheel scrolls by lines and drags the cursor along, as Ctrl-E and Ctrl-Y', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 1)
  wheel(3)
  t.eq(4, vim.fn.line('w0'), 'three lines down')
  t.eq(4, vim.fn.line('.'), 'the cursor dragged to the top line')
  wheel(-2)
  t.eq(2, vim.fn.line('w0'))
  wheel(-10)
  t.eq(1, vim.fn.line('w0'), 'stops at the first line')
end)

t.test('the wheel stops where Eclipse stops, at the end of the text', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(10, 1)
  wheel(3, 1)
  t.eq({ 1, 1 }, { vim.fn.line('w0'), vim.fn.line('.') }, 'all of it shows: nothing scrolls, the cursor stays')
  long_buffer(200, 1)
  wheel(500, 180)
  t.eq(180, vim.fn.line('w0'))
  wheel(-3, 180)
  t.eq(177, vim.fn.line('w0'), 'the first notch up shows')
  vim.cmd('normal! Gzt') -- Neovim alone goes further
  wheel(3, 180)
  t.eq({ 200, 200 }, { vim.fn.line('w0'), vim.fn.line('.') }, 'a notch down never goes up')
  wheel(-3, 180)
  t.eq(177, vim.fn.line('w0'), 'up from what the editor shows')
  vim.wo.foldmethod = 'manual'
  vim.cmd('178,185fold') -- Eclipse shows a line of the fold that is not its first, 179 say
  wheel(3, 179)
  t.eq(178, vim.fn.line('w0'), 'onto the fold, not past it')
end)

t.test('a closed fold is one line for the wheel', function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 1)
  vim.wo.foldmethod = 'manual'
  vim.cmd('5,10fold')
  wheel(5)
  t.eq(11, vim.fn.line('w0'), '2, 3, 4, the fold, then 11')
  wheel(-1)
  t.eq(5, vim.fn.line('w0'), 'back onto the fold, at its first line')
end)

--- SET_TOPLINE at Esc: a cursor in the editor's view stays, one outside it is dragged in.
local function show(line)
  t.run('SET_TOPLINE', tostring(vim.api.nvim_get_current_buf()), tostring(line), 'show')
end

t.test('without a stop of the editor\'s the wheel ends with the last line at the top', function()
  start()
  long_buffer(30, 1)
  wheel(100)
  t.eq(30, vim.fn.line('w0'))
end)

t.test("at Esc a cursor the editor scrolled away from is dragged into the editor's view", function()
  start()
  vim.o.scrolloff = 0
  long_buffer(200, 10)
  show(60)
  t.eq(60, vim.fn.line('w0'), 'the view stays where the wheel left it')
  t.eq(60, vim.fn.line('.'), 'as Neovim\'s wheel would have dragged the cursor')
end)

t.test('at Esc a cursor still in the view stays where it is', function()
  start()
  vim.o.scrolloff = 5
  long_buffer(200, 70)
  show(60)
  t.eq(70, vim.fn.line('.'), "not moved for 'scrolloff', unlike a drag")
end)

-- ---- sideways (docs/design/VIEWPORT.md, 3.5): the editor's leftcol, with 'nowrap' ----

--- One line of 200 cells ("0123456789" twenty times), then a short one ("short"), in a window
--- with 40 text columns and no wrap; the cursor on line 1, cell `cell` (0-based).
local function wide_buffer(cell)
  vim.o.wrap = false
  vim.cmd('vsplit')
  vim.cmd('vertical resize 40')
  vim.wo.number = false
  vim.wo.signcolumn = 'no'
  vim.wo.foldcolumn = '0'
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { string.rep('0123456789', 20), 'short' })
  vim.api.nvim_win_set_cursor(0, { 1, cell })
  t.eq(40, vim.api.nvim_win_get_width(0), 'a window of 40 columns')
end

local function leftcol()
  return vim.fn.winsaveview().leftcol
end

--- SET_LEFTCOL as the session sends it.
local function sideways(col, mode)
  t.run('SET_LEFTCOL', tostring(vim.api.nvim_get_current_buf()), tostring(col), mode)
end

t.test('a sideways scroll in the editor drags the cursor right into the view, as zl does', function()
  start()
  vim.o.sidescrolloff = 0
  wide_buffer(5)
  sideways(60, 'drag')
  t.eq(60, leftcol(), "the editor's view, not clamped to the cursor")
  t.eq(60, vim.fn.col('.') - 1, 'the cursor on the first cell of the view')
end)

t.test("a sideways drag keeps 'sidescrolloff' cells between the cursor and the edge", function()
  start()
  vim.o.sidescrolloff = 3
  wide_buffer(5)
  sideways(60, 'drag')
  t.eq(63, vim.fn.col('.') - 1, 'scrolled right: dragged to three cells inside the left edge')
  vim.api.nvim_win_set_cursor(0, { 1, 150 })
  sideways(20, 'drag')
  t.eq(20 + 39 - 3, vim.fn.col('.') - 1, 'scrolled left: dragged to three cells inside the right edge')
end)

t.test('a sideways drag that keeps the cursor in view leaves it where it is', function()
  start()
  vim.o.sidescrolloff = 0
  wide_buffer(70)
  sideways(60, 'drag')
  t.eq(60, leftcol())
  t.eq(70, vim.fn.col('.') - 1)
end)

t.test("a sideways drag on a short line puts the cursor at the line's end, as zl stops there", function()
  start()
  vim.o.sidescrolloff = 0
  wide_buffer(0)
  vim.api.nvim_win_set_cursor(0, { 2, 0 })
  sideways(60, 'drag')
  t.eq(4, vim.fn.col('.') - 1, "on the 't' of \"short\"; Neovim's next redraw scrolls back to it")
end)

t.test("'fit' takes Eclipse's leftcol when the cursor shows there, and changes nothing when it does not", function()
  start()
  vim.o.sidescrolloff = 0
  wide_buffer(89)
  sideways(60, 'fit')
  t.eq(60, leftcol(), 'the cursor (cell 89) shows in 60 to 99')
  t.eq(89, vim.fn.col('.') - 1, 'and stays')
  sideways(10, 'fit')
  t.eq(60, leftcol(), 'in 10 to 49 it would not: nothing changes')
  vim.o.sidescrolloff = 5
  vim.api.nvim_win_set_cursor(0, { 1, 92 })
  vim.fn.winrestview({ leftcol = 0 })
  sideways(60, 'fit')
  t.eq(60, leftcol(), "cell 92 is five from the right edge of 60 to 99: 'sidescrolloff' kept")
  sideways(57, 'fit')
  t.eq(60, leftcol(), "in 57 to 96 it would be four from the edge, inside 'sidescrolloff': unchanged")
end)

t.test("'show' at Esc leaves a cursor in the view, even inside 'sidescrolloff', and moves one outside", function()
  start()
  vim.o.scrolloff = 0
  vim.o.sidescrolloff = 8
  wide_buffer(97)
  local buf = tostring(vim.api.nvim_get_current_buf())
  t.run('SET_TOPLINE', buf, '1', 'show', '60')
  t.eq(97, vim.fn.col('.') - 1, "two cells from the right edge of 60 to 99: where you typed, not 8 cells back")
  vim.api.nvim_win_set_cursor(0, { 1, 5 })
  vim.fn.winrestview({ leftcol = 0 })
  t.run('SET_TOPLINE', buf, '1', 'show', '60')
  t.eq(60, vim.fn.col('.') - 1, 'outside the view: moved to its edge')
end)

t.test('the sideways wheel scrolls by cells and drags the cursor along, as zl and zh', function()
  start()
  vim.o.sidescrolloff = 0
  wide_buffer(0)
  t.run('SCROLL_COLUMNS', tostring(vim.api.nvim_get_current_buf()), '6')
  t.eq(6, leftcol(), 'six cells right')
  t.eq(6, vim.fn.col('.') - 1, 'the cursor dragged to the left edge')
  t.run('SCROLL_COLUMNS', tostring(vim.api.nvim_get_current_buf()), '-10')
  t.eq(0, leftcol(), 'stops at the first column')
end)

t.test('nothing scrolls sideways while word wrap is on', function()
  start()
  wide_buffer(5)
  vim.wo.wrap = true
  sideways(60, 'drag')
  t.run('SCROLL_COLUMNS', tostring(vim.api.nvim_get_current_buf()), '6')
  t.eq(0, leftcol())
  t.eq(5, vim.fn.col('.') - 1)
end)

t.test('SET_TOPLINE with a leftcol scrolls on both axes; without one, sideways stays', function()
  start()
  vim.o.scrolloff = 0
  vim.o.sidescrolloff = 0
  wide_buffer(5)
  local lines = {}
  for i = 1, 200 do
    lines[i] = string.rep('x', 150) .. i
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, lines)
  vim.api.nvim_win_set_cursor(0, { 1, 5 })
  local buf = tostring(vim.api.nvim_get_current_buf())
  t.run('SET_TOPLINE', buf, '40', 'drag', '50')
  t.eq({ 40, 50 }, { vim.fn.line('w0'), leftcol() })
  t.eq({ 40, 50 }, { vim.fn.line('.'), vim.fn.col('.') - 1 }, 'the cursor dragged on both axes')
  t.run('SET_TOPLINE', buf, '41', 'drag', '')
  t.eq({ 41, 50 }, { vim.fn.line('w0'), leftcol() }, '"" leaves the sideways scroll')
  t.run('SET_TOPLINE', buf, '41', 'keep', '0')
  t.eq(0, leftcol(), "'keep': the editor's leftcol")
  t.eq(50, vim.fn.col('.') - 1, "the cursor stays; Neovim's redraw scrolls back to it")
end)

t.test("SET_LEFTCOL and SCROLL_COLUMNS leave another buffer's window alone", function()
  start()
  wide_buffer(5)
  local other = vim.api.nvim_get_current_buf()
  vim.cmd.enew()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { string.rep('y', 200) })
  t.run('SET_LEFTCOL', tostring(other), '60', 'drag')
  t.run('SCROLL_COLUMNS', tostring(other), '6')
  t.eq(0, leftcol())
  t.eq(0, vim.fn.col('.') - 1)
end)
