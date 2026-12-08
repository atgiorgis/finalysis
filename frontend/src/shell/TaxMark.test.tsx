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

/** The sheet's tax section: the switch, the block around it, and what opens under the row. */
async function taxSection() {
  const dialog = within(await screen.findByRole('dialog', { name: 'TRADER JOE S' }))
  const toggle = dialog.getByRole('switch', { name: 'Tax deductible (marked by you)' })
  const line = within(toggle.closest('.tax-mark') as HTMLElement)
  const more = dialog.getByRole('region', { name: 'Tax deductible details' })
  return { dialog, toggle, line, more, details: within(more) }
}

const FORM = { name: 'Tax deductible (marked by you): TRADER JOE S' }

test('an unmarked transaction is one row, the switch off, with nothing else until it is switched on', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN))
  const { toggle, line, more, details } = await taxSection()

  expect(toggle).not.toBeChecked()
    expect(line.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument()
  expect(more).toBeEmptyDOMElement()
  expect(more).toHaveAttribute('aria-live', 'polite')
  expect(toggle).toHaveAttribute('aria-controls', more.id)

  await user.click(toggle)
  expect(toggle).toBeChecked()
  const form = within(details.getByRole('form', FORM))
  expect(form.getByRole('button', { name: 'Save' })).toBeDisabled()
  expect(form.getByText('Nothing is saved until you choose a type and press Save.')).toBeInTheDocument()
  expect(writes).toEqual([])

  await user.click(toggle)
  expect(more).toBeEmptyDOMElement()
  expect(writes).toEqual([])
})

test('on, a type, a note and Save mark the transaction; the section closes to a summary with Edit', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), (w: Write) =>
    w.method === 'PUT' ? Response.json(MARKED) : undefined,
  )
  const { dialog, toggle, line, more, details } = await taxSection()

  await user.click(toggle)
  const form = within(details.getByRole('form', FORM))
  expect(within(form.getByRole('combobox', { name: 'Type' })).getAllByRole('option').map((o) => o.textContent)).toEqual([
    'Choose a type',
    'Charitable donation',
    'Medical',
    'Business expense',
    'Home and property',
    'Education',
    'Taxes paid',
    'Other',
  ])
  await user.selectOptions(form.getByRole('combobox', { name: 'Type' }), 'Medical')
  await user.type(form.getByRole('textbox', { name: 'Note (optional)' }), 'copay')
  await user.click(form.getByRole('button', { name: 'Save' }))

  expect(writes).toEqual([
    { method: 'PUT', url: `/api/transactions/${TXN.id}/tax-mark`, body: { taxType: 'MEDICAL', note: 'copay' } },
  ])
  expect(await dialog.findByRole('status')).toHaveTextContent('Marked tax deductible: Medical.')
  expect(more).toBeEmptyDOMElement()
  expect(toggle).toBeChecked()
  expect(line.getByText('Medical · copay')).toBeInTheDocument()
  expect(line.getByRole('button', { name: 'Edit' })).toHaveAttribute('aria-expanded', 'false')
})

test('mark all from the merchant: one request, and the counts in words', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), (w: Write) =>
    w.method === 'PUT'
      ? Response.json({ merchant: 'TRADER JOE S', taxType: 'OTHER', ruleAction: 'CREATED', marked: 1204, keptYours: 2, transfersSkipped: 0 })
      : undefined,
  )
  const { dialog, toggle, line, details } = await taxSection()

  await user.click(toggle)
  const form = within(details.getByRole('form', FORM))
  await user.selectOptions(form.getByRole('combobox', { name: 'Type' }), 'Other')
  await user.click(form.getByRole('checkbox', { name: 'Mark all from TRADER JOE S, and future ones' }))
  await user.click(form.getByRole('button', { name: 'Save' }))

  expect(writes).toEqual([
    {
      method: 'PUT',
      url: '/api/transactions/merchant-tax-mark',
      body: { merchant: 'TRADER JOE S', taxType: 'OTHER', note: '' },
    },
  ])
  expect(await dialog.findByRole('status')).toHaveTextContent(
    '1,204 TRADER JOE S transactions marked tax deductible: Other. Future ones will be marked too. ' +
      '2 you set yourself were left as you set them.',
  )
})

