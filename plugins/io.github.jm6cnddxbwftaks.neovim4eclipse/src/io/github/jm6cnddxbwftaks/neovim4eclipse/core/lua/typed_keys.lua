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
-- is read outside an insert, or in another buffer than the text's, is thrown away. A key in front of the text and one
-- behind both ends tell which are the text's; all others are the user's or a plug-in's, and stay. Nothing is lost:
-- Eclipse writes the document's lines to Neovim behind the text in any case (KeyInput), and `.` lacks the text then.
--
-- Known limit: a handler's own getchar() takes a key without vim.on_key hearing of it. So the key in front is there
-- twice: a handler that asks for one key takes one of them. If it takes just the two, the text is not looked at.
--
-- Text that comes too late. A plug-in may put the text aside (inputsave()) and bring it back only once Neovim has waited
-- for a key outside a question (inputrestore() in vim.schedule or a timer). Which insert is open by then says nothing, so
-- the rest is thrown away, in an insert too, up to the text's end or the user's next key (`late`). Known limits: behind that
-- key the rest is not looked at. And if there was no rest (a handler's getchar() took the key behind the text), what a
-- plug-in feeds before that key is thrown away. It ends there, since a plug-in that never calls inputrestore() would
-- otherwise lose all it feeds from then on.
local M = {}
local on_key = vim.api.nvim_create_namespace('neovim4eclipse_typed_keys')

-- In front of the text: the release of a mouse button nobody pressed (the "back" button), which nothing else feeds. It is
-- never handled: heard, and thrown away.
local BEGIN = vim.keycode('<X1Release>')
-- Behind it: the key that does nothing (`:help <Ignore>`). It has a second use. A plug-in's `vim.on_key` may hold a letter
-- that Neovim has already read: if that is the last one, nothing of the text is left in the typeahead, though the letter
-- is not in the buffer yet. With one more key behind it, LuaScripts.SAFE_STATE_NOTICE still answers 'typed' then. An
-- insert is the same with it: a count, `.`, the `.` register and undo. A `<Cmd>` that reports the end would not do: a
-- handler's `getchar()` takes half of it, and the rest is typed.
local END = vim.keycode('<Ignore>')

-- The keys that end input(), inputsecret() and inputlist(): Enter (Neovim hears the keypad's as the same key), Esc and
-- Ctrl-C. `<C-\><C-n>` and `<C-\><C-g>` do too (`ends_question`).
local ENDS_QUESTION = { ['\r'] = true, ['\n'] = true, ['\27'] = true, ['\3'] = true }
-- The keys that end inputlist() besides: "q or empty cancels", and the mouse on a line of the list chooses it. That is a
-- press of the left button, and any drag or release behind a press on the prompt (Neovim's command_line_handle_key).
local ENDS_LIST = { q = true }
for _, event in ipairs({ 'LeftMouse', 'LeftDrag', 'LeftRelease', 'RightDrag', 'RightRelease' }) do
  ENDS_LIST[vim.keycode('<' .. event .. '>')] = true
end
-- What Neovim puts in front of a key with a modifier it did not work into the key: Shift+Enter is this and `\r`.
local MODIFIER = '^\128\252.'

--- Whether the keys being read are the text's.
local inside = false
--- Whether the text waits behind a plug-in's question, so that the keys read now are the answer (`hear`).
local aside = false
--- Whether Neovim has waited for a key since, though the text's end was not read: what still comes of it is too late.
local late = false
--- The answer's key before the one being read.
local before = ''
--- The buffer the text belongs to.
local home = -1

local function is_typing(modes)
  return modes:find(vim.api.nvim_get_mode().mode:sub(1, 1), 1, true) ~= nil
end

--- Whether a plug-in's question is being answered: input() (mode `c`) or confirm() (`r?`). The text can still be on its
--- way then, though no key waits: inputsave() puts those aside until inputrestore(), as a plug-in does so that they do
--- not answer the question.
local function asking()
  return is_typing('cr')
end

--- Whether `key` ends the question. Not the Enter behind the expression of a `<C-r>=`, a line of its own (getcmdtype() is
--- `=`; it is `@` in input(), `-` in inputsecret() and inputlist()), which a mapping such as
--- `cnoremap %% <C-r>=expand('%:h')<CR>/` holds: more of the answer follows it. Besides the keys above there are
--- `<C-\><C-n>` and `<C-\><C-g>` (`:help c_CTRL-\_CTRL-N`). A key too many does no harm: the user's next key takes the
--- question for open again. So a `q` counts in inputsecret() too, which nothing tells from inputlist(), and the mouse
--- on the prompt itself, which Neovim ignores. Only what a mapping types behind such a `q` is lost to the password.
local function ends_question(key)
  key = key:gsub(MODIFIER, '')
  local gives_up = before == '\28' and (key == '\14' or key == '\7')
  before = key
  local line = vim.fn.getcmdtype()
  return line ~= '=' and (gives_up or ENDS_QUESTION[key] == true or (line == '-' and ENDS_LIST[key] == true))
end

--- vim.on_key's callback; '' throws the key away. `typed` is not empty for a key of the user's (nvim_input). Neovim takes
--- one only when no fed key waits, so the text is over then, even if a handler's getchar() took END. In a question it
--- means that the text is put aside. In input() all keys then pass, not only the user's: with a completion plug-in's
--- `<CR>` mapping, which feeds a `<CR>` of its own, that one is the answer. (confirm() applies no mappings.) They pass up
--- to a key that ends the question (`ends_question`), and not longer than Neovim is in one. The key is needed, since the
--- plug-in may ask again at once, without inputsave(), and the text would answer that. The mode is needed for an end this
--- module does not know (one a later Neovim adds, say): the text would run as commands. The user's next key begins it again if the
--- question is still open. (Known limit: what a mapping types after a `:normal!` or a confirm() of its own is lost to
--- the answer, since Neovim is not in the question's line meanwhile.)
local function hear(key, typed)
  if key == BEGIN then
    inside, late = true, false
    return ''
  end
  if late then
    if typed == '' and key ~= END then
      return ''
    end
    inside, late = false, false
    return nil
  end
  aside = aside and is_typing('c')
  if inside and typed ~= '' then
    if is_typing('c') then
      aside = true
    elseif not asking() and vim.fn.state('m') == '' then
      inside = false
    end
  end
  if aside then
    aside = not ends_question(key)
    return nil
  end
  if not inside or typed ~= '' then
    return nil
  end
  if key == END then
    inside = false
  elseif not is_typing('iR') or vim.api.nvim_get_current_buf() ~= home then
    return ''
  end
end

--- Gives Neovim `keys` to read in the open insert, with no mapping or abbreviation applied; false, and gives nothing,
--- outside of one, or in another buffer than `buf` (0: whichever is the current one). `modes`: the first letters of
--- the modes they are for, 'iR' or 'i'. After an insert's Ctrl-O the mode is `niI`, Normal mode. (No check of
--- `blocking`, a key pending after Ctrl-R: Neovim runs no nvim_exec_lua until it has that key.)
local function feed(keys, modes, buf)
  local current = vim.api.nvim_get_current_buf()
  if not is_typing(modes) or (buf ~= 0 and buf ~= current) then
    return false
  end
  home, late = current, false
  vim.on_key(hear, on_key) -- only while text is on its way: it costs time at every key
  vim.api.nvim_feedkeys(BEGIN .. BEGIN, 'n', false)
  vim.api.nvim_feedkeys(keys, 'n', true) -- raw: `<` is a `<`, Neovim's special byte 0x80 is escaped
  vim.api.nvim_feedkeys(END, 'n', false)
  return true
end

--- Types `text` as raw characters. The user's `inoremap jk <Esc>` or `iabbrev teh the` does not change it.
function M.type(text, buf)
  return feed(text, 'iR', buf)
end

--- Moves the cursor left over `text`, inside the insert. `<C-g>U<Left>` is the move mini.pairs makes after the closing
--- bracket it adds (LuaScripts.BACK_OVER). Counted as Neovim counts characters: `strchars` with composing characters
--- left out, so an `e` and its combining accent are one move, as one `<Left>` goes over both.
function M.back_over(text, buf)
  return feed(vim.keycode(('<C-g>U<Left>'):rep(vim.fn.strchars(text, true))), 'i', buf)
end

--- Neovim is about to wait for a key, so it has read all it was given, unless a plug-in put it aside for a question.
function M.at_rest()
  if asking() then
    return -- the next SafeState outside the question comes here again
  end
  aside, before = false, ''
  if inside then
    late = true -- its end was not read: a plug-in may still hold the rest (inputsave())
    return
  end
  vim.on_key(nil, on_key)
end

package.loaded['neovim4eclipse.typed_keys'] = M
