import '@testing-library/jest-dom/vitest'
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { conversationHref, originValue, parseOrigin, withOrigin } from '../citationOrigin'
import { conversation, conversations, fallbackTurn, richTurn } from '../test/chatFixtures'
import { fixtures } from '../test/fixtures'
import { renderApp } from '../test/renderApp'

/**
 * Phase 10 step 10-24 (docs/plans/phase-10.md §30): a page a chat citation opened says "← Back to conversation" above
 * its title, and the link leads to the answer the citation was in. The origin is `?chat=<conversation>-<turn>`.
 */

const BACK = { name: 'Back to conversation' }
const TXN = fixtures.transactionDetail

/** Conversation 7 with two answers that cite: turn 1 (every kind) and turn 3 (a total). */
const TWO_ANSWERS = {
  ...conversation,
  turns: [
    conversation.turns[0],
    { ...conversation.turns[0], turn: 3, question: 'And the figures?', answer: fallbackTurn.answer, citations: fallbackTurn.citations },
  ],
}

const ROUTES: Record<string, unknown> = {
  '/api/chat/conversations?page=0&size=50': conversations,
  '/api/chat/conversations/7': TWO_ANSWERS,
  '/api/analytics/transactions': fixtures.drillDownCategory,
  '/api/alerts': fixtures.alertsAll,
  '/api/analytics/recurring': fixtures.recurringAll,
  [`/api/transactions/${TXN.id}`]: TXN,
}

let scrolledTo: Element[] = []

beforeEach(() => {
  scrolledTo = []
  // jsdom has no layout: record which element the page asked to show.
  Element.prototype.scrollIntoView = function (this: Element) {
    scrolledTo.push(this)
  }
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  delete (Element.prototype as { scrollIntoView?: unknown }).scrollIntoView
})

function turns() {
  return screen.getAllByRole('listitem').filter((li) => li.classList.contains('chat-turn'))
}

async function citationsOf(turn: number) {
  await screen.findByRole('heading', { level: 2, name: 'Groceries in September' })
  return within(within(turns()[turn]).getByRole('list', { name: 'Citations' })).getAllByRole('listitem')
}

test('the origin is two numbers: anything else in ?chat= is no origin', () => {
  expect(originValue(7, 3)).toBe('7-3')
  expect(parseOrigin('7-3')).toEqual({ conversationId: '7', turn: '3' })
  expect(conversationHref({ conversationId: '7', turn: '3' })).toBe('/chat/7#answer-7-3')
  for (const bad of [null, '', '7', '7-', '-3', '7-3-1', '7-x', 'a-3', '7-3 ', '../7-3', '7-3#x', '7.5-3', '1234567890123456789-1']) {
    expect(parseOrigin(bad), String(bad)).toBeNull()
  }
  expect(withOrigin('/drill?month=2026-09', '7-3')).toBe('/drill?month=2026-09&chat=7-3')
  expect(withOrigin('/drill?month=2026-09', undefined)).toBe('/drill?month=2026-09')
})

test('every link of a citation carries its conversation and turn, and nothing else of the chat', async () => {
  renderApp('/chat/7', ROUTES)

  const first = (await citationsOf(0)).flatMap((li) => within(li).queryAllByRole('link'))
  const second = (await citationsOf(1)).flatMap((li) => within(li).queryAllByRole('link'))
  expect(first).toHaveLength(4)
  expect(second).toHaveLength(1)
  for (const [links, origin] of [[first, '7-1'], [second, '7-3']] as const) {
    for (const a of links) {
      const url = new URL(a.getAttribute('href')!, 'http://app.test')
      expect(url.searchParams.getAll('chat'), a.textContent ?? '').toEqual([origin])
    }
  }
  // The question, the answer and the conversation's title are in no link.
  const hrefs = [...first, ...second].map((a) => decodeURIComponent(a.getAttribute('href')!.replace(/\+/g, ' ')))
  for (const href of hrefs) {
    expect(href).not.toContain(TWO_ANSWERS.turns[0].question)
    expect(href).not.toContain('How much')
    expect(href).not.toContain(conversation.title!)
    expect(href).not.toContain('You spent')
  }
})

