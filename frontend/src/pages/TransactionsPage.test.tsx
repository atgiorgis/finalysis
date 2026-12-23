import '@testing-library/jest-dom/vitest'
import { cleanup, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { Transaction } from '../api'
import { fixtures, merchantGroupsFixture } from '../test/fixtures'
import { renderApp } from '../test/renderApp'
import { merchantCategoryText, RECEIPT_SEARCH_NOTE } from './TransactionsPage'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const MINUS = '−'
const SEPTEMBER = '/api/transactions?from=2026-09-01&to=2026-09-30&page=0&size=50'
const GROUPS = '/api/transactions/uncategorized-merchants?page=0&size=50'
const KIOSK_ROWS = '/api/transactions?uncategorized=true&merchant=CORNER+KIOSK&page=0&size=50'
const BARE_ROWS = '/api/transactions?uncategorized=true&noMerchant=true&page=0&size=50'
/** What the Export menu asks when it opens: the year's marked transactions, for their count. */
const markedIn = (year: string) => `/api/transactions?from=${year}-01-01&to=${year}-12-31&taxDeductible=true&page=0&size=1`
const DISCLAIMER =
  'This is not tax software. Check IRS guidance or a tax professional about what qualifies and how long to keep records.'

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

  await user.click(screen.getByRole('button', { name: 'More filters' }))
  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked, any type')
  expect(await screen.findByText('1 transaction in September 2026')).toBeInTheDocument()
  expect(requests).toContain(MARKED)

  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked: Medical')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Period' }), 'All of 2026')
  expect(await screen.findByText('2 transactions in 2026')).toBeInTheDocument()
  expect(requests).toContain(MEDICAL_YEAR)
  expect(location()).toBe('/transactions?month=2026-09&tax=MEDICAL&span=year')
})

test('a marked row carries a tax icon named for its type; an unmarked row carries nothing, and no button', async () => {
  const marked: Transaction = { ...fixtures.transactionDetail, taxDeductible: true, taxType: 'TAXES_PAID', taxSource: 'RULE' }
  const plain: Transaction = { ...fixtures.transactionDetail, id: 9300 }
  renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [SEPTEMBER]: { items: [marked, plain], page: 0, size: 50, total: 2 },
  })
  const list = await screen.findByRole('region', { name: 'Transactions list' })

  expect(within(list).getAllByRole('img', { name: 'Tax deductible: Taxes paid' })).toHaveLength(1)
  expect(list.querySelectorAll('.txn-flags')).toHaveLength(1)
  expect(list.querySelector('.tax-mark-toggle')).toBeNull()
  expect(within(list).queryByRole('button', { name: /^(Tax|Not marked tax deductible)/ })).not.toBeInTheDocument()
  expect(within(list).getAllByRole('button')).toHaveLength(2) // the two rows, each opening its sheet
})

// ---- receipts (docs/plans/phase-10.md §20)

test('a row with receipts carries a paperclip named with their count; both marks sit at the right end of the row', async () => {
  const withBoth: Transaction = {
    ...fixtures.transactionDetail,
    receiptCount: 3,
    taxDeductible: true,
    taxType: 'MEDICAL',
    taxSource: 'USER',
  }
  const without: Transaction = { ...fixtures.transactionDetail, id: 9200, receiptCount: 0 }
  renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [SEPTEMBER]: { items: [withBoth, without], page: 0, size: 50, total: 2 },
  })
  const list = await screen.findByRole('region', { name: 'Transactions list' })

  expect(within(list).getAllByRole('img', { name: '3 receipts' })).toHaveLength(1)
  const flags = list.querySelectorAll('.txn-flags')
  expect(flags).toHaveLength(1)
  expect(flags[0].parentElement).toHaveClass('txn-amount')
  expect(Array.from(flags[0].children).map((el) => el.getAttribute('aria-label'))).toEqual([
    'Tax deductible: Medical',
    '3 receipts',
  ])
})

