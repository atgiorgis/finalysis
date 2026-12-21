import '@testing-library/jest-dom/vitest'
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import { mcpCallsFixture, mcpOnFixture, mcpRefusalsFixture, mcpSummaryFixture } from '../test/fixtures'
import { renderApp, type Write } from '../test/renderApp'

/**
 * The access log (docs/plans/phase-10.md §24.1 B, C): the calls with their filters, pages and counts, every figure
 * the API's; the refused requests in a second view; the two clears, each after a question.
 */

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const PATH = '/settings/outside-clients'
const LONG_CLIENT = mcpCallsFixture.calls[0].clientName as string
const ROUTES = {
  '/api/mcp/status': mcpOnFixture,
  '/api/mcp/calls': mcpCallsFixture,
  '/api/mcp/calls/summary': mcpSummaryFixture,
  '/api/mcp/refusals': mcpRefusalsFixture,
}
const NO_CONTENT = () => new Response(null, { status: 204 })

function rows(table: HTMLElement): string[][] {
  return within(table)
    .getAllByRole('row')
    .slice(1)
    .map((row) => within(row).getAllByRole('cell').map((cell) => cell.textContent ?? ''))
}

test('the calls, newest first: time, the client as it reported itself, tool, arguments, size and embedding request', async () => {
  const { requests } = renderApp(PATH, ROUTES)

  const table = await screen.findByRole('table')
  expect(within(table).getAllByRole('columnheader').map((th) => th.textContent)).toEqual([
    'Time',
    'Client (as reported by the client)',
    'Tool',
    'Arguments',
    'Outcome',
    'Result size',
    'Embedding request',
  ])
  const [search, invalid, coverage] = rows(table)
  expect(search).toEqual([
    'Oct 23, 2026, 14:05',
    LONG_CLIENT,
    'search_transactions',
    `${mcpCallsFixture.calls[0].arguments} (cut to 4,000 characters)`,
    'OK',
    '7,412 bytes',
    'Yes',
  ])
  expect(invalid).toEqual(['Oct 23, 2026, 14:05', 'No name sent', 'get_month_totals', '{"nope":1}', 'Error: INVALID_ARGUMENTS', '1 byte', 'No'])
  expect(coverage.slice(4)).toEqual(['OK', '512 bytes', 'No'])
  expect(screen.getByText('124 calls, newest first.')).toBeInTheDocument()
  expect(screen.getByText(/The server is/)).toHaveTextContent('The server is on.')
  expect(requests).toContain('/api/mcp/calls?page=1')
  expect(screen.getByRole('link', { name: 'Back to Settings' })).toHaveAttribute('href', '/settings')
})

test('the summary line: calls today and in the last 30 days, per client, as the API counted them', async () => {
  renderApp(PATH, ROUTES)

  const summary = await screen.findByRole('group', { name: 'Calls per client' })
  expect(summary).toHaveTextContent('2 calls today (Oct 23, 2026), 124 in the last 30 days.')
  expect(within(summary).getAllByRole('listitem').map((li) => li.textContent)).toEqual([
    `${LONG_CLIENT}: 1 today, 1,100 in the last 30 days`,
    'example-cli/0.9: 0 today, 23 in the last 30 days',
    'No name sent: 1 today, 1 in the last 30 days',
  ])
  expect(summary).toHaveTextContent('A client’s name is as reported by the client')
})

test('filtering by client and by tool asks the API, from the first page', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp(PATH, ROUTES)
  await screen.findByRole('table')

  await user.click(screen.getByRole('button', { name: 'Next' }))
  await waitFor(() => expect(requests).toContain('/api/mcp/calls?page=2'))

  await user.selectOptions(screen.getByLabelText('Client'), 'example-cli/0.9')
  await waitFor(() => expect(requests).toContain('/api/mcp/calls?client=example-cli%2F0.9&page=1'))

  await user.selectOptions(screen.getByLabelText('Tool'), 'get_data_coverage')
  await waitFor(() => expect(requests).toContain('/api/mcp/calls?client=example-cli%2F0.9&tool=get_data_coverage&page=1'))

  await user.selectOptions(screen.getByLabelText('Client'), 'No name sent')
  await waitFor(() => expect(requests).toContain('/api/mcp/calls?unnamed=true&tool=get_data_coverage&page=1'))

  await user.selectOptions(screen.getByLabelText('Client'), 'Every client')
  await user.selectOptions(screen.getByLabelText('Tool'), 'Every tool')
  await waitFor(() => expect(requests.at(-1)).toBe('/api/mcp/calls?page=1'))
  expect(within(screen.getByLabelText('Tool')).getAllByRole('option').map((o) => o.textContent)).toEqual([
    'Every tool',
    'get_data_coverage',
    'get_month_totals',
    'search_transactions',
  ])
})

