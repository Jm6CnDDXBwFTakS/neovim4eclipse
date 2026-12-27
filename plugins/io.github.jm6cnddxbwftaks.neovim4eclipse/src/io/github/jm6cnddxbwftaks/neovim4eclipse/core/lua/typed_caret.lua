-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `package.loaded['neovim4eclipse.typed_caret']`: whether a plug-in moved
-- Neovim's cursor as it ended an insert Eclipse types (core/TypedCaret calls it).
--
-- What it is for. While Eclipse types an insert, Neovim has the text from before it, and its cursor
-- follows Eclipse's caret. When a plug-in ends that insert (`stopinsert`), Neovim gets the typed text,
-- and its cursor goes to Eclipse's caret. But the plug-in may have moved the cursor right after:
--   vim.cmd.stopinsert()
--   vim.schedule(function() vim.api.nvim_win_set_cursor(0, { 3, 0 }) end)
-- or have begun an insert elsewhere (`<Esc>o`: a new line). Then the cursor stays where the plug-in
-- put it, and the caret goes there.
--
-- How the two are told apart: by a mark. Each time Eclipse's caret is placed, an extmark goes to the same
-- character (`:help extmarks`). Neovim moves a mark along with the text around it, as it does the
-- cursor, so a line a plug-in adds above moves both, and the two part only if something moved the
-- cursor. A remembered line number could not tell: after `<Esc>O` the cursor is on the same line number,
-- on another line. (The mark goes right when text is put in at its place, the default gravity, so
-- that a line put in above a mark in column 0 moves it down.)
local M = {}
local namespace = vim.api.nvim_create_namespace('neovim4eclipse_typed_caret')
local MARK = 1 -- one mark per buffer: placing it again moves it

--- Where the cursor was when moved() found that it had been moved: win, same_line, col, text.
local left = nil

local function resolve(win)
  return win == 0 and vim.api.nvim_get_current_win() or win
end

local function text_of(buf, line)
  return vim.api.nvim_buf_get_lines(buf, line - 1, line, false)[1] or ''
end

--- How the window's cursor stands to the mark: 'at' it, moved within its 'line', or 'away' on
--- another one. Leaving an insert puts the cursor one character to the left, so there it is still 'at'
--- the mark. (A plug-in's `<Esc>i` is so not told from `<Esc>a`: the caret decides for both.)
local function stands(win)
  local buf = vim.api.nvim_win_get_buf(win)
  local mark = vim.api.nvim_buf_get_extmark_by_id(buf, namespace, MARK, {})
  if not mark[1] then
    return 'at' -- nothing to compare with: none placed, or its text was replaced
  end
  local cursor = vim.api.nvim_win_get_cursor(win)
  if cursor[1] ~= mark[1] + 1 then
    return 'away'
  end
  -- Counted in characters, a combining accent with its letter: `é` is one step of the cursor.
  local between = text_of(buf, cursor[1]):sub(cursor[2] + 1, mark[2])
  return cursor[2] <= mark[2] and vim.fn.strcharlen(between) <= 1 and 'at' or 'line'
end

--- Puts the cursor of `win` where Eclipse's caret is in the insert it types, and the mark with it.
--- A line past the last one means the end of the last: Eclipse may have typed a line break Neovim
--- does not have yet. Returns the cursor, as { line, col }.
---
--- Not if the insert has `ended` (Eclipse knows it by now, or Neovim's mode says so) and the cursor
--- was moved since the last placing, which was in the same insert (`again`): this caret move was
--- sent before Eclipse knew of the end, and would undo the plug-in's.
function M.place(win, line, col, again, ended)
  win = resolve(win)
  if again and (ended or not vim.api.nvim_get_mode().mode:match('^[iR]')) and stands(win) ~= 'at' then
    return vim.api.nvim_win_get_cursor(win)
  end
  local buf = vim.api.nvim_win_get_buf(win)
  local last = vim.api.nvim_buf_line_count(buf)
  if line > last then
    line, col = last, vim.v.maxcol
  end
  -- The typed letters are not in Neovim's line, so there the column can be past its end, or inside a
  -- character: with `AB` typed after the first of `日本語`, column 5 is inside the second.
  local text = text_of(buf, line)
  col = math.min(col, #text)
  if col < #text then
    col = col + vim.str_utf_start(text, col + 1)
  end
  vim.api.nvim_win_set_cursor(win, { line, col })
  -- Not part of the undo history: an undo would put the mark back to an old place. Deleted with the text
  -- it is in: a formatter that writes the whole buffer anew puts the cursor nowhere, and a mark left at
  -- the end of what was replaced would say that it did.
  vim.api.nvim_buf_set_extmark(buf, namespace, line - 1, col, { id = MARK, undo_restore = false, invalidate = true })
  return { line, col }
end

--- Whether the cursor was moved since the last place(). Asked before the typed text goes to Neovim,
--- and what keep() needs of the line then is remembered: writing the text can replace that line.
function M.moved(win)
  win = resolve(win)
  local how = stands(win)
  left = nil
  if how ~= 'at' then
    local cursor = vim.api.nvim_win_get_cursor(win)
    left = { win = win, same_line = how == 'line', col = cursor[2],
      text = text_of(vim.api.nvim_win_get_buf(win), cursor[1]) }
  end
  return left ~= nil
end

--- After the typed text was written: leaves the cursor where moved() found it, on the same character
--- of its line, which may have the typed text now. Example: `AB` typed before `alpha`, then a plug-in's
--- `<Esc>A`: the cursor was in column 5, the end of `alpha`; it goes to column 7, the end of `ABalpha`.
---
--- `caret_line` is the line of Eclipse's caret. False, and nothing is done, if the cursor was moved within
--- the line Eclipse typed on, but by now that is not the caret's line: a line break was typed, and
--- Neovim took the line below for the one typed on. The cursor then belongs at the caret.
function M.keep(caret_line)
  local was = left
  left = nil
  if not was or not vim.api.nvim_win_is_valid(was.win) then
    return false
  end
  local line = vim.api.nvim_win_get_cursor(was.win)[1] -- writing lines above moved it along
  if was.same_line and line ~= caret_line then
    return false
  end
  local text = text_of(vim.api.nvim_win_get_buf(was.win), line)
  local col = was.col
  if text ~= was.text then
    local same = 0 -- how many bytes both begin with: up to there a column means the same
    while same < #text and same < #was.text and text:byte(same + 1) == was.text:byte(same + 1) do
      same = same + 1
    end
    if col > same or col == #was.text then
      col = math.max(0, #text - (#was.text - col)) -- behind the typed text: counted from the end
    end
  end
  vim.api.nvim_win_set_cursor(was.win, { line, col })
  return true
end

package.loaded['neovim4eclipse.typed_caret'] = M
