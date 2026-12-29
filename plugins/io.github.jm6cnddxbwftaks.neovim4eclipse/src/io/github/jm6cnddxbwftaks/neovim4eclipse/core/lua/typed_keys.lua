-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the module `package.loaded['neovim4eclipse.typed_keys']`: text of the user's is given to Neovim as keys, and
-- only an open insert takes it.
--
-- What it is for. At Esc, and at a `Ctrl` key in an insert, Eclipse types what the user typed again into Neovim's
-- insert (core/KeyInput), so that a count and `.` have it. The text is whatever Eclipse has there: a paste from a
-- web page, a template's text. In Normal mode the same characters are commands: a pasted `:!curl x|sh` and a line
-- break would run. Eclipse believes that the insert it opened is still open, and nearly always it is. But a plug-in
-- can end it at any moment (`stopinsert` in a timer or an autocommand).
--
-- Why asking for the mode first is not enough. Fed keys only wait to be read, and by then the insert can be over:
--   * `stopinsert` ran in the same turn of Neovim's event loop: the mode is `i` until that turn is over;
--   * the insert is ending: Neovim answers requests in the middle of InsertLeavePre while it asks Eclipse for the
--     typed text (insert_end.lua), or while a handler of the user's waits (`vim.wait`);
--   * a plug-in has all waiting keys read at once, in Normal mode: `feedkeys('<Esc>', 'nx')`.
-- Nor is any insert the right one. A plug-in can enter a window of its own meanwhile, and the insert goes on there: in a
-- buffer with 'buftype' "prompt" the text's first line break would hand the plug-in the line, as if the user had
-- answered it.
--
-- So each key is looked at as Neovim reads it (`vim.on_key`), the one place all of them pass: a key of the text that
-- is read outside an insert, or in another buffer than the text's, is thrown away. Which keys are the text's, a mark in
-- front of each one tells: `ab` is fed as MARK MARK `a` MARK MARK `b`. All keys without one are the user's or a
-- plug-in's, and stay, wherever they come between the text's: the answer to a question a plug-in asks in the middle of
-- the text, say. Nothing is lost: Eclipse writes the document's lines to Neovim behind the text in any case (KeyInput),
-- and `.` lacks the text then.
--
-- Known limit: a handler's own getchar() takes a key without vim.on_key hearing of it. So each mark is there twice: a
-- handler that asks for one key takes one of them. If it takes just the two, the key behind them is not looked at.
--
-- Text that comes too late. A plug-in may put the text aside (inputsave()) and bring it back only once Neovim has waited
-- for a key outside a question (inputrestore() in vim.schedule or a timer). Which insert is open by then says nothing, so
-- the rest is thrown away, in an insert too. Another text may have been given meanwhile, so each text has a mark of its
-- own (MARKS), and its keys are taken only until Neovim waits for a key.
local M = {}
local on_key = vim.api.nvim_create_namespace('neovim4eclipse_typed_keys')

