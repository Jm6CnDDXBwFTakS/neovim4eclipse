-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- What the fold specs share (folds_spec.lua, fold_keys_spec.lua, fold_redraw_spec.lua): building a
-- buffer, sending Eclipse's folds as editor/FoldMirror does, and reading back what Neovim shows.
-- Not a spec itself (its name does not end in _spec.lua); each spec loads it with
-- `assert(loadfile(t.spec_dir .. '/folds_helpers.lua'))(t)`, which returns the helpers by name.

local t = ...

-- The snapshot's fold element, by position (see the STATE_SNAPSHOT comment).
local FOLDS, FOLDS_LIST = 13, 16

local function lines(n)
  local list = {}
  for i = 1, n do
    list[i] = 'line ' .. i
  end
  vim.api.nvim_buf_set_lines(0, 0, -1, false, list)
  return vim.api.nvim_get_current_buf()
end

local lists_sent = 0

--- Runs SET_FOLDS for the current buffer with { first, last, collapsed, was } folds (`was`, which
--- may be left out, is the fold's index in the list before, whose state Neovim keeps), numbered as
--- editor/FoldMirror numbers its lists (each list a new number; the list before is the one sent
--- last unless `previous` says otherwise). Returns the number, and what SET_FOLDS returned ('set',
--- 'kept' or nothing).
-- An empty list is an editor that cannot fold, as Eclipse sends it; `folding` true sends an empty
-- one for an editor that folds and has no fold yet.
local function set_folds(folds, previous, folding)
  local before = previous or lists_sent
  lists_sent = lists_sent + 1
  if folding == nil then
    folding = #folds > 0
  end
  local args = { tostring(vim.api.nvim_get_current_buf()), tostring(lists_sent), tostring(before),
    folding and '1' or '0' }
  for _, f in ipairs(folds) do
    vim.list_extend(args, { tostring(f[1]), tostring(f[2]), f[3] and '1' or '0', tostring(f[4] or -1) })
  end
  return lists_sent, t.run('SET_FOLDS', args)
end

--- The closed folds Neovim shows, outermost only, as 'first-last' strings.
local function shown_closed()
  local found, line = {}, 1
  while line <= vim.fn.line('$') do
    if vim.fn.foldclosed(line) == line then
      found[#found + 1] = line .. '-' .. vim.fn.foldclosedend(line)
      line = vim.fn.foldclosedend(line) + 1
    else
      line = line + 1
    end
  end
  return found
end

local function snapshot_folds()
  return t.run('STATE_SNAPSHOT', '0', '1')[FOLDS]
end

--- The snapshot's number of the fold list its folds index into.
local function snapshot_list()
  return t.run('STATE_SNAPSHOT', '0', '1')[FOLDS_LIST]
end

local function enabled()
  return t.run('FOLDS')
end
--- Runs REOPEN_FOLDS for these indexes, into the list the buffer has unless `list` is given.
local function reopen(ids, buf, list)
  buf = buf or vim.api.nvim_get_current_buf()
  local args = { tostring(buf), tostring(list or vim.b[buf].neovim4eclipse_folds_list or -1) }
  for _, id in ipairs(ids) do
    args[#args + 1] = tostring(id)
  end
  return t.run('REOPEN_FOLDS', args)
end

--- Counts a list Neovim never got (editor/FoldMirror numbered it, then sent another): the next
--- set_folds takes the number after it.
local function skip_list()
  lists_sent = lists_sent + 1
end

return { lines = lines, set_folds = set_folds,
  shown_closed = shown_closed, snapshot_folds = snapshot_folds, snapshot_list = snapshot_list,
  enabled = enabled, reopen = reopen, skip_list = skip_list }