// ---- receipt search (docs/plans/phase-10.md §26)

test('receipt words go to the API with the other filters; the list is ranked and each row shows the line that matched', async () => {
  const user = userEvent.setup()
  const WORDS = '/api/transactions?from=2026-09-01&to=2026-09-30&receiptWords=dishwsr&page=0&size=50'
  const WORDS_YEAR_MARKED =
    '/api/transactions?from=2026-01-01&to=2026-12-31&taxDeductible=true&receiptWords=dishwsr&page=0&size=50'
  const strong: Transaction = { ...fixtures.transactionDetail, id: 9201, receiptCount: 1, receiptLine: 'BOSCH DISHWASHER 24IN SS 649.00' }
  const weak: Transaction = { ...fixtures.transactionDetail, id: 9202, receiptCount: 1, receiptLine: 'DISH SOAP 2.99' }
  const { requests, location } = renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [WORDS]: { items: [strong, weak], page: 0, size: 50, total: 2 },
    [WORDS_YEAR_MARKED]: { items: [strong], page: 0, size: 50, total: 1 },
  })
  await screen.findByRole('region', { name: 'Transactions list' })
  expect(screen.queryByText(/On its receipt/)).not.toBeInTheDocument()

  await user.click(screen.getByRole('button', { name: 'More filters' }))
  const search = within(screen.getByRole('search', { name: 'Search receipts' }))
  const field = search.getByRole('searchbox', { name: 'Receipt words' })
  expect(field).toHaveAttribute('maxlength', '60')
  expect(search.getByText(RECEIPT_SEARCH_NOTE)).toBeInTheDocument()
  await user.type(field, '  dishwsr ')
  expect(requests.filter((r) => r.includes('receiptWords'))).toEqual([]) // nothing is asked until the search is sent
  await user.click(search.getByRole('button', { name: 'Search receipts' }))

  expect(await screen.findByText('2 transactions in September 2026 with “dishwsr” on a receipt, best match first')).toBeInTheDocument()
  expect(requests).toContain(WORDS)
  expect(location()).toBe('/transactions?month=2026-09&receipt=dishwsr')
  const rows = within(screen.getByRole('region', { name: 'Transactions list' })).getAllByRole('listitem')
  expect(rows.map((row) => row.querySelector('.txn-receipt-line')?.textContent)).toEqual([
    'On its receipt: BOSCH DISHWASHER 24IN SS 649.00',
    'On its receipt: DISH SOAP 2.99',
  ])
  // Words are found on receipts: the choice shows "with a receipt" and can't say otherwise while they are set.
  const receipts = screen.getByRole('combobox', { name: 'Receipts' })
  expect(receipts).toBeDisabled()
  expect(receipts).toHaveValue('with')

  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked, any type')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Period' }), 'All of 2026')
  expect(await screen.findByText('1 transaction in 2026 with “dishwsr” on a receipt, best match first')).toBeInTheDocument()
  expect(requests).toContain(WORDS_YEAR_MARKED)

  await user.click(search.getByRole('button', { name: 'Clear words' }))
  expect(location()).toBe('/transactions?month=2026-09&tax=marked&span=year')
  expect(field).toHaveValue('')
  expect(search.queryByRole('button', { name: 'Clear words' })).not.toBeInTheDocument()
})

