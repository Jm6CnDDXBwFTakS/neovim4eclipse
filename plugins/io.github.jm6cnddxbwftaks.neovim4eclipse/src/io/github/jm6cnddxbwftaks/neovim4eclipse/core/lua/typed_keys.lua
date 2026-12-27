-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `package.loaded['neovim4eclipse.typed_keys']`: text of the user's is given to Neovim as keys, and
-- only an open insert ever reads it.
--
-- What it is for. At Esc, and at a `Ctrl` key in an insert, Eclipse types what the user typed again into Neovim's
-- insert (core/KeyInput), so that a count and `.` have it. The text is whatever Eclipse has there: a paste from a
-- web page, a template's text. In Normal mode the same characters are commands: a pasted `:!curl x|sh` and a line
-- break would run. Eclipse believes that the insert it opened is still open, and nearly always it is. But a plug-in
-- can end it at any moment (`stopinsert` in a timer or an autocommand).
--
-- Why asking for the mode is not enough. It says `i` in two cases in which the insert is over before Neovim reads
-- the next key:
--   * `stopinsert` has run in the same turn of Neovim's event loop: the insert ends once that turn is over;
--   * the insert is ending: Neovim answers requests in the middle of InsertLeavePre while it asks Eclipse for the
--     typed text (insert_end.lua), or while a handler of the user's waits (`vim.wait`).
--
-- So two steps at InsertLeavePre, which every end of an insert passes, before any other handler:
--   * text given before it and not read yet is taken out of Neovim's typeahead (insert_over());
--   * text that comes after it is refused, until an insert begins (feed()).
-- Nothing is lost: Eclipse writes the document's lines to Neovim behind the text in any case (KeyInput), and `.` lacks
-- it then. If 'eventignore' hides InsertLeavePre, the mode alone decides, as said above.
local M = {}
--- How many of the texts given are not read to their end.
local unread = 0
--- The insert is over, and no other has begun.
local over = false
local watch = vim.api.nvim_create_namespace('neovim4eclipse_typed_keys')

-- The key behind every text: the release of a mouse button nobody pressed (the "back" button), which does nothing. An
-- insert is the same with it: its count, `.`, the `.` register and undo. What it is for:
--   * a plug-in's `vim.on_key` may hold a letter that Neovim has already read: if that is the last one, nothing of the text
--     is left in the typeahead, though the letter is not in the buffer yet. With one more key behind it,
--     LuaScripts.SAFE_STATE_NOTICE still answers 'typed' then;
--   * it tells where the text ends: a key behind it is the user's or another plug-in's, and must stay.
-- Not `<Ignore>`, which does nothing too (`:help <Ignore>`): getchar() skips it and takes the key behind it. Nor a
-- `<Cmd>` that reports the end: a handler's getchar() takes half of it, and the rest is typed.
local END = vim.keycode('<X1Release>')

--- Sets `unread`, and hears each key only while it is not 0.
local function set_unread(count)
  unread = count
  vim.on_key(count > 0 and function(key)
    if key == END then
      set_unread(unread - 1)
    end
  end or nil, watch)
end

--- Gives Neovim `keys` to read in the open insert, with no mapping or abbreviation applied; false, and gives nothing,
--- where they would not be read there. `modes`: the first letters of the modes they are for, 'iR' or 'i'. After an
--- insert's Ctrl-O the mode is `niI`, Normal mode. (No check of `blocking`, a key pending after Ctrl-R: Neovim runs no
--- nvim_exec_lua until it has that key.)
local function feed(keys, modes)
  if over or not modes:find(vim.api.nvim_get_mode().mode:sub(1, 1), 1, true) then
    return false
  end
  set_unread(unread + 1)
  vim.api.nvim_feedkeys(keys, 'n', true) -- raw: `<` is a `<`, Neovim's special byte 0x80 is escaped
  vim.api.nvim_feedkeys(END, 'n', false)
  return true
end

--- Types `text` as raw characters. The user's `inoremap jk <Esc>` or `iabbrev teh the` does not change it.
function M.type(text)
  return feed(text, 'iR')
end

--- Moves the cursor left over `text`, inside the insert. `<C-g>U<Left>` is the move mini.pairs makes after the closing
--- bracket it adds (LuaScripts.BACK_OVER). Counted as Neovim counts characters: `strchars` with composing characters
--- left out, so an `e` and its combining accent are one move, as one `<Left>` goes over both.
function M.back_over(text)
  return feed(vim.keycode(('<C-g>U<Left>'):rep(vim.fn.strchars(text, true))), 'i')
end

--- The insert ends: nothing it was given is read any more. ('m' in state(): the typeahead holds keys that were fed. Not
--- so if a handler did away with them, END included.)
function M.insert_over()
  over = true
  while unread > 0 and vim.fn.state('m') ~= '' do
    vim.fn.getchar(0)
  end
  set_unread(0)
end

--- An insert begins.
function M.insert_began()
  over = false
end

--- Neovim is about to wait for a key, so it has read all it was given; `typing`: in an insert.
function M.at_rest(typing)
  if unread > 0 then
    set_unread(0)
  end
  over = over and not typing -- begun unseen ('eventignore')
end

package.loaded['neovim4eclipse.typed_keys'] = M
