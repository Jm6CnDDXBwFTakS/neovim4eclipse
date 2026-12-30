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
-- So Neovim is not given the text itself. It is given one key that does nothing, a mark, for each letter, and the letters
-- stay here (`waiting`). When Neovim reads a mark (`vim.on_key`), the next letter is put in
-- front of all other keys, so that it is read next, and only if an insert is open in the text's buffer. Else the letter
-- is dropped. Example: for `ab` Neovim has MARK MARK MARK to read (the third is the text's end, below). At the first one
-- it has `a` MARK MARK, then MARK MARK, then `b` MARK. Nothing is lost: Eclipse writes the document's lines to Neovim
-- behind the text in any case (KeyInput), and `.` lacks the dropped letters then.
--
-- Why not the letters, and a mark that says "the text's" in front of each one: a handler's own getchar() takes keys
-- without vim.on_key hearing of them (Neovim keeps them from it on purpose, `:help vim.on_key()`). One that took the marks
-- alone would leave a letter that nobody knows for the text's, and in Normal mode that letter is a command: `D`. The
-- marks it takes now only cost the text its last letters.
--
-- All other keys are the user's or a plug-in's, and stay, wherever they come between the marks: the answer to a question a
-- plug-in asks in the middle of the text, say.
--
-- Text that comes too late. A plug-in may put the text aside (inputsave()) and bring it back only once Neovim has waited
-- for a key outside a question (inputrestore() in vim.schedule or a timer). Which insert is open by then says nothing, so
-- the rest is thrown away, in an insert too. Another text may have been given meanwhile, so each text has a mark of its
-- own (MARKS), and its letters are typed only until Neovim waits for a key.
local M = {}
local on_key = vim.api.nvim_create_namespace('neovim4eclipse_typed_keys')

-- What Neovim is given for each letter: the release of a mouse button nobody pressed ("back" or "forward"), with or
-- without modifiers, which nothing else feeds. It is never handled: heard, and thrown away. They take turns, and there are
-- more than one insert's text needs (KeyInput.typeAtBase): a text put aside is not taken for a later one of that insert.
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
-- In `waiting`, behind a text's letters. Its mark, one more than the text has letters, brings none and has a second use. A
-- plug-in's `vim.on_key` may hold a letter that Neovim has already read: if that is the last one, no letter is left to
-- come, though this one is not in the buffer yet. With one more mark behind it, LuaScripts.SAFE_STATE_NOTICE still answers
-- 'typed' then.
local END = false

--- How many texts were given so far.
local given = 0
--- For each mark with a text on its way: `keys`, its letters and END; `at`, how many of them its marks have called for;
--- and `due`, the letter put in front last, nil once it was heard, with `turn`, its number among all letters put in front.
local waiting = {}
--- How many letters were put in front so far.
local turns = 0
--- The marks of the texts whose letters an insert takes, as keys of the table: those given since Neovim waited for a key.
local taken = {}
--- The key heard last, if it was a letter of the text and the insert took it.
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

--- Whether a letter of the text's would now be a command, or go into a plug-in's buffer.
local function wrong_place()
  return not is_typing('iR') or vim.api.nvim_get_current_buf() ~= home
end

--- The next letter of the mark's text, for the mark just read; nil if there is none, or the text is too late.
local function next_letter(mark)
  local text = waiting[mark]
  if not text then
    return nil -- an error threw the text's other marks away, and a later text took its place (feed)
  end
  text.at, text.due = text.at + 1, nil
  if text.at == #text.keys then
    waiting[mark] = nil
  end
  local letter = text.keys[text.at]
  if letter == END or not taken[mark] or wrong_place() then
    return nil
  end
  turns = turns + 1
  text.due, text.turn = letter, turns
  return letter
end

--- Whether the key just read is a letter that a mark brought. It is not remembered any longer then.
local function is_due(key)
  local newest = nil
  for _, text in pairs(waiting) do -- nearly always one
    -- Two texts can have the same letter due, one of them put aside. The one put in front last is read first.
    if text.due == key and (not newest or text.turn > newest.turn) then
      newest = text
    end
  end
  if newest then
    newest.due = nil
  end
  return newest ~= nil
end

--- vim.on_key's callback; '' throws the key away.
---
--- A letter is looked at again as it is read itself, for a plug-in's own vim.on_key may do anything at the mark: end the
--- insert, put a key of its own in front (`<Esc>`) or put all keys aside. So a letter is remembered (`due`) until it is
--- heard, or until the next mark of its text is: that one stands behind it, so somebody's getchar() has taken the letter.
---
--- The letter is dropped then outside the insert only, not for being late. An error can throw it away with the marks behind
--- it, and it stays remembered. The same letter from elsewhere, out of `.` or a mapping, would be taken for it: in an insert
--- it is typed all the same, and only a Normal-mode command of that letter is lost, once. The price: a letter that was
--- already in front when a plug-in put all keys aside is typed if it comes back late into an insert.
---
--- One key can be heard twice: if a plug-in's vim.on_key ends the insert at it, Neovim puts it back and reads it again, in
--- Normal mode. Behind a letter comes a mark, so the same key at once behind it is that letter again.
---
--- `typed` is not empty for a key the user typed (nvim_input), which is never the text's.
---
--- Not covered: a plug-in's vim.on_key that itself has Neovim run all waiting keys (nvim_feedkeys with `x`). Neovim calls
--- no vim.on_key inside another, so the letter put in front then is not looked at; the marks behind it bring no more.
local function hear(key, typed)
  local again = key == just_taken
  just_taken = nil
  if IS_MARK[key] then
    local letter = next_letter(key)
    if letter then
      -- `i`: in front of the marks and all else that waits; the rest as in `feed`
      vim.api.nvim_feedkeys(letter, 'in', true)
    end
    return ''
  end
  if typed == '' and (is_due(key) or again) then
    if wrong_place() then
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
--- that waits at each key it reads, so a long one is slow (20,000 characters: about a second).
local function feed(keys, modes, buf)
  local current = vim.api.nvim_get_current_buf()
  if not is_typing(modes) or (buf ~= 0 and buf ~= current) then
    return false
  end
  given = given + 1
  local mark = MARKS[given % #MARKS + 1]
  -- The mark may have a text already. One given since Neovim waited for a key is still to be typed: the new one goes behind
  -- it. An older one is too late, or an error threw its marks away: it is dropped, or its letters would come first now.
  local text = taken[mark] and waiting[mark] or { keys = {}, at = 0 }
  vim.list_extend(text.keys, keys)
  table.insert(text.keys, END)
  home, taken[mark], waiting[mark] = current, true, text
  vim.on_key(hear, on_key) -- until no text is on its way (at_rest): it costs time at every key
  -- `n`: no mapping. The last argument: a letter is raw (`<` is a `<`, Neovim's special byte 0x80 is escaped); special
  -- keys, as the marks and back_over's <Left>, stay as they are.
  vim.api.nvim_feedkeys(mark:rep(#keys + 1), 'n', true)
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
  taken, just_taken = {}, nil
  if not next(waiting) then -- else a plug-in may still hold a rest (inputsave()), or marks were lost
    vim.on_key(nil, on_key)
  end
end

package.loaded['neovim4eclipse.typed_keys'] = M