test('the receipts choice lists the transactions with a receipt, or without one, and a search with no match says what to try', async () => {
  const user = userEvent.setup()
  const WITH = '/api/transactions?from=2026-09-01&to=2026-09-30&hasReceipt=true&page=0&size=50'
  const WITHOUT_MARKED = '/api/transactions?from=2026-09-01&to=2026-09-30&taxDeductible=true&hasReceipt=false&page=0&size=50'
  const NOTHING = '/api/transactions?from=2026-09-01&to=2026-09-30&receiptWords=zebra&page=0&size=50'
  const one: Transaction = { ...fixtures.transactionDetail, receiptCount: 1 }
  const { requests, location } = renderApp('/transactions?month=2026-09&receipts=with', {
    ...ROUTES,
    [WITH]: { items: [one], page: 0, size: 50, total: 1 },
    [WITHOUT_MARKED]: { items: [one, { ...one, id: 9301 }], page: 0, size: 50, total: 2 },
    [NOTHING]: { items: [], page: 0, size: 50, total: 0 },
  })

  expect(await screen.findByText('1 transaction in September 2026')).toBeInTheDocument()
  expect(requests).toContain(WITH)
  expect(screen.queryByText(/On its receipt/)).not.toBeInTheDocument()

  await user.selectOptions(screen.getByRole('combobox', { name: 'Receipts' }), 'Without a receipt')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'Marked, any type')
  expect(await screen.findByText('2 transactions in September 2026')).toBeInTheDocument()
  expect(requests).toContain(WITHOUT_MARKED)
  expect(location()).toBe('/transactions?month=2026-09&receipts=without&tax=marked')

  // Searching for words drops "without a receipt": the two can't both hold.
  await user.selectOptions(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' }), 'All transactions')
  await user.type(screen.getByRole('searchbox', { name: 'Receipt words' }), 'zebra{Enter}')
  expect(await screen.findByText('No receipt in this period has those words. Try the whole year, or fewer words.')).toBeInTheDocument()
  expect(location()).toBe('/transactions?month=2026-09&receipt=zebra')
  expect(requests).toContain(NOTHING)
})

test('a receipt search in the address is the search shown, and anything else in receipts= is no filter', async () => {
  const WORDS = '/api/transactions?from=2026-09-01&to=2026-09-30&receiptWords=oat+milk&page=0&size=50'
  const { requests } = renderApp('/transactions?month=2026-09&receipt=oat%20milk&receipts=maybe', {
    ...ROUTES,
    [WORDS]: { items: [{ ...fixtures.transactionDetail, receiptLine: 'OAT MILK 1L 4.29' }], page: 0, size: 50, total: 1 },
  })

  expect(await screen.findByText('On its receipt:')).toBeInTheDocument()
  expect(screen.getByRole('searchbox', { name: 'Receipt words' })).toHaveValue('oat milk')
  expect(requests.filter((r) => r.startsWith('/api/transactions?'))).toEqual([WORDS])
  // The line is on the screen and in no storage of the browser.
  expect(JSON.stringify({ ...localStorage }) + JSON.stringify({ ...sessionStorage })).not.toContain('OAT MILK')
})

// ---- the Export menu (docs/plans/phase-10.md §28)

test('the export is a menu on the heading row: the year’s CSV and ZIP, then the line that this is not tax software', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [markedIn('2026')]: { items: [], page: 0, size: 1, total: 3 },
  })
  await screen.findByRole('region', { name: 'Transactions list' })

  // Closed: no export link, no disclaimer on the page, and nothing asked about marks.
  const button = screen.getByRole('button', { name: 'Export' })
  expect(button.parentElement?.parentElement).toContainElement(screen.getByRole('heading', { level: 1, name: 'Transactions' }))
  expect(button).toHaveAttribute('aria-haspopup', 'menu')
  expect(button).toHaveAttribute('aria-expanded', 'false')
  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  expect(screen.queryByRole('link', { name: /Export|receipts \(ZIP\)/ })).not.toBeInTheDocument()
  expect(screen.queryByText(DISCLAIMER)).not.toBeInTheDocument()
  expect(requests).not.toContain(markedIn('2026'))

  await user.click(button)
  expect(button).toHaveAttribute('aria-expanded', 'true')
  const menu = screen.getByRole('menu', { name: 'Export' })
  expect(requests).toContain(markedIn('2026'))
  const csv = await within(menu).findByRole('menuitem', { name: 'Tax-deductible transactions, 2026 (CSV)' })
  await vi.waitFor(() => expect(csv).toHaveAttribute('href', '/api/tax/export?year=2026'))
  expect(csv).toHaveAttribute('download')
  expect(csv).not.toHaveAttribute('aria-disabled')
  const zip = within(menu).getByRole('menuitem', { name: 'Tax-deductible transactions with receipts, 2026 (ZIP)' })
  expect(zip).toHaveAttribute('href', '/api/tax/export?year=2026&format=zip')
  expect(zip).toHaveAttribute('download')
  expect(within(menu).getAllByRole('menuitem')).toEqual([csv, zip])
  // The sentence is under the items, apart from them: in the menu's box, described by it, and not an item.
  const note = screen.getByText(DISCLAIMER)
  expect(menu).toHaveAccessibleDescription(DISCLAIMER)
  expect(menu).not.toContainElement(note)
  expect(menu.compareDocumentPosition(note) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
})