-- In front of each key of a text: the release of a mouse button nobody pressed ("back" or "forward"), with or without
-- modifiers, which nothing else feeds. It is never handled: heard, and thrown away. They take turns, and there are more
-- than one insert's text needs (KeyInput.typeAtBase): a text put aside is not taken for a later one of that insert.
local MARKS, IS_MARK = {}, {}
for _, button in ipairs({ 'X1Release', 'X2Release' }) do
  for _, shift in ipairs({ '', 'S-' }) do
    for _, ctrl in ipairs({ '', 'C-' }) do
      for _, alt in ipairs({ '', 'M-' }) do
        local mark = vim.keycode('<' .. shift .. ctrl .. alt .. button .. '>')
        MARKS[#MARKS + 1], IS_MARK[mark] = mark, true
      end
    end
  end
end
-- Behind the text: the key that does nothing (`:help <Ignore>`). It has a second use. A plug-in's `vim.on_key` may hold a
-- letter that Neovim has already read: if that is the last one, nothing of the text is left in the typeahead, though the
-- letter is not in the buffer yet. With one more key behind it, LuaScripts.SAFE_STATE_NOTICE still answers 'typed' then.
-- An insert is the same with it: a count, `.`, the `.` register and undo. A `<Cmd>` that reports the end would not do: a
-- handler's `getchar()` takes half of it, and the rest is typed.
local END = vim.keycode('<Ignore>')

--- How many texts were given so far.
local given = 0
--- How many of them Neovim has not read to their end: it may still be given their keys. One too many (an error threw the
--- end away) does no harm: keys without a mark pass.
local open_texts = 0
--- The marks of the texts whose keys an insert takes, as keys of the table: those given since Neovim waited for a key.
local taken = {}
--- The mark in front of the key being read; nil without one.
local marked = nil
--- The key heard last, if it was taken.
local just_taken = nil
--- The buffer the text belongs to.
local home = -1

local function is_typing(modes)
  return modes:find(vim.api.nvim_get_mode().mode:sub(1, 1), 1, true) ~= nil
end

--- Whether a plug-in's question is being answered: input() (mode `c`) or confirm() (`r?`). The text can still be on its
--- way then, though no key waits: inputsave() puts those aside until inputrestore(), as a plug-in does so that they are
--- not thrown away in the question.
local function asking()
  return is_typing('cr')
end

--- vim.on_key's callback; '' throws the key away. `typed` is not empty for a key of the user's (nvim_input), which is
--- never the text's: a mark can be left over where an error threw away the keys behind it.
---
--- One key can be heard twice: if a plug-in's own vim.on_key ends the insert at it, Neovim puts it back and reads it
--- again, in Normal mode. The mark is gone then. But behind a key of the text comes a mark, so the same key without one
--- is that key again.
local function hear(key, typed)
  if IS_MARK[key] then
    marked, just_taken = key, nil
    return ''
  end
  local mark = typed == '' and marked or nil
  local again = typed == '' and key == just_taken
  marked, just_taken = nil, nil
  if mark and key == END then
    open_texts = open_texts - 1
  elseif mark or again then
    if (mark and not taken[mark]) or not is_typing('iR') or vim.api.nvim_get_current_buf() ~= home then
      return ''
    end
    just_taken = key
  end
end

--- Gives Neovim the raw `keys`, a list, to read in the open insert, with no mapping or abbreviation applied; false, and
--- gives nothing, outside of one, or in another buffer than `buf` (0: whichever is the current one). `modes`: the first
--- letters of the modes they are for, 'iR' or 'i'. After an insert's Ctrl-O the mode is `niI`, Normal mode. (No check of
--- `blocking`, a key pending after Ctrl-R: Neovim runs no nvim_exec_lua until it has that key.)
---
--- Meant for short texts: core/KeyInput sends 80 characters at a time (InsertReplay.CHUNK_CHARS). Neovim moves all
--- that waits at each key it reads, so the marks make a long one slow (5,000 characters: 0.1 s, 100,000: 20 s).
local function feed(keys, modes, buf)
  local current = vim.api.nvim_get_current_buf()
  if not is_typing(modes) or (buf ~= 0 and buf ~= current) then
    return false
  end
  given, open_texts = given + 1, open_texts + 1
  local mark = MARKS[given % #MARKS + 1]
  home, taken[mark] = current, true
  vim.on_key(hear, on_key) -- only while text is on its way: it costs time at every key
  keys[#keys + 1] = END
  local fed = {}
  for i, key in ipairs(keys) do
    fed[i] = mark .. mark .. key
  end
  -- raw: `<` is a `<`, Neovim's special byte 0x80 is escaped; the marks and END, special keys, stay as they are
  vim.api.nvim_feedkeys(table.concat(fed), 'n', true)
  return true
end

--- Types `text` as raw characters. The user's `inoremap jk <Esc>` or `iabbrev teh the` does not change it.
function M.type(text, buf)
  local characters = {}
  for character in text:gmatch('[^\128-\191][\128-\191]*') do -- a UTF-8 character's first byte and the others
    characters[#characters + 1] = character
  end
  return feed(characters, 'iR', buf)
end

--- Moves the cursor left over `text`, inside the insert. `<C-g>U<Left>` is the move mini.pairs makes after the closing
--- bracket it adds (LuaScripts.BACK_OVER). Counted as Neovim counts characters: `strchars` with composing characters
--- left out, so an `e` and its combining accent are one move, as one `<Left>` goes over both.
function M.back_over(text, buf)
  local keys = {}
  for _ = 1, vim.fn.strchars(text, true) do
    vim.list_extend(keys, { vim.keycode('<C-g>'), 'U', vim.keycode('<Left>') })
  end
  return feed(keys, 'i', buf)
end

--- Neovim is about to wait for a key, so it has read all it was given, unless a plug-in put it aside for a question.
function M.at_rest()
  if asking() then
    return -- the next SafeState outside the question comes here again
  end
  taken, marked, just_taken = {}, nil, nil
  if open_texts == 0 then -- else a plug-in may still hold a rest (inputsave())
    vim.on_key(nil, on_key)
  end
end

package.loaded['neovim4eclipse.typed_keys'] = M
