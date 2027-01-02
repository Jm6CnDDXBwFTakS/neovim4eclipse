-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- 'number' and 'relativenumber' of each editor's window, for the column of line numbers the editor
-- draws beside its text (`editor/LineNumberColumn`; docs/ARCHITECTURE.md, "Neovim's line numbers").
--
-- Only the options travel, never the numbers. Which number stands beside a line follows from the
-- cursor's line, which the editor knows at once from its own caret; Neovim's is behind while Eclipse
-- types an insert (docs/ARCHITECTURE.md, "Insert mode"), and a number per key would be a message per
-- key. So Neovim says how the window is set, and Eclipse counts.
--
-- What is sent: `eclipse_line_numbers(windows, colors)`
-- - `windows`: `{{win, number, relativenumber, numberwidth, cursorlinenr}, ...}`, every window but
--   the floating ones. All of them each time, so that what Eclipse holds is Neovim's state and never
--   a sum of changes: a window that closed is not in the next list. The options are each window's
--   own (`:setlocal nonumber` in one). `cursorlinenr`: whether the cursor's line has its number in
--   `CursorLineNr`, which Neovim does with 'cursorline' on and `number` or `both` in 'cursorlineopt'.
-- - `colors`: `{LineNr, LineNrAbove, LineNrBelow, CursorLineNr}`, each `{fg, bg, bold, italic}`,
--   colors as `0xRRGGBB`, -1 where the group leaves one unset (the editor's own color then). The gray
--   Neovim is built with for LineNr counts as unset: it is chosen for Neovim's own background, and on
--   Eclipse's dark one (#2f2f2f) its #4f5258 can hardly be read. A colorscheme's is sent.
-- Example: `:set nu rnu` in the one window, 1000, with a colorscheme's gray numbers:
-- `{{1000, true, true, 4, false}}, {{0x808080, -1, false, false}, ...}`.
--
-- When: as this file runs, and after an event that can change any of it. OptionSet does not say which
-- window the option was set in (a plug-in's `vim.wo[w].number = true` can name any), another reason to
-- send all. WinEnter and BufWinEnter bring a new window, and what a modeline
-- set while the buffer was shown. Several events in one moment send once (`vim.schedule`), and the
-- same content is not sent again. SafeState, each time Neovim waits for input, catches every other
-- route: an autocommand without `nested` fires no OptionSet, and `:hi LineNr` fires no event at all.
-- Example, in many configs: `autocmd InsertEnter * set norelativenumber`. It costs a comparison.
--
-- Sent as LuaScripts.LINE_NUMBERS (core/LuaModules runs this file as a chunk of its own).

local M = {}

local function windows()
  local list = {}
  for _, win in ipairs(vim.api.nvim_list_wins()) do
    if vim.api.nvim_win_get_config(win).relative == '' then
      local o = vim.wo[win]
      -- 'cursorlineopt' is a list of words: line, screenline, number, or both (line and number).
      local cursor = o.cursorline and (o.cursorlineopt:find('number', 1, true) or o.cursorlineopt == 'both')
      list[#list + 1] = { win, o.number, o.relativenumber, o.numberwidth, cursor and true or false }
    end
  end
  return list
end

local function colors()
  local list = {}
  -- By its name, not its number: the one place that knows the color is Neovim's own palette.
  local built_in = vim.api.nvim_get_color_by_name(vim.o.background == 'light' and 'NvimLightGrey4' or 'NvimDarkGrey4')
  for i, group in ipairs({ 'LineNr', 'LineNrAbove', 'LineNrBelow', 'CursorLineNr' }) do
    -- link = false follows links: LineNrAbove and LineNrBelow are LineNr's until a colorscheme sets them
    local h = vim.api.nvim_get_hl(0, { name = group, link = false })
    local fg, bg = h.fg or -1, h.bg or -1
    if h.reverse then
      fg, bg = bg, fg
    end
    if fg == built_in and bg == -1 and group ~= 'CursorLineNr' then
      fg = -1
    end
    list[i] = { fg, bg, h.bold == true, h.italic == true }
  end
  return list
end

local sent
local function send()
  local content = { windows(), colors() }
  if not vim.deep_equal(content, sent) then
    sent = content
    vim.rpcnotify(vim.g.neovim4eclipse_channel or 0, 'eclipse_line_numbers', content[1], content[2])
  end
end

local pending = false
function M.send_soon()
  if pending then
    return
  end
  pending = true
  vim.schedule(function()
    pending = false
    send()
  end)
end

local group = vim.api.nvim_create_augroup('neovim4eclipse_line_numbers', { clear = true })
vim.api.nvim_create_autocmd({ 'WinEnter', 'BufWinEnter', 'WinClosed', 'ColorScheme' },
  { group = group, callback = M.send_soon })
-- 'background': Neovim's built-in colors change with it, and no ColorScheme fires for them.
vim.api.nvim_create_autocmd('OptionSet', { group = group,
  pattern = { 'number', 'relativenumber', 'numberwidth', 'cursorline', 'cursorlineopt', 'background' },
  callback = M.send_soon })
vim.api.nvim_create_autocmd('SafeState', { group = group, callback = send })

package.loaded['neovim4eclipse.line_numbers'] = M
send()
return true