test('the Export menu with no transaction marked for the year: both items are disabled and say so', async () => {
  const user = userEvent.setup()
  renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    [markedIn('2026')]: { items: [], page: 0, size: 1, total: 0 },
  })
  await screen.findByRole('region', { name: 'Transactions list' })

  await user.click(screen.getByRole('button', { name: 'Export' }))
  const menu = screen.getByRole('menu', { name: 'Export' })
  expect(await within(menu).findAllByText('No transactions marked for 2026')).toHaveLength(2)
  const items = within(menu).getAllByRole('menuitem')
  expect(items.map((item) => item.textContent)).toEqual([
    'Tax-deductible transactions, 2026 (CSV)No transactions marked for 2026',
    'Tax-deductible transactions with receipts, 2026 (ZIP)No transactions marked for 2026',
  ])
  for (const item of items) {
    expect(item).toHaveAttribute('aria-disabled', 'true')
    expect(item).not.toHaveAttribute('href')
  }
  // A disabled item can be reached and read, and choosing it does nothing: the menu stays.
  expect(items[0]).toHaveFocus()
  await user.keyboard('{Enter}')
  await user.keyboard(' ')
  await user.click(items[1])
  expect(menu).toBeInTheDocument()
  expect(screen.getByText(DISCLAIMER)).toBeInTheDocument()
})

test('the Export menu’s year follows the year picker', async () => {
  const user = userEvent.setup()
  const months = ['2025-11', '2025-12', '2026-08', '2026-09'].map((month) => ({ month, coverage: 'COMPLETE' }))
  const { requests } = renderApp('/transactions?month=2026-09', {
    ...ROUTES,
    '/api/analytics/coverage/months': { latestMonth: '2026-09', latestCompleteMonth: '2026-09', months },
    '/api/transactions': fixtures.transactionsPage,
    [markedIn('2026')]: { items: [], page: 0, size: 1, total: 3 },
    [markedIn('2025')]: { items: [], page: 0, size: 1, total: 0 },
  })
  await screen.findByRole('region', { name: 'Transactions list' })

  await user.selectOptions(screen.getByRole('combobox', { name: 'Year' }), '2025')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Month' }), '2025-11')
  await user.click(screen.getByRole('button', { name: 'Export' }))

  const menu = screen.getByRole('menu', { name: 'Export' })
  expect(await within(menu).findAllByText('No transactions marked for 2025')).toHaveLength(2)
  expect(within(menu).getByRole('menuitem', { name: /^Tax-deductible transactions, 2025 \(CSV\)/ })).toBeInTheDocument()
  expect(within(menu).getByRole('menuitem', { name: /^Tax-deductible transactions with receipts, 2025 \(ZIP\)/ })).toBeInTheDocument()
  expect(requests).toContain(markedIn('2025'))
  expect(requests).not.toContain(markedIn('2026'))
})

