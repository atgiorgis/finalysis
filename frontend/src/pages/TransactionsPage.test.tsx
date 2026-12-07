import '@testing-library/jest-dom/vitest'
import { cleanup, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { Transaction } from '../api'
import { fixtures, merchantGroupsFixture } from '../test/fixtures'
import { renderApp } from '../test/renderApp'
import { merchantCategoryText } from './TransactionsPage'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const MINUS = '−'
const SEPTEMBER = '/api/transactions?from=2026-09-01&to=2026-09-30&page=0&size=50'
const GROUPS = '/api/transactions/uncategorized-merchants?page=0&size=50'
const KIOSK_ROWS = '/api/transactions?uncategorized=true&merchant=CORNER+KIOSK&page=0&size=50'
const BARE_ROWS = '/api/transactions?uncategorized=true&noMerchant=true&page=0&size=50'

/** Two transactions waiting for a category, from the captured one: one the AI left, one marked not a transfer. */
const waiting: Transaction[] = [
  { ...fixtures.transactionDetail, category: null, categorySource: null, aiReviewReason: 'LOW_CONFIDENCE' },
  {
    ...fixtures.transactionDetail,
    id: 9001,
    merchant: 'CORNER KIOSK',
    category: null,
    categorySource: null,
    transferExcluded: true,
  },
]

const ROUTES: Record<string, unknown> = {
  [SEPTEMBER]: fixtures.transactionsPage,
  // Ten years of one merchant are one row: 256 transactions, then 2, then the ones without a merchant.
  [GROUPS]: merchantGroupsFixture([
    { merchant: 'PAYPAL', count: 256, firstDate: '2016-11-03', lastDate: '2026-09-28' },
    { merchant: 'CORNER KIOSK', count: 2, firstDate: '2019-03-31', lastDate: '2026-09-30' },
    { merchant: null, count: 1, firstDate: '2021-07-09' },
  ]),
  [KIOSK_ROWS]: { items: waiting, page: 0, size: 50, total: 2 },
  [BARE_ROWS]: {
    items: [{ ...waiting[0], id: 9002, merchant: null, rawDescription: 'CHECK 1042', txnDate: '2021-07-09' }],
    page: 0,
    size: 50,
    total: 1,
  },
  '/api/review-queue': fixtures.reviewQueue,
  [`/api/transactions/${fixtures.transactionDetail.id}`]: fixtures.transactionDetail,
}

test('the month’s transactions, newest first, with their count and Show more', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp('/transactions?month=2026-09', ROUTES)

  const list = await screen.findByRole('region', { name: 'Transactions list' })
  expect(requests).toContain(SEPTEMBER)
  expect(within(list).getByText('265 transactions in September 2026')).toBeInTheDocument()
  const rows = list.querySelectorAll('.txn-row')
  expect(rows).toHaveLength(25)
  expect(rows[0]).toHaveTextContent(`Sep 30TRADER JOE SApex Visa (travel card) · Groceries${MINUS}$74.09`)
  expect(rows[1]).toHaveTextContent('ONLINE PAYMENT THANK YOUSummit Cash Card · Transfer · transfer$467.76')

  await user.click(within(list).getByRole('button', { name: 'Show more' }))
  expect(requests).toContain('/api/transactions?from=2026-09-01&to=2026-09-30&page=1&size=50')
})

test('the filters go in the URL and in the request', async () => {
  const user = userEvent.setup()
  const { requests, location } = renderApp('/transactions?month=2026-09', ROUTES)

  await screen.findByRole('region', { name: 'Transactions list' })
  await user.selectOptions(screen.getByRole('combobox', { name: 'Category' }), 'Groceries')
  expect(location()).toBe('/transactions?month=2026-09&category=2')
  expect(requests).toContain('/api/transactions?from=2026-09-01&to=2026-09-30&categoryId=2&page=0&size=50')

  await user.selectOptions(screen.getByRole('combobox', { name: 'Account' }), 'Apex Visa (travel card)')
  expect(requests).toContain(
    '/api/transactions?from=2026-09-01&to=2026-09-30&categoryId=2&accountId=3&page=0&size=50',
  )

  await user.selectOptions(screen.getByRole('combobox', { name: 'Category' }), 'Uncategorized')
  expect(requests).toContain(
    '/api/transactions?from=2026-09-01&to=2026-09-30&uncategorized=true&accountId=3&page=0&size=50',
  )
})

