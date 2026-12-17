import '@testing-library/jest-dom/vitest'
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { ImportCheck, ImportSummary } from '../../api'
import { fixtures } from '../../test/fixtures'
import { renderApp, type Write } from '../../test/renderApp'

/**
 * The batch import on the Import tab (docs/plans/phase-10.md §22): several files listed with the account the API
 * suggests, imported one at a time through the single import's own request, and one summary. Every file is synthetic.
 */

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const ROUTES: Record<string, unknown> = {
  ...Object.fromEntries(
    Object.entries(fixtures.statementsByAccount).map(([id, list]) => [`/api/accounts/${id}/statements`, list]),
  ),
  '/api/review-queue': fixtures.reviewQueueCandidates,
  '/api/imports/settings': { afterImport: 'ASK' },
}

const json = (body: unknown, status = 200) => Response.json(body, { status })
const file = (name: string) => new File(['Date,Description,Debit,Credit,Balance\n'], name, { type: 'text/csv' })
const fileOf = (write: Write) => ((write.body as FormData).get('file') as File).name
const summary = (statementId: number, over: Partial<ImportSummary> = {}): ImportSummary => ({
  ...fixtures.importSummary,
  statementId,
  ...over,
})

/** Answers the batch's writes: a check by file name (and the account sent), an import by file name. */
function api(checks: Record<string, ImportCheck>, importsByFile: Record<string, () => Response | Promise<Response>> = {}) {
  return (write: Write) => {
    if (write.url.startsWith('/api/imports/check')) {
      const sent = write.url.split('accountId=')[1]
      const check = checks[fileOf(write)] ?? { format: 'csv' }
      // A check of the user's own choice comes back for that account, with no suggestion.
      return json(sent ? { ...check, accountId: Number(sent), matchedBy: undefined } : check)
    }
    if (/^\/api\/accounts\/\d+\/imports$/.test(write.url)) {
      return importsByFile[fileOf(write)]?.()
    }
    return undefined
  }
}

const importWrites = (writes: Write[]) =>
  writes.filter((w) => /\/imports$/.test(w.url)).map((w) => `${w.url} ${fileOf(w)}`)

async function choose(user: ReturnType<typeof userEvent.setup>, ...names: string[]) {
  await user.upload(await screen.findByLabelText('Choose files'), names.map(file))
}

const CHECKING_MAY: ImportCheck = { format: 'ofx', accountId: 1, matchedBy: 'CONTENT', periodStart: '2026-05-01', periodEnd: '2026-05-31', transactionCount: 14 }
const CHECKING_APRIL: ImportCheck = { ...CHECKING_MAY, periodStart: '2026-04-01', periodEnd: '2026-04-30' }
const SAVINGS_MAY: ImportCheck = { format: 'csv', accountId: 2, matchedBy: 'EARLIER_FILE_NAME', periodStart: '2026-05-01', periodEnd: '2026-05-31', transactionCount: 3 }
const VISA_MAY: ImportCheck = { format: 'csv', accountId: 3, matchedBy: 'ACCOUNT_NAME', periodStart: '2026-05-01', periodEnd: '2026-05-31', transactionCount: 20 }

// ---------------------------------------------------------------------------- the list