test('the Export menu by keyboard: Enter or Space opens it, the arrows move, Escape closes it and returns focus', async () => {
  const user = userEvent.setup()
  renderApp('/transactions?month=2026-09', { ...ROUTES, [markedIn('2026')]: { items: [], page: 0, size: 1, total: 3 } })
  await screen.findByRole('region', { name: 'Transactions list' })
  const button = screen.getByRole('button', { name: 'Export' })

  button.focus()
  await user.keyboard('{Enter}')
  const [csv, zip] = within(screen.getByRole('menu', { name: 'Export' })).getAllByRole('menuitem')
  expect(csv).toHaveFocus()
  await user.keyboard('{ArrowDown}')
  expect(zip).toHaveFocus()
  await user.keyboard('{ArrowDown}') // past the last item is the first
  expect(csv).toHaveFocus()
  await user.keyboard('{ArrowUp}')
  expect(zip).toHaveFocus()
  await user.keyboard('{Home}')
  expect(csv).toHaveFocus()
  await user.keyboard('{End}')
  expect(zip).toHaveFocus()

  await user.keyboard('{Escape}')
  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  expect(button).toHaveFocus()
  expect(button).toHaveAttribute('aria-expanded', 'false')

  await user.keyboard(' ')
  expect(within(screen.getByRole('menu', { name: 'Export' })).getAllByRole('menuitem')[0]).toHaveFocus()
  await user.keyboard('{Escape}')
  await user.keyboard('{ArrowDown}') // the down arrow on the button opens it too
  expect(screen.getByRole('menu', { name: 'Export' })).toBeInTheDocument()
})

test('the Export menu closes on a click outside it, and on a second click of its button', async () => {
  const user = userEvent.setup()
  renderApp('/transactions?month=2026-09', ROUTES)
  const list = await screen.findByRole('region', { name: 'Transactions list' })
  const button = screen.getByRole('button', { name: 'Export' })

  await user.click(button)
  expect(screen.getByRole('menu')).toBeInTheDocument()
  await user.click(within(list).getByText('265 transactions in September 2026'))
  expect(screen.queryByRole('menu')).not.toBeInTheDocument()

  await user.click(button)
  expect(screen.getByRole('menu')).toBeInTheDocument()
  await user.click(button)
  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
})

test('to review has no Export menu and no More filters', async () => {
  renderApp('/transactions?month=2026-09&view=review', ROUTES)

  await screen.findByRole('region', { name: 'Needs a category' })
  expect(screen.queryByRole('button', { name: 'Export' })).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: /More filters/ })).not.toBeInTheDocument()
})

// ---- More filters (docs/plans/phase-10.md §28)

test('More filters is closed by default: Category, Account and Period show, the other three open with the button', async () => {
  const user = userEvent.setup()
  renderApp('/transactions?month=2026-09', ROUTES)
  await screen.findByRole('region', { name: 'Transactions list' })

  for (const name of ['Category', 'Account', 'Period']) {
    expect(screen.getByRole('combobox', { name })).toBeInTheDocument()
  }
  const button = screen.getByRole('button', { name: 'More filters' })
  expect(button).toHaveAttribute('aria-expanded', 'false')
  expect(screen.queryByRole('group', { name: 'More filters' })).not.toBeInTheDocument()
  expect(screen.queryByRole('combobox', { name: 'Tax deductible (marked by you)' })).not.toBeInTheDocument()
  expect(screen.queryByRole('combobox', { name: 'Receipts' })).not.toBeInTheDocument()
  expect(screen.queryByRole('search', { name: 'Search receipts' })).not.toBeInTheDocument()
  expect(screen.queryByText(RECEIPT_SEARCH_NOTE)).not.toBeInTheDocument()

  await user.click(button)
  expect(button).toHaveAttribute('aria-expanded', 'true')
  const panel = within(screen.getByRole('group', { name: 'More filters' }))
  expect(panel.getByRole('combobox', { name: 'Tax deductible (marked by you)' })).toBeInTheDocument()
  expect(panel.getByRole('combobox', { name: 'Receipts' })).toBeInTheDocument()
  expect(panel.getByRole('searchbox', { name: 'Receipt words' })).toBeInTheDocument()
  expect(panel.getByRole('button', { name: 'Search receipts' })).toBeInTheDocument()
  expect(panel.getByText(RECEIPT_SEARCH_NOTE)).toBeInTheDocument()
  expect(panel.getByRole('button', { name: 'Clear' })).toBeDisabled() // nothing to clear yet

  await user.click(button)
  expect(screen.queryByRole('group', { name: 'More filters' })).not.toBeInTheDocument()
})