test('the pages are the API’s: Previous and Next go where it says, and stop at either end', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp(PATH, {
    ...ROUTES,
    '/api/mcp/calls?page=1': mcpCallsFixture,
    '/api/mcp/calls?page=2': { ...mcpCallsFixture, page: 2, previousPage: 1, nextPage: 3 },
    '/api/mcp/calls?page=3': { ...mcpCallsFixture, page: 3, previousPage: 2, nextPage: null },
  })
  const pager = await screen.findByRole('navigation', { name: 'Pages of calls' })

  expect(pager).toHaveTextContent('Page 1 of 3')
  expect(within(pager).getByRole('button', { name: 'Previous' })).toBeDisabled()
  await user.click(within(pager).getByRole('button', { name: 'Next' }))
  await waitFor(() => expect(pager).toHaveTextContent('Page 2 of 3'))
  await user.click(within(pager).getByRole('button', { name: 'Next' }))
  await waitFor(() => expect(pager).toHaveTextContent('Page 3 of 3'))
  expect(within(pager).getByRole('button', { name: 'Next' })).toBeDisabled()
  await user.click(within(pager).getByRole('button', { name: 'Previous' }))
  await waitFor(() => expect(pager).toHaveTextContent('Page 2 of 3'))
  expect(requests.filter((r) => r.startsWith('/api/mcp/calls?'))).toEqual([
    '/api/mcp/calls?page=1',
    '/api/mcp/calls?page=2',
    '/api/mcp/calls?page=3',
    '/api/mcp/calls?page=2',
  ])
})