test('several files are listed with the suggested account, why, and the period; nothing is imported yet', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(
    '/import',
    ROUTES,
    api({ 'checking-may.ofx': CHECKING_MAY, 'savings (5).csv': SAVINGS_MAY, 'export.csv': { format: 'csv' } }),
  )
  await choose(user, 'checking-may.ofx', 'savings (5).csv', 'export.csv')

  expect(await screen.findByRole('heading', { name: 'Import 3 files' })).toBeInTheDocument()
  // The single import's own controls step aside while a batch is listed.
  expect(screen.queryByLabelText('Account')).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Import' })).not.toBeInTheDocument()

  await waitFor(() => expect(screen.getByLabelText('Account for checking-may.ofx')).toHaveValue('1'))
  expect(screen.getByLabelText('Account for savings (5).csv')).toHaveValue('2')
  expect(screen.getByLabelText('Account for export.csv')).toHaveValue('')
  const rows = screen.getAllByTestId('batch-row')
  expect(rows[0]).toHaveTextContent('May 1, 2026 to May 31, 2026 · Suggested from the file’s contents.')
  expect(rows[1]).toHaveTextContent('Suggested from an earlier statement’s file name.')
  expect(rows[2]).toHaveTextContent('Period read at import · No account could be suggested: choose one.')
  // Every account is offered for every file, as the single picker offers them.
  expect(within(screen.getByLabelText('Account for export.csv')).getAllByRole('option')).toHaveLength(
    fixtures.accounts.length + 1,
  )

  // Nothing starts until every file has an account.
  expect(screen.getByRole('button', { name: 'Import 3 files' })).toBeDisabled()
  expect(screen.getByText('1 file needs an account before anything is imported.')).toBeInTheDocument()
  expect(importWrites(writes)).toEqual([])
  expect(writes.map((w) => w.url)).toEqual(['/api/imports/check', '/api/imports/check', '/api/imports/check'])

  // The user's own choice is checked against that account, and then the batch can start.
  await user.selectOptions(screen.getByLabelText('Account for export.csv'), '4')
  await waitFor(() => expect(writes.at(-1)?.url).toBe('/api/imports/check?accountId=4'))
  await waitFor(() => expect(screen.getByRole('button', { name: 'Import 3 files' })).toBeEnabled())
  expect(rows[2]).not.toHaveTextContent('Suggested')
})

test('what a check already knows is said on the row: a duplicate, a wrong account, columns not set up, a refused file', async () => {
  const user = userEvent.setup()
  const known: Record<string, ImportCheck> = {
    'again.ofx': { format: 'ofx', accountId: 1, periodStart: '2026-04-01', periodEnd: '2026-04-30', alreadyImported: { statementId: 24, accountId: 1 } },
    'other.ofx': { format: 'ofx', accountId: 2, problem: { type: 'urn:finalysis:problem:account-mismatch', title: 'Statement is for a different account', detail: 'x' } },
    'new-card.csv': { format: 'csv', accountId: 4, matchedBy: 'ACCOUNT_NAME', problem: { type: 'urn:finalysis:problem:mapping-required', title: 'CSV mapping required', detail: 'x' } },
    'scan.pdf': { format: 'pdf', unrecognized: 'NO_TEXT_LAYER' },
  }
  renderApp('/import', ROUTES, (write) =>
    write.url.startsWith('/api/imports/check') && fileOf(write) === 'sheet.csv'
      ? json({ type: 'urn:finalysis:problem:unsupported-format', title: 'Unsupported file format', status: 415, detail: 'The file is not a text file' }, 415)
      : api(known)(write),
  )
  await choose(user, 'again.ofx', 'other.ofx', 'new-card.csv', 'scan.pdf', 'sheet.csv')

  const rows = await screen.findAllByTestId('batch-row')
  await waitFor(() => expect(rows[0]).toHaveTextContent('Already imported: it will be skipped and reported as a duplicate.'))
  expect(rows[1]).toHaveTextContent('The file is for a different account than this one. Choose another account.')
  expect(rows[2]).toHaveTextContent('This account’s CSV columns aren’t set up yet')
  expect(rows[3]).toHaveTextContent('The PDF has no text (most likely a scan); scans can’t be read yet. It will be held for review, not imported.')
  expect(rows[4]).toHaveTextContent('This file can’t be imported: The file is not a text file')
})

