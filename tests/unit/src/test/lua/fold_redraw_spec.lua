-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- The fold module's redraw trigger (core/lua/folds/redraw.lua; docs/design/FOLDING.md, 3.2 "A
-- second trigger, redraw"): a fold opened or closed without a key is told to Eclipse once, numbered.
-- The mirror itself is folds_spec.lua; the fold keys, fold_keys_spec.lua.

local t = ...

local h = assert(loadfile(t.spec_dir .. '/folds_helpers.lua'))(t)
local lines = h.lines
local set_folds = h.set_folds
local shown_closed = h.shown_closed
local snapshot_folds = h.snapshot_folds
local enabled = h.enabled
local reopen = h.reopen

-- ---- the redraw trigger: fold changes without a key ----
-- Headless Neovim draws nothing, so the decoration provider never runs here; the specs call its
-- scheduled callback, poll_after_redraw, as it runs after a redraw. The UI test
-- FoldingEndToEndTest covers the redraw itself.

local function after_redraw()
  return package.loaded['neovim4eclipse.folds'].poll_after_redraw()
end

t.test('a fold closed without a key is told to Eclipse once, with no state in the notice', function()
  t.setup()
  enabled()
  local buf = lines(20)
  set_folds({ { 3, 8, false }, { 10, 15, false } })
  snapshot_folds() -- what Eclipse heard last: nothing closed
  t.forget()
  vim.cmd('10foldclose') -- as a plug-in's timer does it
  t.eq(true, after_redraw())
  local told = t.sent('eclipse_folds_changed')
  t.eq(1, #told)
  t.eq(buf, told[1][1])
  local number = told[1][2]
  t.eq(package.loaded['neovim4eclipse.folds'].notices(), number, 'numbered: the snapshot says the last one')
  t.eq(false, after_redraw(), 'the same list again: nothing more')
  t.eq(1, #t.sent('eclipse_folds_changed'))
  t.eq({ 1 }, snapshot_folds(), 'Eclipse reads the state itself')
  vim.cmd('10foldopen')
  after_redraw()
  t.eq(number + 1, t.sent('eclipse_folds_changed')[2][2], 'the next notice, the next number')
end)

t.test('a change a key\'s snapshot already reported is not told again', function()
  t.setup()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.type('3Gzc')
  t.eq({ 0 }, snapshot_folds())
  t.forget()
  t.eq(false, after_redraw())
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('a first poll with nothing closed tells nothing: the folds were just set', function()
  t.setup()
  enabled()
  lines(20)
  set_folds({ { 3, 8, false } })
  t.forget()
  t.eq(false, after_redraw(), 'as after attach, or in a new window on the buffer')
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('a buffer whose folds are not mirrored tells nothing', function()
  t.setup()
  enabled()
  lines(20)
  vim.cmd('3,8fold')
  t.forget()
  t.eq(false, after_redraw())
  t.eq({}, t.sent('eclipse_folds_changed'))
end)

t.test('two folds starting on one line are told apart', function()
  enabled()
  lines(12)
  set_folds({ { 2, 10, false }, { 2, 4, false } })
  t.type('2Gzc')
  t.eq({ 1 }, snapshot_folds(), 'zc closes the inner one first')
  t.type('zc')
  t.eq({ 0 }, snapshot_folds())
end)

t.test('a fold whose last line was deleted is still named when closed, and reopened', function()
  enabled()
  lines(30)
  set_folds({ { 1, 20, false }, { 3, 8, false } })
  t.type('8Gdd') -- the fold is 3-7; its mark, which ends at the start of its last line, ends at 8
  t.type('3Gzc')
  t.eq({ 1 }, snapshot_folds(), 'Neovim\'s fold on the mark\'s first line is closed')
  reopen({ 1 })
  t.eq({}, shown_closed())
end)

t.test('two folds starting on one line, the inner one\'s last line deleted, are still told apart', function()
  enabled()
  lines(12)
  set_folds({ { 2, 10, false }, { 2, 4, false } })
  t.type('4Gdd') -- folds 2-9 and 2-3; the inner mark still ends at 4
  t.type('2Gzc')
  t.eq({ 1 }, snapshot_folds(), 'the inner one: its mark\'s end is nearest the closed fold\'s')
  t.type('zc')
  t.eq({ 0 }, snapshot_folds())
end)

t.test('folds move with edits above them', function()
  enabled()
  lines(20)
  set_folds({ { 5, 8, true } })
  vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'new 1', 'new 2' })
  t.eq({ '7-10' }, shown_closed())
  t.eq({ 0 }, snapshot_folds())
end)