test('a marked transaction opens with the switch on and its type and note in a line, not expanded; Edit opens the fields', async () => {
  const user = userEvent.setup()
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(MARKED))
  const { toggle, line, more, details } = await taxSection()

  expect(toggle).toBeChecked()
  expect(line.getByText('Medical · copay')).toBeInTheDocument()
  expect(more).toBeEmptyDOMElement()

  await user.click(line.getByRole('button', { name: 'Edit' }))
  const form = within(details.getByRole('form', FORM))
  expect(form.getByRole('combobox', { name: 'Type' })).toHaveValue('MEDICAL')
  expect(form.getByRole('textbox', { name: 'Note (optional)' })).toHaveValue('copay')
  expect(form.getByRole('button', { name: 'Save mark' })).toBeDisabled()
  expect(form.queryByRole('button', { name: /Remove the mark from all/ })).not.toBeInTheDocument()
  expect(line.getByRole('button', { name: 'Close' })).toHaveAttribute('aria-expanded', 'true')

  await user.click(line.getByRole('button', { name: 'Close' }))
  expect(more).toBeEmptyDOMElement()
})

test('switching off a marked transaction with a note asks first, since the note is lost; then unmarks and collapses', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(MARKED), (w: Write) =>
    w.method === 'DELETE' ? Response.json(TXN) : undefined,
  )
  const { dialog, toggle, line, more, details } = await taxSection()

  await user.click(toggle)
  const confirm = within(details.getByRole('alertdialog', { name: 'Remove the mark and its note?' }))
  expect(confirm.getByText('Remove the mark? Its note, “copay”, is deleted with it.')).toBeInTheDocument()
  expect(writes).toEqual([])
  await user.click(confirm.getByRole('button', { name: 'Keep it' }))
  expect(more).toBeEmptyDOMElement()
  expect(toggle).toBeChecked()

  await user.click(toggle)
  await user.click(within(details.getByRole('alertdialog')).getByRole('button', { name: 'Remove the mark' }))

  expect(writes).toEqual([{ method: 'DELETE', url: `/api/transactions/${TXN.id}/tax-mark`, body: undefined }])
  expect(await dialog.findByRole('status')).toHaveTextContent('The mark was removed.')
  expect(toggle).not.toBeChecked()
  expect(more).toBeEmptyDOMElement()
  expect(line.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument()
})

test('switching off a marked transaction without a note unmarks at once', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(BY_RULE), (w: Write) =>
    w.method === 'DELETE' ? Response.json(TXN) : undefined,
  )
  const { dialog, toggle, line, details } = await taxSection()
  expect(line.getByText('Medical')).toBeInTheDocument()

  await user.click(toggle)

  expect(details.queryByRole('alertdialog')).not.toBeInTheDocument()
  expect(writes).toEqual([{ method: 'DELETE', url: `/api/transactions/${TXN.id}/tax-mark`, body: undefined }])
  expect(await dialog.findByRole('status')).toHaveTextContent('The mark was removed.')
})

test('a mark made for the whole merchant can be undone for the whole merchant, from Edit', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(BY_RULE), (w: Write) =>
    w.method === 'DELETE'
      ? Response.json({ merchant: 'TRADER JOE S', ruleRemoved: true, unmarked: 40, keptYours: 1 })
      : undefined,
  )
  const { dialog, toggle, line, details } = await taxSection()

  await user.click(line.getByRole('button', { name: 'Edit' }))
  await user.click(details.getByRole('button', { name: 'Remove the mark from all of TRADER JOE S' }))

  expect(writes).toEqual([
    { method: 'DELETE', url: '/api/transactions/merchant-tax-mark?merchant=TRADER+JOE+S', body: undefined },
  ])
  expect(await dialog.findByRole('status')).toHaveTextContent(
    'The mark was removed from 40 TRADER JOE S transactions, and future ones won’t be marked. ' +
      '1 you marked yourself keeps its mark.',
  )
})