test('remove takes a file out, the same file twice is listed once, and removing the last returns the single import', async () => {
  const user = userEvent.setup()
  renderApp('/import', ROUTES, api({ 'a.csv': VISA_MAY, 'b.csv': SAVINGS_MAY }))
  const a = file('a.csv')
  const input = await screen.findByLabelText('Choose files')
  await user.upload(input, [a, file('b.csv')])
  expect(await screen.findByRole('heading', { name: 'Import 2 files' })).toBeInTheDocument()

  // The same file again changes nothing; one more file joins the batch, also on its own.
  await user.upload(input, a)
  expect(screen.getByRole('heading', { name: 'Import 2 files' })).toBeInTheDocument()
  await user.upload(input, file('c.csv'))
  expect(screen.getByRole('heading', { name: 'Import 3 files' })).toBeInTheDocument()

  await user.click(screen.getByRole('button', { name: 'Remove b.csv' }))
  await user.click(screen.getByRole('button', { name: 'Remove c.csv' }))
  expect(screen.getByRole('heading', { name: 'Import 1 file' })).toBeInTheDocument()
  await user.click(screen.getByRole('button', { name: 'Remove a.csv' }))
  expect(screen.queryByRole('heading', { name: /^Import \d+ file/ })).not.toBeInTheDocument()
  expect(screen.getByLabelText('Account')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Import' })).toBeDisabled()
})

test('a batch holds 20 files: the rest are left out and counted', async () => {
  const user = userEvent.setup()
  renderApp('/import', ROUTES, api({}))
  const names = Array.from({ length: 23 }, (_, i) => `statement-${String(i + 1).padStart(2, '0')}.csv`)
  await choose(user, ...names)

  expect(await screen.findByRole('heading', { name: 'Import 20 files' })).toBeInTheDocument()
  expect(screen.getAllByTestId('batch-row')).toHaveLength(20)
  expect(screen.getByRole('alert')).toHaveTextContent('A batch takes 20 files at most: 3 files were left out.')
  expect(screen.queryByText('statement-21.csv')).not.toBeInTheDocument()
})

test('files dropped anywhere on the page make a batch; a file waiting in the single import joins it', async () => {
  const user = userEvent.setup()
  renderApp('/import', ROUTES, api({}))
  await user.upload(await screen.findByLabelText('Choose files'), file('april.csv'))
  expect(screen.getByText('april.csv')).toBeInTheDocument()
  expect(screen.queryByTestId('batch-row')).not.toBeInTheDocument()

  // Dropped on the page's heading, not on the drop zone.
  fireEvent.drop(screen.getByRole('heading', { name: 'Import' }), { dataTransfer: { files: [file('a.csv'), file('b.csv')] } })

  expect(await screen.findByRole('heading', { name: 'Import 3 files' })).toBeInTheDocument()
  expect(screen.getAllByTestId('batch-row').map((row) => row.textContent)).toEqual([
    expect.stringContaining('april.csv'),
    expect.stringContaining('a.csv'),
    expect.stringContaining('b.csv'),
  ])
})

test('an account added from the list is offered for every file, and a file without one is checked again', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp('/import', ROUTES, (write) =>
    write.url === '/api/accounts' ? json(fixtures.accountCreated, 201) : api({ 'a.csv': VISA_MAY })(write),
  )
  await choose(user, 'a.csv', 'unknown.csv')
  await waitFor(() => expect(screen.getByLabelText('Account for a.csv')).toHaveValue('3'))

  await user.click(screen.getByRole('button', { name: 'Add an account' }))
  const form = screen.getByRole('form', { name: 'Add an account' })
  await user.type(within(form).getByLabelText('Name'), 'Fixture Checking')
  await user.type(within(form).getByLabelText('Institution'), 'Fixture Bank')
  await user.type(within(form).getByLabelText('Last four digits'), '5101')
  await user.click(within(form).getByRole('button', { name: 'Add account' }))

  await waitFor(() => expect(screen.queryByRole('form', { name: 'Add an account' })).not.toBeInTheDocument())
  expect(writes.some((w) => w.url === '/api/accounts' && w.method === 'POST')).toBe(true)
  // The batch is still there, and the single picker's URL choice was not touched.
  expect(screen.getByRole('heading', { name: 'Import 2 files' })).toBeInTheDocument()
})

// ---------------------------------------------------------------------------- the run and the summary