test('from a cited total: the link above the title, and it returns to that conversation at that answer', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/chat/7', ROUTES)

  await user.click(within((await citationsOf(1))[0]).getByRole('link'))
  const title = await screen.findByRole('heading', { level: 1, name: 'Groceries spending · September 2026' })
  expect(location()).toMatch(/^\/drill\?.*&chat=7-3$/)
  const back = screen.getByRole('link', BACK)
  expect(back).toHaveAttribute('href', '/chat/7#answer-7-3')
  expect(back.compareDocumentPosition(title) & Node.DOCUMENT_POSITION_FOLLOWING, 'above the title').toBeTruthy()
  expect(scrolledTo).toEqual([])

  await user.click(back)
  await screen.findByRole('heading', { level: 2, name: 'Groceries in September' })
  expect(location()).toBe('/chat/7')
  const answer = turns()[1].querySelector('.chat-answer-row')!
  await waitFor(() => expect(scrolledTo).toEqual([answer]))
  expect(answer).toHaveAttribute('id', 'answer-7-3')
  expect(answer).toHaveFocus()
  expect(screen.queryByRole('link', BACK)).not.toBeInTheDocument()
})

test('each other target has it too: the alert, the series and the series’ charges', async () => {
  const user = userEvent.setup()
  const cases = [
    { citation: 2, link: 0, title: 'Alerts', path: '/alerts' },
    { citation: 3, link: 0, title: 'Recurring charges', path: '/recurring' },
    { citation: 3, link: 1, title: 'SPOTIFY USA: its charges', path: '/drill' },
  ]
  for (const target of cases) {
    const { location } = renderApp('/chat/7', ROUTES)
    await user.click(within((await citationsOf(0))[target.citation]).getAllByRole('link')[target.link])
    await screen.findByRole('heading', { level: 1, name: target.title })
    expect(location().startsWith(`${target.path}?`), target.title).toBe(true)
    expect(screen.getByRole('link', BACK), target.title).toHaveAttribute('href', '/chat/7#answer-7-1')
    cleanup()
  }
})

test('a cited transaction opens its sheet over the conversation, which stays under it', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/chat/7', ROUTES)

  await user.click(within((await citationsOf(0))[0]).getByRole('button'))
  const sheet = await screen.findByRole('dialog', { name: 'TRADER JOE S' })
  expect(location()).toBe(`/chat/7?txn=${TXN.id}`)
  expect(screen.queryByRole('link', BACK)).not.toBeInTheDocument()
  await user.click(within(sheet).getByRole('button', { name: 'Close' }))
  expect(location()).toBe('/chat/7')
  expect(turns()).toHaveLength(2)
})

test('absent when the page is reached from the menu or by its URL, and when ?chat= is not two numbers', async () => {
  const user = userEvent.setup()
  for (const path of [
    '/drill?month=2026-09&bucket=EXPENSE&categoryId=2&label=Groceries',
    '/alerts?month=2026-09',
    '/recurring',
    '/alerts?month=2026-09&chat=7',
    '/recurring?chat=javascript:alert(1)',
    '/drill?month=2026-09&chat=7-1%2F..%2F..%2Fsettings',
  ]) {
    renderApp(path, ROUTES)
    await screen.findByRole('heading', { level: 1 })
    await screen.findByRole('combobox', { name: 'Month' })
    expect(screen.queryByRole('link', BACK), path).not.toBeInTheDocument()
    expect(screen.queryByRole('navigation', { name: 'Back' }), path).not.toBeInTheDocument()
    cleanup()
  }

  renderApp('/chat/7', ROUTES)
  await citationsOf(0)
  await user.click(screen.getByRole('button', { name: 'Open menu' }))
  await user.click(screen.getByRole('link', { name: 'Recurring' }))
  await screen.findByRole('heading', { level: 1, name: 'Recurring charges' })
  expect(screen.queryByRole('link', BACK)).not.toBeInTheDocument()
})