test('an address that sets one of the three opens More filters, with their count on the button', async () => {
  const one = renderApp('/transactions?month=2026-09&tax=MEDICAL', { ...ROUTES, '/api/transactions': fixtures.transactionsPage })
  expect(await screen.findByRole('button', { name: 'More filters · 1' })).toHaveAttribute('aria-expanded', 'true')
  expect(screen.getByRole('combobox', { name: 'Tax deductible (marked by you)' })).toHaveValue('MEDICAL')
  expect(one.requests).toContain(
    '/api/transactions?from=2026-09-01&to=2026-09-30&taxDeductible=true&taxType=MEDICAL&page=0&size=50',
  )
  cleanup()

  renderApp('/transactions?month=2026-09&receipts=without', { ...ROUTES, '/api/transactions': fixtures.transactionsPage })
  expect(await screen.findByRole('button', { name: 'More filters · 1' })).toHaveAttribute('aria-expanded', 'true')
  expect(screen.getByRole('combobox', { name: 'Receipts' })).toHaveValue('without')
  cleanup()

  // Category and account are not the panel's: they leave it closed. So does a tax value that is no filter.
  renderApp('/transactions?month=2026-09&category=2&accountId=3&tax=bogus', { ...ROUTES, '/api/transactions': fixtures.transactionsPage })
  expect(await screen.findByRole('button', { name: 'More filters' })).toHaveAttribute('aria-expanded', 'false')
})

test('Clear in More filters resets its three filters and leaves the others, in the address and in the request', async () => {
  const user = userEvent.setup()
  const { requests, location } = renderApp(
    '/transactions?month=2026-09&category=2&tax=marked&receipt=dishwsr&span=year',
    { ...ROUTES, '/api/transactions': fixtures.transactionsPage },
  )

  // Words and the mark are two filters; the receipts choice is the words' own while they are set.
  const button = await screen.findByRole('button', { name: 'More filters · 2' })
  const panel = within(screen.getByRole('group', { name: 'More filters' }))
  expect(panel.getByRole('searchbox', { name: 'Receipt words' })).toHaveValue('dishwsr')
  expect(requests).toContain(
    '/api/transactions?from=2026-01-01&to=2026-12-31&taxDeductible=true&receiptWords=dishwsr&categoryId=2&page=0&size=50',
  )

  await user.click(panel.getByRole('button', { name: 'Clear' }))

  expect(location()).toBe('/transactions?month=2026-09&category=2&span=year')
  expect(requests).toContain('/api/transactions?from=2026-01-01&to=2026-12-31&categoryId=2&page=0&size=50')
  expect(button).toHaveAccessibleName('More filters')
  // The panel stays where the user was working, with nothing set in it.
  expect(button).toHaveAttribute('aria-expanded', 'true')
  expect(panel.getByRole('combobox', { name: 'Tax deductible (marked by you)' })).toHaveValue('')
  expect(panel.getByRole('combobox', { name: 'Receipts' })).toHaveValue('')
  expect(panel.getByRole('combobox', { name: 'Receipts' })).toBeEnabled()
  expect(panel.getByRole('searchbox', { name: 'Receipt words' })).toHaveValue('')
  expect(panel.getByRole('button', { name: 'Clear' })).toBeDisabled()
  expect(screen.getByRole('combobox', { name: 'Category' })).toHaveValue('2')
  expect(screen.getByRole('combobox', { name: 'Period' })).toHaveValue('year')
})
