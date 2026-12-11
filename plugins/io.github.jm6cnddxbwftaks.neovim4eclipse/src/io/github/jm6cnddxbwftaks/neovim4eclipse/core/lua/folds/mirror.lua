-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- The fold module's mirror (part of `neovim4eclipse.folds`; init.lua says how its files fit
-- together): Eclipse's folds as Neovim's manual folds, `set`, and what reads them back,
-- `closed`, `reopen`, `list`, `watch` and `poll` (init.lua lists what each does).
--
-- How `set` closes exactly the collapsed folds. Each fold is created open, outer first (`:fold`
-- makes a closed fold, and a range over a closed fold would grow to cover all of it: experiment
-- X3). Then the collapsed ones are closed, inner first, each with `:{l}foldclose` on one handle
-- line `l`: the first line of the fold that no open fold inside it covers. `:foldclose` closes the
-- innermost open fold on each line of its range (X11), and on a line covered only by closed inner
-- folds it closes the fold around them (X13). Example: a collapsed class on lines 1-20 whose lines
-- 1-8 are an open method is closed on line 9. When open inner folds cover every line, the first
-- line is used and the innermost of them closes instead; the next snapshot tells Eclipse.
--
-- After `zn`. `'nofoldenable'` hides every fold's state from `foldclosed()`, and Eclipse, which
-- shows what Neovim asked, has all its regions expanded. A resend (after a reconcile, say) with
-- Eclipse's states would mark them all open, and `zi` would then bring back nothing. So while the
-- window has `'nofoldenable'`, `set` first reads the states Neovim keeps: it turns folding on for
-- the length of the call (nothing is redrawn inside one call), opens the outermost closed folds
-- level by level, noting each range, and then uses those states for the folds whose range is
-- unchanged; new folds take Eclipse's. `'nofoldenable'` is set again at the end, and `zi` restores
-- the user's folds.
--
-- Kept states (`was`). Eclipse sends a fold's index in the list before (`was`) when it has not
-- collapsed or expanded it
-- since a report of Neovim's showed it the same on both sides (`editor/FoldMirror`): any change of
-- that fold's state since then is Neovim's, and Eclipse has not heard it yet. `set` reads Neovim's
-- states as after `zn` and keeps them for those folds, each from the mark of the fold it was in the
-- list before (its id is that index plus one; the marks move with the text as the folds do), so a
-- fold Eclipse now ends on another line than Neovim's (a reconcile that counts its lines
-- differently) keeps its state too, and so does one whose last line was deleted (the state is
-- read from Neovim's fold on the mark's first line, `closed_marks`).
-- When the buffer has another list than `previous` (Neovim skipped that one), a fold over the same
-- lines is used instead (a closed one by Neovim's own lines, `states_kept`); a fold
-- Eclipse changed, or a new one, takes Eclipse's state. Example: `zc` on a method while Eclipse
-- reconciles; the reconcile's list carries the method open, the report of the `zc` names the list
-- before and is dropped, yet the method stays closed, and `set` returns true so Eclipse collapses
-- it too. The same holds for a list Neovim skipped (its window showed `q:`) and Eclipse sends again.
--
-- The old folds are deleted with `:noautocmd normal! zE`: Eclipse can send folds while Neovim is in
-- insert mode, and a plain `:normal` passes through normal mode, firing `ModeChanged`, which made
-- the plug-in take insert mode as ended.
--
-- An editor that cannot fold (`folding` false; no projection, or folding turned off in it): the
-- window gets `'nofoldenable'` (window-local), so a user's `'foldmethod'` cannot hide lines that
-- Eclipse shows, and the marks and `b:neovim4eclipse_folds` (the "mirrored" flag) are removed. An
-- editor that folds but has no fold yet (a plain text in the Generic Editor) is mirrored with none:
-- its `zf` makes the editor's first fold. All options are set window-local
-- (`:setlocal`), so other windows and the user's global values are untouched.

local S = package.loaded['neovim4eclipse.folds.shared']
if not S then
  return false -- folding is off (init.lua)
end
local M, ns, setlocal = S.module, S.ns, S.setlocal
local watchers, last = {}, {}

-- An unload drops the buffer's fold list number. Why: a plug-in's `:edit!` (or its `:bunload` and a
-- read later) deletes every manual fold in the window and moves the fold marks past the buffer's
-- end, but keeps `b:` variables. With the number kept, the report read after it (a key that ran
-- `:edit!`) named the list Eclipse has, with no fold closed, and Eclipse opened its collapsed
-- folds; and a later `set` read kept states from the moved marks. Without it, that report names no
-- list (-1) and is dropped, and a `set` keeps nothing (`M.set`): every fold takes Eclipse's state.
-- NeovimSession sends the folds again after a reload of the editor's buffer. A buffer reloaded
-- while another editor is in front gets its folds when its editor is in front again, from a new
-- fold mirror, whose first send keeps nothing (outside `zn`, where only the missing number keeps
-- `M.set` from reading the moved marks).
vim.api.nvim_create_autocmd('BufUnload', {
  group = vim.api.nvim_create_augroup('neovim4eclipse_fold_lists', { clear = true }),
  callback = function(ev)
    if vim.b[ev.buf].neovim4eclipse_folds_list ~= nil then
      vim.b[ev.buf].neovim4eclipse_folds_list = nil
    end
  end,
})

-- Deletes every manual fold of the current window (zE), without ModeChanged.
-- Why: Eclipse may send folds while Neovim is in insert mode, and :normal passes through
-- normal mode on the way, which fires ModeChanged; the plug-in heard "normal" and took
-- insert mode as ended (a method typed in Eclipse then went missing). noautocmd keeps
-- that event (and the user's own autocommands) out; Neovim stays in insert mode. (Not
-- foldmethod=expr with foldexpr=0 and back: in insert mode Neovim does not recompute
-- expression folds, so the old folds stayed.)
local function delete_all_folds()
  vim.cmd('silent! noautocmd normal! zE')
end

-- The marks of buf as { first, last, index } (1-based lines, 0-based index), in index order.
local function marks(buf)
  local found = {}
  for _, m in ipairs(vim.api.nvim_buf_get_extmarks(buf, ns, 0, -1, { details = true })) do
    found[#found + 1] = { m[2] + 1, m[4].end_row + 1, m[1] - 1 }
  end
  table.sort(found, function(a, b) return a[3] < b[3] end)
  return found
end

-- The marks of buf whose fold is an outermost closed fold now, as `marks` gives them, in index
-- order. A mark names the fold that starts on its line; whether that fold is closed, and where it
-- ends, Neovim says when asked (`foldclosed`, `foldclosedend`), not the mark's end. Why: the mark's
-- end does not follow every edit as Neovim's fold does. `dd` on a fold's last line shrinks the fold
-- (3-8 becomes 3-7) while the mark, which ends at the start of the last line, keeps that line's old
-- place and ends at 8; a check of both ends took that fold as open, and its `zc` never reached
-- Eclipse. The first line follows the edits that keep the fold (probed: `dd`, `J`, `o`, `O` at
-- either end; a push of Eclipse's that replaces the fold's first line moves the mark to the
-- next line, and editor/FoldMirror sends the folds again after every changing push). The end
-- still tells apart folds that start on one line (a
-- method and its Javadoc, X3): the closed one is the mark whose end is nearest the closed fold's
-- end. Example: marks 2-10 and 2-4, `zc` on line 2 closes 2-4, so the mark 2-4 is the closed one.
local function closed_marks(buf)
  local by_line = {}
  for _, m in ipairs(marks(buf)) do
    by_line[m[1]] = by_line[m[1]] or {}
    table.insert(by_line[m[1]], m)
  end
  local found = {}
  for first, here in pairs(by_line) do
    if vim.fn.foldclosed(first) == first then -- closed, and not inside a closed fold starting earlier
      local last, best = vim.fn.foldclosedend(first), nil
      for _, m in ipairs(here) do -- in index order: on a tie the outer fold, listed first
        if not best or math.abs(m[2] - last) < math.abs(best[2] - last) then
          best = m
        end
      end
      found[#found + 1] = best
    end
  end
  table.sort(found, function(a, b) return a[3] < b[3] end)
  return found
end

function M.closed(win)
  local buf = vim.api.nvim_win_get_buf(win)
  if not vim.b[buf].neovim4eclipse_folds then
    return {}
  end
  return vim.api.nvim_win_call(win, function()
    local ids = {}
    if not vim.wo.foldenable then
      return ids -- zn: Eclipse shows every fold open, as Neovim does
    end
    for _, m in ipairs(closed_marks(buf)) do
      ids[#ids + 1] = m[3]
    end
    return ids
  end)
end

-- Opens one level of each listed fold that is an outermost closed fold now. A fold no longer closed,
-- inside another closed fold, or gone (its index past the list) is left alone. `:{first}foldopen`
-- opens one level on that line: this fold; the folds inside keep their state, so after `zM` and a
-- reopen of the class, its methods are still closed, as Vim keeps them. `:foldopen` moves neither
-- the cursor nor the view, so nothing is saved and restored as in `set`.
function M.reopen(buf, number, ids)
  if not vim.b[buf].neovim4eclipse_folds or not vim.wo.foldenable or M.list(buf) ~= number then
    return -- no folds, zn, or the indexes point into a list this buffer no longer has
  end
  local wanted = {}
  for _, id in ipairs(ids) do
    wanted[id] = true
  end
  -- Which to open is decided before any opens: opening an outer fold makes a closed fold inside
  -- it outermost, and a listed one there would otherwise open too, two levels in one call.
  local open = {}
  for _, m in ipairs(closed_marks(buf)) do
    if wanted[m[3]] then
      open[#open + 1] = m[1]
    end
  end
  for _, first in ipairs(open) do
    vim.cmd(first .. 'foldopen')
  end
end

-- The number of the fold list `set` gave the buffer, or -1 when it has none.
function M.list(buf)
  return vim.b[buf].neovim4eclipse_folds_list or -1
end

function M.watch(fn)
  watchers[#watchers + 1] = fn
end

-- Returns the ids, and whether they differ from the last list for this window and buffer (none
-- yet counts as none closed: a first poll with nothing closed is no change).
function M.poll(win)
  local ids = M.closed(win)
  local buf = vim.api.nvim_win_get_buf(win)
  local key = win .. ':' .. buf
  local joined = table.concat(ids, ',')
  local changed = (last[key] or '') ~= joined
  if changed then
    for _, fn in ipairs(watchers) do
      pcall(fn, ids, buf)
    end
  end
  last[key] = joined
  return ids, changed
end

M.watch(function(ids, buf)
  vim.api.nvim_exec_autocmds('User', { pattern = 'Neovim4EclipseFolds', modeline = false,
    data = { buf = buf, closed = ids } })
end)

-- zn in effect: the closed state of every existing fold, by 'first:last' and by index in the
-- buffer's list (true closed). Outer folds first: each closed one found is opened one level
-- (`:{first}foldopen`: this fold; the ones inside stay as they are), which makes the closed folds
-- inside it outermost for the next round. Each mark is taken once, so the rounds end.
-- By lines, a closed fold is keyed by Neovim's own lines (`foldclosedend`), not the mark's: the
-- mark's end does not follow `dd` on a fold's last line (`closed_marks`), and Eclipse sends the fold
-- with the lines it has now, which are Neovim's. Example: fold 3-8, `8Gdd`, `zc`: Neovim's fold is
-- 3-7, the mark still ends at 8, and Eclipse's next list has 3-7, which finds `3:7` closed. A mark's
-- own lines say only "open": with folds 3-9 and 3-8 and the same `dd`, the inner mark still reads
-- 3-8, which is now the outer fold's lines.
local function states_kept(buf)
  setlocal('foldenable', true)
  local closed, by_lines = {}, {}
  local opened = true
  while opened do
    opened = false
    for _, m in ipairs(closed_marks(buf)) do
      if not closed[m[3]] then
        closed[m[3]] = true
        by_lines[m[1] .. ':' .. vim.fn.foldclosedend(m[1])] = true
        vim.cmd(m[1] .. 'foldopen')
        opened = true
      end
    end
  end
  local states, by_index = by_lines, {}
  for _, m in ipairs(marks(buf)) do
    by_index[m[3]] = closed[m[3]] == true
    local key = m[1] .. ':' .. m[2]
    if states[key] == nil then
      states[key] = false -- open; a closed fold's mark lines, maybe stale, never say closed
    end
  end
  return states, by_index
end

-- The first line of folds[i] that no open fold inside it covers (see the comment above).
local function handle_line(folds, i, closed)
  local f = folds[i]
  local line = f[1]
  local moved = true
  while moved and line <= f[2] do
    moved = false
    for j = i + 1, #folds do
      local g = folds[j]
      if g[1] > f[2] then
        break -- sorted by first line: no later fold is inside f
      end
      if not closed[j] and g[2] <= f[2] and g[1] <= line and line <= g[2] then
        line, moved = g[2] + 1, true
      end
    end
  end
  return line <= f[2] and line or f[1]
end

function M.set(buf, folds, number, previous, folding)
  local view = vim.fn.winsaveview()
  local kept, kept_by_index = nil, nil
  local was_off = not vim.wo.foldenable
  local any_keep = false
  for _, f in ipairs(folds) do
    any_keep = any_keep or f[4] >= 0
  end
  -- The marks name list `previous` only if Neovim set it; otherwise match by lines.
  local by_index = vim.b[buf].neovim4eclipse_folds_list == previous
  local mirrored = #folds > 0 and vim.b[buf].neovim4eclipse_folds
  -- Read only when needed: it opens every closed fold, level by level (about 1 ms more per 1,000
  -- open folds than a plain set, 3 ms per 1,000 closed ones). Not after an unload, which took
  -- Neovim's folds and the list number with them (the BufUnload hook above): nothing to keep.
  if mirrored and vim.b[buf].neovim4eclipse_folds_list ~= nil and (any_keep or was_off) then
    kept, kept_by_index = states_kept(buf)
  end
  local differs = false
  vim.api.nvim_buf_clear_namespace(buf, ns, 0, -1)
  if not folding then
    setlocal('foldenable', false)
    if vim.b[buf].neovim4eclipse_folds then
      S.map_hand_keys(buf, false)
    end
    vim.b[buf].neovim4eclipse_folds = nil
    vim.b[buf].neovim4eclipse_folds_list = nil
    return false
  end
  setlocal('foldmethod', 'manual')
  setlocal('foldenable', true)
  setlocal('foldminlines', 0)
  delete_all_folds()
  local count = vim.api.nvim_buf_line_count(buf)
  local closed = {}
  local sent_collapsed = false -- a fold Eclipse sent collapsed (below, "zn stays")
  for i, f in ipairs(folds) do
    local first, last = f[1], math.min(f[2], count)
    closed[i] = f[3]
    local neovims = nil
    if kept and f[4] >= 0 and by_index then
      neovims = kept_by_index[f[4]]
    elseif kept and (was_off or f[4] >= 0) then
      neovims = kept[f[1] .. ':' .. f[2]]
    end
    if neovims ~= nil then
      closed[i] = neovims
      -- With 'nofoldenable' Eclipse shows every fold open whatever Neovim keeps: nothing to tell.
      differs = differs or (not was_off and neovims ~= f[3])
    end
    sent_collapsed = sent_collapsed or (f[3] and first < last)
    if first < last then
      vim.cmd(first .. ',' .. last .. 'fold')
      vim.cmd(first .. 'foldopen')
      vim.api.nvim_buf_set_extmark(buf, ns, first - 1, 0, { id = i, end_row = last - 1, end_col = 0 })
    else
      closed[i] = false -- past the end of the buffer: no fold, so nothing to close
    end
  end
  for i = #folds, 1, -1 do
    if closed[i] then
      vim.cmd(handle_line(folds, i, closed) .. 'foldclose')
    end
  end
  if not vim.b[buf].neovim4eclipse_folds then
    S.map_hand_keys(buf, true)
  end
  vim.b[buf].neovim4eclipse_folds = true
  vim.b[buf].neovim4eclipse_folds_list = number
  if mirrored and was_off then -- zn stays (states_kept turned folding on to read)
    setlocal('foldenable', false)
    -- During zn Neovim shows every fold open, and so must Eclipse: a fold Eclipse sent collapsed
    -- (one made with `:fold`, which keeps zn as in Vim; a ruler click) is told, and the read that
    -- follows expands it there. Neovim closes a new one all the same: `zi` shows it closed, as
    -- Vim's `:fold` leaves it. FOLDING.md, 3.2 "`zn`, then a resend".
    differs = differs or sent_collapsed
  end
  vim.fn.winrestview(view)
  -- No poll here: the redraw after this set tells Eclipse when the closed folds changed, and the
  -- read that follows brings Neovim's cursor, which a fold collapsed around it moved (a hand fold
  -- made by `:3,5fold` with the cursor on line 4), and any fold `set` could not close as asked
  -- (`handle_line`'s fallback), back to Eclipse. It costs one read per send that changes them.
  return differs
end