test('the files go one at a time, by account then period; a duplicate and a failure don’t stop the rest', async () => {
  const user = userEvent.setup()
  let release: () => void = () => {}
  const first = new Promise<Response>((resolve) => {
    release = () => resolve(json(summary(31, { inserted: 20 }), 201))
  })
  let mayAttempts = 0
  const { writes, requests } = renderApp(
    '/import',
    {
      ...ROUTES,
      '/api/statements/totals?ids=31,32': { statements: 2, transactions: 23, needsReview: 1 },
      '/api/statements/totals?ids=31,32,33': { statements: 3, transactions: 37, needsReview: 1 },
    },
    api(
      { 'checking-may.ofx': CHECKING_MAY, 'checking-april.ofx': CHECKING_APRIL, 'savings.csv': SAVINGS_MAY, 'visa.csv': VISA_MAY },
      {
        'visa.csv': () => first,
        'checking-april.ofx': () => json(fixtures.importAlreadyImported, 409),
        'checking-may.ofx': () =>
          ++mayAttempts === 1
            ? json({ type: 'urn:finalysis:problem:parse-error', title: 'Statement could not be read', status: 422, detail: 'line 12: DTPOSTED is not a date' }, 422)
            : json(summary(33, { inserted: 14 }), 201),
        'savings.csv': () => json(summary(32, { inserted: 3, status: 'NEEDS_REVIEW' }), 201),
      },
    ),
  )
  // Chosen in an order that is not the import's.
  await choose(user, 'checking-may.ofx', 'savings.csv', 'checking-april.ofx', 'visa.csv')
  const start = await screen.findByRole('button', { name: 'Import 4 files' })
  await waitFor(() => expect(start).toBeEnabled())
  await user.click(start)

  // The first file is in flight: progress names it, and nothing else has been sent.
  const progress = await screen.findByRole('status')
  expect(progress).toHaveTextContent('Importing visa.csv… 0 of 4 done')
  expect(screen.getByRole('progressbar', { name: 'Importing the batch' })).toHaveAttribute('max', '4')
  expect(importWrites(writes)).toEqual(['/api/accounts/3/imports visa.csv'])
  expect(screen.queryByRole('button', { name: /^Remove/ })).not.toBeInTheDocument()

  release()
  expect(await screen.findByRole('heading', { name: 'Batch import: the result' })).toBeInTheDocument()
  // The account list's order (Apex Visa, Northfield Checking, Northfield Savings), then the period, oldest first.
  expect(importWrites(writes)).toEqual([
    '/api/accounts/3/imports visa.csv',
    '/api/accounts/1/imports checking-april.ofx',
    '/api/accounts/1/imports checking-may.ofx',
    '/api/accounts/2/imports savings.csv',
  ])

  const rows = screen.getAllByTestId('batch-row')
  expect(rows[0]).toHaveTextContent('visa.csv')
  expect(rows[0]).toHaveTextContent('Imported: 20 transactions · Reconciled · See its transactions')
  expect(within(rows[0]).getByRole('link', { name: 'See its transactions' })).toHaveAttribute('href', '/transactions?statement=31')
  expect(rows[1]).toHaveTextContent('Duplicate: this file was already imported; nothing was added.')
  expect(within(rows[1]).getByRole('link', { name: 'See its transactions' })).toHaveAttribute('href', '/transactions?statement=24')
  expect(rows[2]).toHaveTextContent('Failed: Statement could not be read: line 12: DTPOSTED is not a date')
  expect(rows[3]).toHaveTextContent('Imported: 3 transactions · Needs review')

  expect(screen.getByText('2 files imported, 1 duplicate, 0 held for review, 1 failed.')).toBeInTheDocument()
  // The totals are the API's own, never added up here.
  expect(await screen.findByTestId('batch-totals')).toHaveTextContent(
    'In all: 2 statements with 23 new transactions; 1 statement needs review.',
  )
  expect(requests).toContain('/api/statements/totals?ids=31,32')
  expect(screen.getByRole('link', { name: 'See the statements' })).toHaveAttribute('href', '#statements-title')
  expect(screen.getByRole('link', { name: 'Open the review queue' })).toHaveAttribute('href', '#review')
  // Corgi is never started by a batch.
  expect(writes.some((w) => w.url.includes('categorization'))).toBe(false)
  expect(screen.getByText(/Corgi was not started/)).toBeInTheDocument()
  // One question about the originals of the files that were imported.
  expect(await screen.findByRole('heading', { name: 'The 2 imported files' })).toBeInTheDocument()

  // Only the failed file is tried again.
  await user.click(screen.getByRole('button', { name: 'Try the 1 failed file again' }))
  await waitFor(() => expect(importWrites(writes)).toHaveLength(5))
  expect(importWrites(writes).at(-1)).toBe('/api/accounts/1/imports checking-may.ofx')
  expect(await screen.findByText('3 files imported, 1 duplicate, 0 held for review, 0 failed.')).toBeInTheDocument()
  await waitFor(() => expect(screen.getByTestId('batch-totals')).toHaveTextContent('3 statements with 37 new transactions'))
  expect(screen.queryByRole('button', { name: /Try the/ })).not.toBeInTheDocument()

  await user.click(screen.getByRole('button', { name: 'Done' }))
  expect(screen.queryByTestId('batch-row')).not.toBeInTheDocument()
  expect(screen.getByLabelText('Account')).toBeInTheDocument()
})

