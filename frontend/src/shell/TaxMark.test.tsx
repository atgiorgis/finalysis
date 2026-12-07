import '@testing-library/jest-dom/vitest'
import { cleanup, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { Transaction } from '../api'
import { fixtures } from '../test/fixtures'
import { renderApp, type Write } from '../test/renderApp'
import { merchantMarkText, merchantUnmarkText } from './TaxMark'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const TXN = fixtures.transactionDetail
const SEPTEMBER = '/api/transactions?from=2026-09-01&to=2026-09-30&page=0&size=50'
const MARKED: Transaction = { ...TXN, taxDeductible: true, taxType: 'MEDICAL', taxNote: 'copay', taxSource: 'USER' }
const BY_RULE: Transaction = { ...MARKED, taxNote: null, taxSource: 'RULE' }

const routes = (txn: Transaction): Record<string, unknown> => ({
  [SEPTEMBER]: fixtures.transactionsPage,
  [`/api/transactions/${TXN.id}`]: txn,
})

async function taxForm() {
  const dialog = await screen.findByRole('dialog', { name: 'TRADER JOE S' })
  return within(within(dialog).getByRole('form', { name: 'Tax deductible (marked by you): TRADER JOE S' }))
}

test('the sheet marks a transaction with a type and a note, and says so', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), (w: Write) =>
    w.method === 'PUT' ? Response.json(MARKED) : undefined,
  )
  const form = await taxForm()

  expect(form.getByRole('button', { name: 'Mark tax deductible' })).toBeDisabled()
  expect(form.queryByRole('button', { name: 'Remove the mark' })).not.toBeInTheDocument()
  expect(
    within(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' }))
      .getAllByRole('option')
      .map((o) => o.textContent),
  ).toEqual([
    'Choose a type',
    'Charitable donation',
    'Medical',
    'Business expense',
    'Home and property',
    'Education',
    'Taxes paid',
    'Other',
  ])
  await user.selectOptions(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Medical')
  await user.type(form.getByRole('textbox', { name: 'Note (optional)' }), 'copay')
  await user.click(form.getByRole('button', { name: 'Mark tax deductible' }))

  expect(writes).toEqual([
    { method: 'PUT', url: `/api/transactions/${TXN.id}/tax-mark`, body: { taxType: 'MEDICAL', note: 'copay' } },
  ])
  expect(await form.findByRole('status')).toHaveTextContent('Marked tax deductible: Medical.')
  expect(form.getByRole('button', { name: 'Remove the mark' })).toBeInTheDocument()
})

test('mark all from the merchant: one request, and the counts in words', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), (w: Write) =>
    w.method === 'PUT'
      ? Response.json({ merchant: 'TRADER JOE S', taxType: 'OTHER', ruleAction: 'CREATED', marked: 1204, keptYours: 2, transfersSkipped: 0 })
      : undefined,
  )
  const form = await taxForm()

  await user.selectOptions(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Other')
  await user.click(form.getByRole('checkbox', { name: 'Mark all from TRADER JOE S, and future ones' }))
  await user.click(form.getByRole('button', { name: 'Mark tax deductible' }))

  expect(writes).toEqual([
    {
      method: 'PUT',
      url: '/api/transactions/merchant-tax-mark',
      body: { merchant: 'TRADER JOE S', taxType: 'OTHER', note: '' },
    },
  ])
  expect(await form.findByRole('status')).toHaveTextContent(
    '1,204 TRADER JOE S transactions marked tax deductible: Other. Future ones will be marked too. ' +
      '2 you set yourself were left as you set them.',
  )
})

test('a marked transaction shows its type and note, and the mark can be removed', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(MARKED), (w: Write) =>
    w.method === 'DELETE' ? Response.json(TXN) : undefined,
  )
  const form = await taxForm()

  expect(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' })).toHaveValue('MEDICAL')
  expect(form.getByRole('textbox', { name: 'Note (optional)' })).toHaveValue('copay')
  expect(form.getByRole('button', { name: 'Save mark' })).toBeDisabled()
  expect(form.queryByRole('button', { name: /Remove the mark from all/ })).not.toBeInTheDocument()
  await user.click(form.getByRole('button', { name: 'Remove the mark' }))

  expect(writes).toEqual([{ method: 'DELETE', url: `/api/transactions/${TXN.id}/tax-mark`, body: undefined }])
  expect(await form.findByRole('status')).toHaveTextContent('The mark was removed.')
  expect(form.queryByRole('button', { name: 'Remove the mark' })).not.toBeInTheDocument()
})