test('a month from the picker changes the dates asked for', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp('/transactions?month=2026-09', ROUTES)

  await user.selectOptions(await screen.findByRole('combobox', { name: 'Month' }), '2026-06')

  expect(requests).toContain('/api/transactions?from=2026-06-01&to=2026-06-30&page=0&size=50')
})

test('a row opens its sheet', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/transactions?month=2026-09', ROUTES)

  const list = await screen.findByRole('region', { name: 'Transactions list' })
  await user.click(list.querySelectorAll<HTMLElement>('.txn-row')[0])

  expect(location()).toBe(`/transactions?month=2026-09&txn=${fixtures.transactionDetail.id}`)
  expect(await screen.findByRole('dialog', { name: 'TRADER JOE S' })).toBeInTheDocument()
})

test('to review: one row per merchant, most transactions first, with its count and its dates with their years', async () => {
  const { requests } = renderApp('/transactions?month=2026-09&view=review', ROUTES)

  const section = await screen.findByRole('region', { name: 'Needs a category' })
  expect(await within(section).findByText(/259 transactions from 3 merchants, every month/)).toBeInTheDocument()
  expect(requests).toContain(GROUPS)
  const groups = [...section.querySelectorAll('.merchant-group')]
  expect(groups).toHaveLength(3)
  expect(groups[0]).toHaveTextContent('PAYPAL256 transactions · Nov 3, 2016 to Sep 28, 2026')
  expect(groups[1]).toHaveTextContent('CORNER KIOSK2 transactions · Mar 31, 2019 to Sep 30, 2026')
  expect(groups[2]).toHaveTextContent('No merchant1 transaction · Jul 9, 2021')
  // No transaction row is read or shown until a merchant is opened.
  expect(section.querySelectorAll('.txn-row')).toHaveLength(0)
  expect(requests.filter((r) => r.startsWith('/api/transactions?uncategorized=true'))).toEqual([])
  expect(screen.getByRole('button', { name: 'To review' })).toHaveAttribute('aria-pressed', 'true')
})

test('to review: Show transactions opens a merchant’s rows, with the year and why they wait, each opening its sheet', async () => {
  const user = userEvent.setup()
  const { requests, location } = renderApp('/transactions?view=review', ROUTES)

  const section = await screen.findByRole('region', { name: 'Needs a category' })
  const show = await within(section).findByRole('button', { name: 'Show the transactions of CORNER KIOSK' })
  expect(show).toHaveAttribute('aria-expanded', 'false')
  await user.click(show)

  expect(requests).toContain(KIOSK_ROWS)
  const group = show.closest('li')!
  await vi.waitFor(() => expect(group.querySelectorAll('.txn-row')).toHaveLength(2))
  const rows = group.querySelectorAll('.txn-row')
  expect(rows[0]).toHaveTextContent('Sep 30, 2026')
  expect(rows[0]).toHaveTextContent('Uncategorized · Corgi wasn’t sure')
  expect(rows[1]).toHaveTextContent('Uncategorized · marked not a transfer')
  expect(within(group).getByRole('button', { name: 'Hide the transactions of CORNER KIOSK' })).toHaveAttribute(
    'aria-expanded',
    'true',
  )

  await user.click(rows[0])
  expect(location()).toBe(`/transactions?view=review&txn=${fixtures.transactionDetail.id}`)
})