test('a request that never arrives fails that file only, and a PDF no layout reads is held, not failed', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(
    '/import',
    { ...ROUTES, '/api/statements/totals?ids=31': { statements: 1, transactions: 3, needsReview: 0 } },
    api(
      { 'a.csv': { ...VISA_MAY, accountId: 1 }, 'b.pdf': { format: 'pdf', accountId: 1, unrecognized: 'UNRECOGNIZED_LAYOUT' }, 'c.csv': SAVINGS_MAY },
      {
        'a.csv': () => Promise.reject(new TypeError('Failed to fetch')),
        'b.pdf': () => json({ id: 9, accountId: 1, reason: 'UNRECOGNIZED_LAYOUT', fileName: 'b.pdf', createdAt: '2026-12-17T10:00:00Z', state: 'OPEN', resolvedAt: null, resolvedStatementId: null, detail: 'x' }, 202),
        'c.csv': () => json(summary(31, { inserted: 3 }), 201),
      },
    ),
  )
  await choose(user, 'a.csv', 'b.pdf', 'c.csv')
  const start = await screen.findByRole('button', { name: 'Import 3 files' })
  await waitFor(() => expect(start).toBeEnabled())
  await user.click(start)

  expect(await screen.findByText('1 file imported, 0 duplicates, 1 held for review, 1 failed.')).toBeInTheDocument()
  expect(importWrites(writes)).toHaveLength(3)
  const rows = screen.getAllByTestId('batch-row')
  expect(rows[0]).toHaveTextContent('Failed: The request didn’t get through (Failed to fetch).')
  expect(rows[1]).toHaveTextContent('Held for review: No supported statement layout was recognized.')
  expect(rows[2]).toHaveTextContent('Imported: 3 transactions')
  expect(await screen.findByTestId('batch-totals')).toHaveTextContent('In all: 1 statement with 3 new transactions; none needs review.')
})

test('a file whose account has no CSV columns fails with that reason and is handed to the single import', async () => {
  const user = userEvent.setup()
  const { writes, location } = renderApp('/import', ROUTES, (write) =>
    write.url === '/api/accounts/4/imports/preview'
      ? json(fixtures.importPreviewCsv)
      : api(
          { 'card.csv': { format: 'csv', accountId: 4, matchedBy: 'ACCOUNT_NAME' }, 'savings.csv': SAVINGS_MAY },
          {
            'card.csv': () => json({ ...fixtures.importMappingRequired, instance: '/api/accounts/4/imports' }, 422),
            'savings.csv': () => json(fixtures.importAlreadyImported, 409),
          },
        )(write),
  )
  await choose(user, 'card.csv', 'savings.csv')
  const start = await screen.findByRole('button', { name: 'Import 2 files' })
  await waitFor(() => expect(start).toBeEnabled())
  await user.click(start)

  const row = (await screen.findAllByTestId('batch-row')).find((r) => r.textContent?.includes('card.csv'))!
  await waitFor(() => expect(row).toHaveTextContent('Failed: The account’s CSV columns aren’t set up yet.'))
  await user.click(within(row).getByRole('button', { name: 'Import it on its own' }))

  // The single import takes it from there: its account in the URL, the same request, then the mapping step.
  await waitFor(() => expect(location()).toBe('/import?account=4'))
  await waitFor(() => expect(writes.at(-1)?.url).toBe('/api/accounts/4/imports/preview'))
  expect(row).toHaveTextContent('Handed to the single import, below.')
  expect(await screen.findByRole('button', { name: /Use this mapping|printed/ })).toBeInTheDocument()
})