test('a mark made for the whole merchant can be undone for the whole merchant', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(BY_RULE), (w: Write) =>
    w.method === 'DELETE'
      ? Response.json({ merchant: 'TRADER JOE S', ruleRemoved: true, unmarked: 40, keptYours: 1 })
      : undefined,
  )
  const form = await taxForm()

  await user.click(form.getByRole('button', { name: 'Remove the mark from all of TRADER JOE S' }))

  expect(writes).toEqual([
    { method: 'DELETE', url: '/api/transactions/merchant-tax-mark?merchant=TRADER+JOE+S', body: undefined },
  ])
  expect(await form.findByRole('status')).toHaveTextContent(
    'The mark was removed from 40 TRADER JOE S transactions, and future ones won’t be marked. ' +
      '1 you marked yourself keeps its mark.',
  )
})

test('a refused mark shows the API’s reason', async () => {
  const user = userEvent.setup()
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), () =>
    Response.json({ type: 'invalid', detail: 'The note is too long.' }, { status: 400 }),
  )
  const form = await taxForm()

  await user.selectOptions(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Medical')
  await user.click(form.getByRole('button', { name: 'Mark tax deductible' }))

  expect(await form.findByRole('alert')).toBeInTheDocument()
  expect(form.queryByRole('status')).not.toBeInTheDocument()
})

test('the sentences for one transaction, for none kept, and for a merchant without a rule', () => {
  expect(merchantMarkText({ merchant: 'CVS', taxType: 'MEDICAL', ruleAction: 'CREATED', marked: 1, keptYours: 1, transfersSkipped: 0 })).toBe(
    '1 CVS transaction marked tax deductible: Medical. Future ones will be marked too. ' +
      '1 you set yourself was left as you set it.',
  )
  expect(merchantMarkText({ merchant: 'CVS', taxType: 'MEDICAL', ruleAction: 'UPDATED', marked: 6, keptYours: 0, transfersSkipped: 0 })).toBe(
    '6 CVS transactions marked tax deductible: Medical. Future ones will be marked too.',
  )
  expect(merchantUnmarkText({ merchant: 'CVS', ruleRemoved: true, unmarked: 1, keptYours: 3 })).toBe(
    'The mark was removed from 1 CVS transaction, and future ones won’t be marked. 3 you marked yourself keep theirs.',
  )
  expect(merchantUnmarkText({ merchant: 'CVS', ruleRemoved: false, unmarked: 0, keptYours: 0 })).toBe(
    'CVS had no mark for all of its transactions.',
  )
})

// ---- transfers can't be marked (docs/plans/phase-10.md §20.6)

test('a transfer between your own accounts shows why it can’t be marked, instead of the form', async () => {
  const transfer: Transaction = { ...TXN, isTransfer: true }
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(transfer))
  const dialog = within(await screen.findByRole('dialog', { name: 'TRADER JOE S' }))

  expect(
    dialog.getByText(
      'A transfer between your own accounts can’t be marked tax deductible. If it isn’t a transfer, mark it “not a transfer” first.',
    ),
  ).toBeInTheDocument()
  expect(dialog.queryByRole('form', { name: /Tax deductible/ })).not.toBeInTheDocument()
})

test('a mark already on a transfer can still be removed, and skipped transfers are said', async () => {
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes({ ...MARKED, isTransfer: true }))
  const form = await taxForm()
  expect(form.getByRole('button', { name: 'Remove the mark' })).toBeInTheDocument()

  expect(
    merchantMarkText({ merchant: 'CVS', taxType: 'MEDICAL', ruleAction: 'CREATED', marked: 3, keptYours: 0, transfersSkipped: 2 }),
  ).toBe(
    '3 CVS transactions marked tax deductible: Medical. Future ones will be marked too. ' +
      '2 transfers between your own accounts were not marked.',
  )
})