test('Clear log asks first; keeping it sends nothing, clearing deletes the calls and reads again', async () => {
  const user = userEvent.setup()
  let cleared = false
  const empty = { ...mcpCallsFixture, calls: [], total: 0, pages: 1, nextPage: null }
  const { writes } = renderApp(
    PATH,
    {
      ...ROUTES,
      '/api/mcp/calls': () => Response.json(cleared ? empty : mcpCallsFixture),
      '/api/mcp/calls/summary': () =>
        Response.json(cleared ? { ...mcpSummaryFixture, callsToday: 0, callsLast30Days: 0, clients: [], tools: [] } : mcpSummaryFixture),
    },
    (write: Write) => {
      cleared = write.method === 'DELETE' && write.url === '/api/mcp/calls'
      return cleared ? NO_CONTENT() : undefined
    },
  )
  await screen.findByRole('table')

  await user.click(screen.getByRole('button', { name: 'Clear log' }))
  const question = screen.getByRole('alertdialog', { name: 'Clear log?' })
  expect(question).toHaveTextContent('Delete every recorded call? This can’t be undone. Refused requests are kept apart and stay.')
  await user.click(within(question).getByRole('button', { name: 'Keep it' }))
  expect(writes).toEqual([])
  expect(screen.getByRole('table')).toBeInTheDocument()

  await user.click(screen.getByRole('button', { name: 'Clear log' }))
  await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Clear log' }))

  expect(await screen.findByText('The log is cleared.')).toBeInTheDocument()
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual(['DELETE /api/mcp/calls'])
  await waitFor(() => expect(screen.queryByRole('table')).toBeNull())
  expect(screen.getByText('No calls recorded.')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Clear log' })).toBeDisabled()
})

test('the refused requests are a second view: reason and reported client, marked seen when opened', async () => {
  const user = userEvent.setup()
  let seen = false
  const { writes, location } = renderApp(
    PATH,
    { ...ROUTES, '/api/mcp/status': () => Response.json({ ...mcpOnFixture, refusedSinceSeen: seen ? 0 : 3 }) },
    (write: Write) => {
      seen = seen || write.url === '/api/mcp/refusals/seen'
      return NO_CONTENT()
    },
  )
  const tab = await screen.findByRole('button', { name: 'Refused requests (3 new)' })
  expect(screen.getByRole('button', { name: 'Calls' })).toHaveAttribute('aria-pressed', 'true')
  expect(writes).toEqual([])

  await user.click(tab)

  const table = await screen.findByRole('table')
  expect(location()).toBe(`${PATH}?view=refused`)
  expect(within(table).getAllByRole('columnheader').map((th) => th.textContent)).toEqual([
    'Time',
    'Reason',
    'Client (as reported by the client)',
  ])
  expect(rows(table)).toEqual([
    ['Oct 23, 2026, 13:00', 'Wrong or missing token', 'example-cli/0.9'],
    ['Oct 23, 2026, 12:00', 'The vault was locked', 'example-cli/0.9'],
    ['Oct 23, 2026, 11:00', 'From a web page', 'Mozilla/5.0 (a browser)'],
    ['Oct 23, 2026, 10:00', 'Not from this computer', 'No name sent'],
    ['Oct 23, 2026, 09:00', 'The server was off', 'example-cli/0.9'],
    ['Oct 22, 2026, 09:00', 'Addressed to another host name', 'Mozilla/5.0 (a browser)'],
  ])
  expect(screen.getByText(/56 refused, newest first\. At most 1,000 are kept/)).toBeInTheDocument()
  expect(screen.getByText(/never what was asked, and never any part of a token/)).toBeInTheDocument()
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual(['POST /api/mcp/refusals/seen'])
  expect(screen.getByRole('button', { name: 'Refused requests' })).toHaveAttribute('aria-pressed', 'true')
  expect(screen.getByRole('navigation', { name: 'Pages of refused requests' })).toHaveTextContent('Page 1 of 2')
})

test('the refused requests have their own clear, after a question', async () => {
  const user = userEvent.setup()
  let cleared = false
  const { writes } = renderApp(
    `${PATH}?view=refused`,
    {
      ...ROUTES,
      '/api/mcp/refusals': () =>
        Response.json(cleared ? { ...mcpRefusalsFixture, refusals: [], total: 0, pages: 1, nextPage: null } : mcpRefusalsFixture),
    },
    (write: Write) => {
      cleared = cleared || write.method === 'DELETE'
      return NO_CONTENT()
    },
  )
  await screen.findByRole('table')

  await user.click(screen.getByRole('button', { name: 'Clear refused requests' }))
  await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Clear refused requests' }))

  expect(await screen.findByText('No refused requests.')).toBeInTheDocument()
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual(['POST /api/mcp/refusals/seen', 'DELETE /api/mcp/refusals'])
})

test('on the phone listener the log says where it is available and asks for nothing else', async () => {
  const { requests, writes } = renderApp(PATH, {
    '/api/mcp/status': () => Response.json({ type: 'urn:finalysis:problem:local-only', status: 403 }, { status: 403 }),
  })

  expect(await screen.findByText(/Available only on this computer\./)).toBeInTheDocument()
  expect(screen.queryByRole('table')).toBeNull()
  expect(screen.queryByRole('button', { name: 'Clear log' })).toBeNull()
  expect(requests.filter((r) => r.startsWith('/api/mcp'))).toEqual(['/api/mcp/status'])
  expect(writes).toEqual([])
})

test('an empty log says so, and a list that can’t be read says that', async () => {
  renderApp(PATH, {
    ...ROUTES,
    '/api/mcp/calls': { ...mcpCallsFixture, calls: [], total: 0, pages: 1, nextPage: null },
    '/api/mcp/calls/summary': { ...mcpSummaryFixture, callsToday: 0, callsLast30Days: 0, clients: [], tools: [] },
  })
  expect(await screen.findByText('No calls recorded.')).toBeInTheDocument()
  expect(screen.getByRole('group', { name: 'Calls per client' })).toHaveTextContent('0 calls today (Oct 23, 2026), 0 in the last 30 days.')
  cleanup()

  renderApp(PATH, { '/api/mcp/status': mcpOnFixture, '/api/mcp/calls/summary': mcpSummaryFixture })
  expect(await screen.findByRole('alert')).toHaveTextContent('Couldn’t read the log')
})