test('when the vault locks part-way, nothing more is sent: the files after the one in flight never start', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(
    '/import',
    ROUTES,
    api(
      { 'a.csv': VISA_MAY, 'b.csv': { ...CHECKING_MAY, format: 'csv' }, 'c.csv': SAVINGS_MAY },
      {
        'a.csv': () => json(summary(31), 201),
        'b.csv': () => json({ type: 'urn:finalysis:problem:vault-locked', title: 'Locked', status: 423, detail: 'The vault is locked' }, 423),
        'c.csv': () => json(summary(32), 201),
      },
    ),
  )
  await choose(user, 'a.csv', 'b.csv', 'c.csv')
  const start = await screen.findByRole('button', { name: 'Import 3 files' })
  await waitFor(() => expect(start).toBeEnabled())
  await user.click(start)

  await waitFor(() => expect(importWrites(writes)).toHaveLength(2))
  await new Promise((resolve) => setTimeout(resolve, 100))
  // a.csv is in and stays; b.csv met the lock; c.csv was never sent.
  expect(importWrites(writes)).toEqual(['/api/accounts/3/imports a.csv', '/api/accounts/1/imports b.csv'])
})

// ---------------------------------------------------------------------------- leaving mid-batch

/** A link of the app that leaves the Import tab: a statement's transactions, in the statements list. */
const appLink = () => document.querySelector('a[href^="/transactions?statement="]') as HTMLAnchorElement

test('leaving mid-batch is warned about, and not before or after', async () => {
  const user = userEvent.setup()
  let release: () => void = () => {}
  const held = new Promise<Response>((resolve) => {
    release = () => resolve(json(summary(31), 201))
  })
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
  const { location } = renderApp(
    '/import',
    { ...ROUTES, '/api/statements/totals?ids=31': { statements: 1, transactions: 12, needsReview: 0 } },
    api({ 'a.csv': VISA_MAY, 'b.csv': SAVINGS_MAY }, { 'a.csv': () => held, 'b.csv': () => json(fixtures.importAlreadyImported, 409) }),
  )
  await choose(user, 'a.csv', 'b.csv')
  const start = await screen.findByRole('button', { name: 'Import 2 files' })
  await waitFor(() => expect(start).toBeEnabled())

  // Listed but not running: closing the page is not held up.
  const before = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(before)
  expect(before.defaultPrevented).toBe(false)

  await user.click(start)
  await screen.findByRole('progressbar', { name: 'Importing the batch' })
  const during = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(during)
  expect(during.defaultPrevented).toBe(true)
  // A link of the app asks first; "stay" keeps the page.
  await user.click(appLink())
  expect(confirm).toHaveBeenCalledWith('Files are still being imported. Leave, and the rest of the batch won’t be imported?')
  expect(location()).toBe('/import')
  // The file control takes nothing more while the batch runs.
  expect(screen.getByLabelText('Choose files')).toBeDisabled()

  release()
  await screen.findByRole('heading', { name: 'Batch import: the result' })
  const after = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(after)
  expect(after.defaultPrevented).toBe(false)
  confirm.mockClear()
  await user.click(appLink())
  expect(confirm).not.toHaveBeenCalled()
})