test('to review: one action gives a merchant’s transactions a category, and says what the API did', async () => {
  const user = userEvent.setup()
  const { writes, requests } = renderApp('/transactions?view=review', ROUTES, (w) =>
    w.url === '/api/transactions/merchant-category'
      ? Response.json({ merchant: 'PAYPAL', categoryId: 2, categorized: 255, left: 1 })
      : undefined,
  )

  const section = await screen.findByRole('region', { name: 'Needs a category' })
  const assign = await within(section).findByRole('button', { name: 'Assign to all 256' })
  expect(assign).toBeDisabled()
  await user.selectOptions(within(section).getByRole('combobox', { name: 'Category for PAYPAL' }), 'Groceries')
  const before = requests.filter((r) => r === GROUPS).length
  await user.click(assign)

  expect(writes).toEqual([
    { method: 'PUT', url: '/api/transactions/merchant-category', body: { merchant: 'PAYPAL', categoryId: 2 } },
  ])
  expect(await within(section).findByRole('status')).toHaveTextContent(
    '255 transactions of PAYPAL saved as Groceries, and future ones will follow. 1 is left: open it to set it.',
  )
  await vi.waitFor(() => expect(requests.filter((r) => r === GROUPS).length).toBeGreaterThan(before))
})

test('to review: a refused assignment is said, and the transactions without a merchant have no action', async () => {
  const user = userEvent.setup()
  renderApp('/transactions?view=review', ROUTES, (w) =>
    w.url === '/api/transactions/merchant-category'
      ? Response.json({ type: 'x', title: 'Busy', status: 409, detail: 'A run is in progress.' }, { status: 409 })
      : undefined,
  )

  const section = await screen.findByRole('region', { name: 'Needs a category' })
  await user.selectOptions(await within(section).findByRole('combobox', { name: 'Category for CORNER KIOSK' }), 'Dining')
  await user.click(within(section).getByRole('button', { name: 'Assign to all 2' }))
  expect(await within(section).findByRole('alert')).toHaveTextContent('Couldn’t save it: A run is in progress.')

  const bare = within(section).getByRole('button', { name: 'Show the transactions of No merchant' }).closest('li')!
  expect(within(bare).queryByRole('combobox')).not.toBeInTheDocument()
  expect(bare).toHaveTextContent('each one is set on its own')
  await user.click(within(bare).getByRole('button', { name: 'Show the transactions of No merchant' }))
  expect(await within(bare).findByText('CHECK 1042')).toBeInTheDocument()
  expect(bare.querySelector('.txn-row')).toHaveTextContent('Jul 9, 2021')
})

test('what an assignment did, from the response’s counts', () => {
  const result = { merchant: 'PAYPAL', categoryId: 2, categorized: 256, left: 0 }
  expect(merchantCategoryText(result, 'Shopping')).toBe(
    '256 transactions of PAYPAL saved as Shopping, and future ones will follow.',
  )
  expect(merchantCategoryText({ ...result, categorized: 1, left: 3 }, 'Shopping')).toBe(
    '1 transaction of PAYPAL saved as Shopping, and future ones will follow. 3 are left: open them to set each one.',
  )
  expect(merchantCategoryText({ ...result, categorized: 0, left: 1 }, 'Shopping')).toBe(
    'No PAYPAL transaction changed. 1 is left: open it to set it.',
  )
})

test('a statement’s rows show the year, a month’s rows leave it to the heading', async () => {
  renderApp(`/transactions?month=2026-09&statement=${fixtures.statementDetail.id}`, {
    ...ROUTES,
    '/api/transactions': fixtures.transactionsStatement,
    [`/api/statements/${fixtures.statementDetail.id}`]: fixtures.statementDetail,
  })
  const list = await screen.findByRole('region', { name: 'Transactions list' })
  await within(list).findByText(/in this statement/)
  expect(list.querySelector('.txn-date')).toHaveTextContent(/, 20\d\d$/)
  cleanup()

  renderApp('/transactions?month=2026-09', ROUTES)
  const month = await screen.findByRole('region', { name: 'Transactions list' })
  await within(month).findByText(/in September 2026/)
  expect(month.querySelector('.txn-date')).toHaveTextContent(/^[A-Z][a-z]{2} \d{1,2}$/)
})

test('to review: transfers without a match, and the other kinds link to the Import tab', async () => {
  renderApp('/transactions?view=review', ROUTES)

  const transfers = await screen.findByRole('region', { name: 'Transfers without a match' })
  expect(await within(transfers).findAllByRole('button')).toHaveLength(8)
  expect(within(transfers).getAllByRole('button')[0]).toHaveTextContent('ONLINE TRANSFER TO SAVINGS XXXXXX1002')
  const elsewhere = screen.getByRole('region', { name: 'Also in the review queue' })
  expect(within(elsewhere).getByText('1 statement needs review')).toBeInTheDocument()
  expect(elsewhere).not.toHaveTextContent('Phase 8')
  expect(within(elsewhere).getByRole('link', { name: 'Resolve them on the Import tab' })).toHaveAttribute(
    'href',
    '/import#review',
  )
})