test('kept while the page’s filters, the month, a transaction’s sheet and more rows change', async () => {
  const user = userEvent.setup()

  const alerts = renderApp('/alerts?month=2026-09&key=x.2026-09.0&chat=7-1', ROUTES)
  await user.selectOptions(await screen.findByRole('combobox', { name: 'Type' }), 'Price increase')
  await user.click(screen.getByRole('checkbox', { name: 'Show dismissed alerts' }))
  await user.click(screen.getByRole('button', { name: 'Previous month' }))
  const at = new URLSearchParams(alerts.location().split('?')[1])
  expect(Object.fromEntries(at)).toEqual({
    month: '2026-08',
    key: 'x.2026-09.0',
    chat: '7-1',
    type: 'RECURRING_PRICE_INCREASE',
    dismissed: 'show',
  })
  expect(screen.getByRole('link', BACK)).toHaveAttribute('href', '/chat/7#answer-7-1')
  cleanup()

  const recurring = renderApp('/recurring?series=3%3ASPOTIFY+USA&chat=7-1', ROUTES)
  await user.click(await screen.findByRole('button', { name: 'Ended' }))
  await user.click(screen.getByRole('button', { name: 'Active' }))
  expect(recurring.location()).toContain('status=ACTIVE')
  expect(screen.getByRole('link', BACK)).toHaveAttribute('href', '/chat/7#answer-7-1')
  cleanup()

  const drill = renderApp('/drill?month=2026-09&bucket=EXPENSE&categoryId=2&label=Groceries&chat=7-3', {
    ...ROUTES,
    // Two pages of rows; the second page's are the first's with ids of their own.
    '/api/analytics/transactions': (url: string) =>
      Response.json({
        ...fixtures.drillDownCategory,
        totalPages: 2,
        items: url.includes('page=1')
          ? fixtures.drillDownCategory.items.map((t) => ({ ...t, id: t.id + 100000 }))
          : fixtures.drillDownCategory.items,
      }),
  })
  await user.click(await screen.findByRole('button', { name: 'Show more' }))
  const rows = await screen.findByRole('region', { name: 'Rows' })
  await user.click(rows.querySelectorAll<HTMLElement>('.txn-row')[0])
  const sheet = await screen.findByRole('dialog')
  expect(drill.location()).toContain('chat=7-3')
  await user.click(within(sheet).getByRole('button', { name: 'Close' }))
  expect(drill.location()).toContain('chat=7-3')
  expect(drill.location()).not.toContain('txn=')
  expect(screen.getByRole('link', BACK)).toHaveAttribute('href', '/chat/7#answer-7-3')
  // The origin is the page's own business: it is not sent to the API.
  expect(drill.requests.some((r) => r.includes('chat='))).toBe(false)
})

test('a reload keeps it: the page opened at its URL shows the link, with nothing in browser storage', async () => {
  const setItem = vi.spyOn(Storage.prototype, 'setItem')
  renderApp(withOrigin('/recurring?series=3%3ASPOTIFY+USA', originValue(richTurn.conversationId, richTurn.turn)), ROUTES)

  await screen.findByRole('heading', { level: 1, name: 'Recurring charges' })
  expect(screen.getByRole('link', BACK)).toHaveAttribute('href', '/chat/7#answer-7-1')
  expect(setItem).not.toHaveBeenCalled()
  expect(sessionStorage.length).toBe(0)
  setItem.mockRestore()
})

test('gone after the menu leads to another section, and it does not come back there', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/alerts?month=2026-09&chat=7-1', ROUTES)

  expect(await screen.findByRole('link', BACK)).toBeInTheDocument()
  await user.click(screen.getByRole('button', { name: 'Open menu' }))
  await user.click(screen.getByRole('link', { name: 'Recurring' }))
  await screen.findByRole('heading', { level: 1, name: 'Recurring charges' })
  expect(location()).toBe('/recurring?month=2026-09')
  expect(screen.queryByRole('link', BACK)).not.toBeInTheDocument()

  await user.click(screen.getByRole('button', { name: 'Open menu' }))
  await user.click(screen.getByRole('link', { name: 'Alerts' }))
  await screen.findByRole('heading', { level: 1, name: 'Alerts' })
  expect(location()).toBe('/alerts?month=2026-09')
  expect(screen.queryByRole('link', BACK)).not.toBeInTheDocument()
})

test('the link is reached by keyboard, before the page’s own controls', async () => {
  const user = userEvent.setup()
  renderApp('/recurring?chat=7-1', ROUTES)

  const back = await screen.findByRole('link', BACK)
  await screen.findByRole('button', { name: 'Ended' })
  screen.getByRole('switch', { name: 'Dark theme' }).focus()
  await user.tab()
  if (document.activeElement !== back) {
    await user.tab() // the Lock button, when the vault has one
  }
  expect(back).toHaveFocus()
  await user.keyboard('{Enter}')
  await screen.findByRole('heading', { level: 1, name: 'Chat' })
})

test('a question asked after coming back does not pull the page up to that answer again', async () => {
  const user = userEvent.setup()
  const CLOUD = {
    ...fixtures.statusOff,
    ai: { path: 'CLOUD', provider: 'bedrock', models: { main: 'm', categorization: 'c', embedding: 'e' } },
  }
  renderApp('/drill?month=2026-09&label=Groceries&chat=7-1', { ...ROUTES, '/api/status': CLOUD }, (w) =>
    w.url.endsWith('/turns') ? Response.json({ ...richTurn, turn: 4 }) : undefined,
  )

  await user.click(await screen.findByRole('link', BACK))
  await waitFor(() => expect(scrolledTo).toHaveLength(1))
  await user.type(screen.getByRole('textbox', { name: 'Question' }), 'And now?')
  await user.click(screen.getByRole('button', { name: 'Ask' }))
  await waitFor(() => expect(turns()).toHaveLength(3))
  expect(scrolledTo).toHaveLength(1)
})