test('a refused mark shows the API’s reason and keeps the fields open', async () => {
  const user = userEvent.setup()
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), () =>
    Response.json({ type: 'invalid', detail: 'The note is too long.' }, { status: 400 }),
  )
  const { dialog, toggle, line, details } = await taxSection()

  await user.click(toggle)
  await user.selectOptions(details.getByRole('combobox', { name: 'Type' }), 'Medical')
  await user.click(details.getByRole('button', { name: 'Save' }))

  expect(await dialog.findByRole('alert')).toHaveTextContent('The note is too long.')
  expect(dialog.queryByRole('status')).not.toBeInTheDocument()
  expect(details.getByRole('form', FORM)).toBeInTheDocument()
})

test('the switch is a real checkbox with a visible label, operable from the keyboard', async () => {
  const user = userEvent.setup()
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN))
  const { dialog, toggle, details } = await taxSection()
  expect(toggle.tagName).toBe('INPUT')
  expect(toggle).toHaveAttribute('type', 'checkbox')
  expect(toggle).toHaveAttribute('role', 'switch')
  const label = dialog.getByText('Tax deductible (marked by you)', { selector: 'label' })
  expect(label).toHaveAttribute('for', toggle.id)

  toggle.focus()
  await user.keyboard(' ')

  expect(toggle).toBeChecked()
  expect(details.getByRole('form', FORM)).toBeInTheDocument()
  await user.keyboard(' ')
  expect(toggle).not.toBeChecked()
})

test('a sheet closed before Save opens again with the switch off, and nothing was saved', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN))
  const first = await taxSection()
  await user.click(first.toggle)
  await user.selectOptions(first.details.getByRole('combobox', { name: 'Type' }), 'Medical')
  expect(first.toggle).toBeChecked()

  await user.click(first.dialog.getByRole('button', { name: 'Close' }))
  const list = await screen.findByRole('region', { name: 'Transactions list' })
  await user.click(list.querySelector('.txn-row') as HTMLElement)

  const again = await screen.findByRole('switch', { name: 'Tax deductible (marked by you)' })
  expect(again).not.toBeChecked()
  expect(screen.getByRole('region', { name: 'Tax deductible details' })).toBeEmptyDOMElement()
  expect(writes).toEqual([])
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

test('a transfer between your own accounts is the row with the switch off and disabled, and the reason', async () => {
  const transfer: Transaction = { ...TXN, isTransfer: true }
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(transfer))
  const { dialog, toggle, line, more } = await taxSection()

  expect(toggle).not.toBeChecked()
  expect(toggle).toBeDisabled()
  expect(
    dialog.getByText(
      'A transfer between your own accounts can’t be marked tax deductible. If it isn’t a transfer, mark it “not a transfer” first.',
    ),
  ).toBeInTheDocument()
  expect(more).toBeEmptyDOMElement()
})

test('a mark already on a transfer can still be removed, and skipped transfers are said', async () => {
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes({ ...MARKED, isTransfer: true }))
  const { toggle, line } = await taxSection()
  expect(toggle).toBeEnabled()
  expect(toggle).toBeChecked()

  expect(
    merchantMarkText({ merchant: 'CVS', taxType: 'MEDICAL', ruleAction: 'CREATED', marked: 3, keptYours: 0, transfersSkipped: 2 }),
  ).toBe(
    '3 CVS transactions marked tax deductible: Medical. Future ones will be marked too. ' +
      '2 transfers between your own accounts were not marked.',
  )
})