test('nothing to review says so', async () => {
  renderApp('/transactions?view=review', {
    ...ROUTES,
    [GROUPS]: merchantGroupsFixture([]),
    '/api/review-queue': {
      counts: { ...fixtures.reviewQueue.counts, statements: 0, suggestedOneSidedTransfers: 0 },
      items: [],
    },
  })

  expect(await screen.findByText('Every transaction has a category.')).toBeInTheDocument()
  expect(await screen.findByText('None.')).toBeInTheDocument()
  expect(screen.queryByRole('region', { name: 'Also in the review queue' })).not.toBeInTheDocument()
})

test('a failed list read is said plainly', async () => {
  renderApp('/transactions?month=2026-09', { ...ROUTES, [SEPTEMBER]: undefined })

  expect(await screen.findByText(/Couldn’t load the transactions/)).toBeInTheDocument()
})

test('a statement filter (the Import tab’s link) lists that statement’s rows, with a chip that clears it', async () => {
  const user = userEvent.setup()
  const STATEMENT = `/api/transactions?statementId=${fixtures.statementDetail.id}&page=0&size=50`
  const { requests, location } = renderApp(`/transactions?month=2026-09&statement=${fixtures.statementDetail.id}`, {
    ...ROUTES,
    [STATEMENT]: fixtures.transactionsStatement,
    [`/api/statements/${fixtures.statementDetail.id}`]: fixtures.statementDetail,
  })

  const chip = await screen.findByText('Statement May 1, 2026 to May 27, 2026')
  const list = await screen.findByRole('region', { name: 'Transactions list' })
  expect(list).toHaveTextContent(`${fixtures.transactionsStatement.total} transactions in this statement`)
  expect(list.querySelectorAll('.txn-row')).toHaveLength(fixtures.transactionsStatement.items.length)
  // Every row the statement owns, whatever its month: no date range in the request.
  expect(requests).toContain(STATEMENT)
  expect(requests).not.toContain(SEPTEMBER)

  await user.click(within(chip).getByRole('button', { name: 'Clear the statement filter' }))
  expect(location()).toBe('/transactions?month=2026-09')
  expect(await screen.findByText(/transactions in September 2026/)).toBeInTheDocument()
  expect(requests).toContain(SEPTEMBER)
})

test('a statement that can’t be read keeps its filter, says so, and can be cleared', async () => {
  renderApp('/transactions?month=2026-09&statement=999', {
    ...ROUTES,
    '/api/transactions?statementId=999&page=0&size=50': { items: [], page: 0, size: 50, total: 0 },
  })

  expect(await screen.findByText('Statement 999')).toBeInTheDocument()
  expect(await screen.findByText(/Couldn’t read the statement/)).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Clear the statement filter' })).toBeInTheDocument()
})

// ---- the tax-deductible mark (docs/plans/phase-10.md §18)

test('the tax filter and the whole-year view go to the API as the mark, its type and the year’s dates', async () => {
  const user = userEvent.setup()
  const MARKED = '/api/transactions?from=2026-09-01&to=2026-09-30&taxDeductible=true&page=0&size=50'
  const MEDICAL_YEAR =
    '/api/transactions?from=2026-01-01&to=2026-12-31&taxDeductible=true&taxType=MEDICAL&page=0&size=50'
  const marked: Transaction = { ...fixtures.transactionDetail, taxDeductible: true, taxType: 'MEDICAL', taxSource: 'USER' }
  const { requests, location } = renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [MARKED]: { items: [marked], page: 0, size: 50, total: 1 },
    [MEDICAL_YEAR]: { items: [marked, { ...marked, id: 9100, txnDate: '2026-02-03' }], page: 0, size: 50, total: 2 },
  })
  await screen.findByRole('region', { name: 'Transactions list' })

  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked, any type')
  expect(await screen.findByText('1 transaction in September 2026')).toBeInTheDocument()
  expect(requests).toContain(MARKED)

  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked: Medical')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Period' }), 'All of 2026')
  expect(await screen.findByText('2 transactions in 2026')).toBeInTheDocument()
  expect(requests).toContain(MEDICAL_YEAR)
  expect(location()).toBe('/transactions?month=2026-09&tax=MEDICAL&span=year')
})

test('the year’s export is a link beside the filters, with the line that this is not tax software', async () => {
  renderApp('/transactions?month=2026-09', ROUTES)
  await screen.findByRole('region', { name: 'Transactions list' })

  const link = screen.getByRole('link', { name: 'Export 2026’s tax-deductible transactions (CSV)' })
  expect(link).toHaveAttribute('href', '/api/tax/export?year=2026')
  expect(link).toHaveAttribute('download')
  expect(link.parentElement).toHaveTextContent(
    'This is not tax software. Check IRS guidance or a tax professional about what qualifies and how long to keep records.',
  )
})

test('a row carries the mark’s control: it opens under the row, marks, and the list is read again', async () => {
  const user = userEvent.setup()
  const first = fixtures.transactionsPage.items[0]
  const { writes, requests } = renderApp('/transactions?month=2026-09', ROUTES, (w) =>
    w.method === 'PUT' ? Response.json({ ...first, taxDeductible: true, taxType: 'EDUCATION', taxSource: 'USER' }) : undefined,
  )
  const list = await screen.findByRole('region', { name: 'Transactions list' })
  const name = first.merchant ?? first.rawDescription
  const toggle = within(list).getAllByRole('button', { name: `Not marked tax deductible: ${name}, change` })[0]
  expect(toggle).toHaveTextContent('Tax')
  expect(toggle).toHaveAttribute('aria-expanded', 'false')
  const before = requests.filter((r) => r === SEPTEMBER).length

  await user.click(toggle)
  const form = within(within(list).getAllByRole('form', { name: `Tax deductible (marked by you): ${name}` })[0])
  await user.selectOptions(form.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Education')
  await user.click(form.getByRole('button', { name: 'Mark tax deductible' }))

  expect(writes).toEqual([
    { method: 'PUT', url: `/api/transactions/${first.id}/tax-mark`, body: { taxType: 'EDUCATION', note: '' } },
  ])
  await vi.waitFor(() => expect(requests.filter((r) => r === SEPTEMBER).length).toBeGreaterThan(before))
})

test('a marked row says so on its control', async () => {
  const marked: Transaction = { ...fixtures.transactionDetail, taxDeductible: true, taxType: 'TAXES_PAID', taxSource: 'RULE' }
  renderApp('/transactions?month=2026-09', { ...ROUTES, [SEPTEMBER]: { items: [marked], page: 0, size: 50, total: 1 } })
  const list = await screen.findByRole('region', { name: 'Transactions list' })

  expect(
    within(list).getByRole('button', { name: 'Tax deductible: Taxes paid: TRADER JOE S, change' }),
  ).toHaveTextContent('Tax deductible: Taxes paid')
})

// ---- receipts (docs/plans/phase-10.md §20)

test('a row with receipts carries a paperclip and their count; one without carries none', async () => {
  const withReceipts: Transaction = { ...fixtures.transactionDetail, receiptCount: 3 }
  const without: Transaction = { ...fixtures.transactionDetail, id: 9200, receiptCount: 0 }
  renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [SEPTEMBER]: { items: [withReceipts, without], page: 0, size: 50, total: 2 },
  })
  const list = await screen.findByRole('region', { name: 'Transactions list' })

  expect(within(list).getAllByRole('img', { name: '3 receipts' })).toHaveLength(1)
  expect(list.querySelectorAll('.txn-receipts')).toHaveLength(1)
})

test('the export is also offered as a ZIP with the receipts', async () => {
  renderApp('/transactions?month=2026-09', ROUTES)
  await screen.findByRole('region', { name: 'Transactions list' })

  const zip = screen.getByRole('link', { name: 'with their receipts (ZIP)' })
  expect(zip).toHaveAttribute('href', '/api/tax/export?year=2026&format=zip')
  expect(zip).toHaveAttribute('download')
})
