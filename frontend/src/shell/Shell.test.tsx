import '@testing-library/jest-dom/vitest'
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import { fixtures } from '../test/fixtures'
import { renderApp } from '../test/renderApp'
import { PRODUCT_NAME, SHORT_NAME } from '../brand'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const BANNER =
  'Cloud AI is on (Amazon Bedrock): merchant names and amounts are sent for categorization, and chat ' +
  'questions with the figures they need are sent for answers.'

const cloud = (provider: string) => ({
  ...fixtures.statusOff,
  ai: { path: 'CLOUD', provider, models: { main: 'chat-model', categorization: 'cat-model', embedding: 'emb-model' } },
})

test('the root opens the Overview inside the shell', async () => {
  const { location } = renderApp('/')

  expect(await screen.findByText('/ Overview')).toBeInTheDocument()
  expect(location()).toBe('/overview')
  expect(screen.getByText(SHORT_NAME)).toBeInTheDocument()
})

const TAB_NAMES = ['Overview', 'Transactions', 'Import', 'Alerts', 'Recurring', 'Chat', 'Goals', 'Settings']

/** Opens the menu from the top bar and returns it. */
async function openMenu(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: 'Open menu' }))
  return screen.getByRole('dialog', { name: 'Menu' })
}

test('one top bar at every width: the menu button, the logo, the tab shown, the picker and the theme switch', async () => {
  renderApp('/alerts')

  const bar = await screen.findByRole('banner')
  expect(within(bar).getByRole('button', { name: 'Open menu' })).toHaveAttribute('aria-expanded', 'false')
  expect(within(bar).getByText(SHORT_NAME)).toHaveTextContent(PRODUCT_NAME)
  expect(within(bar).getByText('/ Alerts')).toBeInTheDocument()
  // The picker fills once the shell's reads are in (behind the vault gate's status read since Phase 8).
  expect(await within(bar).findByRole('combobox', { name: 'Month' })).toBeInTheDocument()
  expect(within(bar).getByRole('switch', { name: 'Dark theme' })).toBeInTheDocument()
  // No tab bar and no bottom bar: the tabs are in the menu only, and the menu is closed.
  expect(screen.queryByRole('navigation', { name: 'Main' })).not.toBeInTheDocument()
  expect(screen.queryByRole('navigation', { name: 'Main (phone)' })).not.toBeInTheDocument()
})

test('the menu lists the eight tabs in order, the current one marked, and focus moves into it', async () => {
  const user = userEvent.setup()
  renderApp('/alerts')

  const menu = await openMenu(user)
  expect(screen.getByRole('button', { name: 'Open menu' })).toHaveAttribute('aria-expanded', 'true')
  expect(menu).toHaveAttribute('aria-modal', 'true')
  const nav = within(menu).getByRole('navigation', { name: 'Main' })
  const links = within(nav).getAllByRole('link')
  expect(links.map((link) => link.textContent)).toEqual(TAB_NAMES)
  expect(within(nav).getByRole('link', { name: 'Alerts' })).toHaveAttribute('aria-current', 'page')
  expect(within(nav).getByRole('link', { name: 'Alerts' })).toHaveFocus()
})

test('choosing a tab closes the menu, goes there and returns focus to the menu button', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/overview?month=2026-09')

  const menu = await openMenu(user)
  await user.click(within(menu).getByRole('link', { name: 'Recurring' }))

  expect(location()).toBe('/recurring?month=2026-09')
  expect(screen.queryByRole('dialog', { name: 'Menu' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
  expect(screen.getByText('/ Recurring')).toBeInTheDocument()
})

test('✕ closes the menu and returns focus', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/settings')

  const menu = await openMenu(user)
  await user.click(within(menu).getByRole('button', { name: 'Close menu' }))

  expect(screen.queryByRole('dialog', { name: 'Menu' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
  expect(location()).toBe('/settings')
})

test('the backdrop closes the menu and returns focus', async () => {
  const user = userEvent.setup()
  renderApp('/settings')

  await openMenu(user)
  await user.click(screen.getByTestId('sidebar-backdrop'))

  expect(screen.queryByRole('dialog', { name: 'Menu' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
})

test('Escape closes the menu and returns focus', async () => {
  const user = userEvent.setup()
  renderApp('/settings')

  await openMenu(user)
  await user.keyboard('{Escape}')

  expect(screen.queryByRole('dialog', { name: 'Menu' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
})

test('Tab stays inside the open menu, both ways', async () => {
  const user = userEvent.setup()
  renderApp('/overview')

  const menu = await openMenu(user)
  const close = within(menu).getByRole('button', { name: 'Close menu' })
  const settings = within(menu).getByRole('link', { name: 'Settings' })

  settings.focus()
  await user.tab()
  expect(close).toHaveFocus()
  await user.tab({ shift: true })
  expect(settings).toHaveFocus()
})

test('the menu names the account count and the month shown', async () => {
  const user = userEvent.setup()
  renderApp('/overview')

  const menu = await openMenu(user)
  expect(menu).toHaveTextContent(`${fixtures.accounts.length} accounts`)
  expect(menu).toHaveTextContent('Showing September 2026')
})

const SELF_HOSTED_BANNER =
  'Corgi runs on your own server (finalysis-selfhost): merchant names and amounts are sent to it for categorization, ' +
  'and chat questions with the figures they need are sent for answers.'
const LOCAL_BANNER = 'Corgi runs on this computer: nothing is sent anywhere.'

const strip = () => document.querySelector('.corgi-banner')

test('no banner while Corgi is off', async () => {
  renderApp('/overview')

  expect(await screen.findByRole('switch', { name: 'Dark theme' })).toBeInTheDocument()
  expect(await screen.findByText('Where it went')).toBeInTheDocument()
  expect(strip()).toBeNull()
})

// docs/plans/phase-9.md §3.5: on every tab, for every path but Off, in SEC-01's words and the path's colour.
for (const [name, ai, wording, tone] of [
  ['Cloud', cloud('bedrock').ai, BANNER, 'cloud'],
  ['Self-hosted', { path: 'SELF_HOSTED', server: 'finalysis-selfhost', provider: 'ollama', reachable: true },
    SELF_HOSTED_BANNER, 'self-hosted'],
  ['Local', { path: 'LOCAL', provider: 'ollama', reachable: true }, LOCAL_BANNER, 'local'],
] as const) {
  test(`the ${name} banner shows SEC-01's wording on every tab`, async () => {
    for (const path of ['/overview', '/settings', '/chat']) {
      renderApp(path, { '/api/status': { ...fixtures.statusOff, ai } })

      expect(await screen.findByText(wording, { selector: '.corgi-banner' })).toHaveClass(`corgi-banner-${tone}`)
      expect(strip()?.textContent).toBe(wording)
      cleanup()
    }
  })
}

test('an unknown cloud provider is named as the backend reports it', async () => {
  renderApp('/overview', { '/api/status': cloud('othercloud') })

  expect(await screen.findByText(/Cloud AI is on/, { selector: '.corgi-banner' }))
    .toHaveTextContent('Cloud AI is on (othercloud)')
})

test('the picker is year first: it opens on the latest complete month, and a month without statements can’t be chosen', async () => {
  const { requests } = renderApp('/overview')

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  expect(picker).toHaveValue('2026-09')
  const year = screen.getByRole('combobox', { name: 'Year' })
  expect(year).toHaveValue('2026')
  expect(within(year).getAllByRole('option').map((o) => o.textContent)).toEqual(['2026'])
  const options = within(picker).getAllByRole('option') as HTMLOptionElement[]
  expect(options.map((o) => o.textContent)).toEqual([
    'January (no statements)',
    'February (no statements)',
    'March (no statements)',
    'April (partial)',
    'May',
    'June',
    'July',
    'August',
    'September',
    'October (partial)',
    'November (no statements)',
    'December (no statements)',
  ])
  expect(options.filter((o) => o.disabled).map((o) => o.value)).toEqual([
    '2026-01',
    '2026-02',
    '2026-03',
    '2026-11',
    '2026-12',
  ])
  // The months come from their own read, not from the totals, whose range is limited to 24 months.
  expect(requests).toContain('/api/analytics/coverage/months')
  expect(requests.filter((r) => r.startsWith('/api/analytics/months'))).toEqual([])
})

/** Ten years of months, October 2016 to October 2026, as edition 2 has them; `none` have no statements. */
function tenYears(none: string[] = []) {
  const months: { month: string; coverage: string }[] = []
  for (let year = 2016; year <= 2026; year++) {
    for (let m = 1; m <= 12; m++) {
      const month = `${year}-${String(m).padStart(2, '0')}`
      if (month >= '2016-10' && month <= '2026-10') {
        months.push({ month, coverage: none.includes(month) ? 'NONE' : month === '2026-10' ? 'PARTIAL' : 'COMPLETE' })
      }
    }
  }
  return { latestMonth: '2026-10', latestCompleteMonth: '2026-09', months }
}

test('ten years of statements: every year is listed, and a month from 2016 in the URL is the month shown', async () => {
  const { requests } = renderApp('/overview?month=2016-11', { '/api/analytics/coverage/months': tenYears() })

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  expect(picker).toHaveValue('2016-11')
  const year = screen.getByRole('combobox', { name: 'Year' })
  expect(year).toHaveValue('2016')
  expect(within(year).getAllByRole('option').map((o) => o.textContent)).toEqual([
    '2026', '2025', '2024', '2023', '2022', '2021', '2020', '2019', '2018', '2017', '2016',
  ])
  expect(within(picker).getAllByRole('option')).toHaveLength(12)
  expect((within(picker).getByRole('option', { name: 'September (no statements)' }) as HTMLOptionElement).disabled).toBe(true)
  await vi.waitFor(() => expect(requests).toContain('/api/dashboard?month=2016-11'))
})

test('‹ steps back past 24 months and across a year, and stops only at the first month with data', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/overview?month=2024-11', { '/api/analytics/coverage/months': tenYears() })

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  const previous = screen.getByRole('button', { name: 'Previous month' })
  expect(previous).toBeEnabled()
  await user.click(previous)
  expect(picker).toHaveValue('2024-10')
  expect(location()).toBe('/overview?month=2024-10')

  await user.selectOptions(screen.getByRole('combobox', { name: 'Year' }), '2017')
  await user.selectOptions(picker, '2017-01')
  await user.click(previous)
  expect(picker).toHaveValue('2016-12')
  expect(screen.getByRole('combobox', { name: 'Year' })).toHaveValue('2016')
  await user.click(previous)
  await user.click(previous)
  expect(picker).toHaveValue('2016-10')
  expect(previous).toBeDisabled()
})

test('choosing a year keeps the month when that year has it, else that year’s latest month with data', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/overview?month=2026-03', {
    '/api/analytics/coverage/months': tenYears(['2019-03']),
  })

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  const year = screen.getByRole('combobox', { name: 'Year' })
  await user.selectOptions(year, '2021')
  expect(location()).toBe('/overview?month=2021-03')

  await user.selectOptions(year, '2019')
  expect(picker).toHaveValue('2019-12')
  expect((within(picker).getByRole('option', { name: 'March (no statements)' }) as HTMLOptionElement).disabled).toBe(true)

  await user.selectOptions(year, '2016')
  expect(picker).toHaveValue('2016-12')
})

test('‹ and › skip a month without statements', async () => {
  const user = userEvent.setup()
  renderApp('/overview?month=2019-04', { '/api/analytics/coverage/months': tenYears(['2019-03']) })

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  await user.click(screen.getByRole('button', { name: 'Previous month' }))
  expect(picker).toHaveValue('2019-02')
  await user.click(screen.getByRole('button', { name: 'Next month' }))
  expect(picker).toHaveValue('2019-04')
})

test('choosing a month puts it in the URL, and the tabs keep it', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/overview?month=2026-10&keep=1')

  await user.selectOptions(await screen.findByRole('combobox', { name: 'Month' }), '2026-08')

  expect(location()).toBe('/overview?month=2026-08&keep=1')
  const menu = await openMenu(user)
  expect(menu).toHaveTextContent('Showing August 2026')
  expect(within(menu).getByRole('link', { name: 'Alerts' })).toHaveAttribute('href', '/alerts?month=2026-08')
})

test('‹ and › step through the months with data, and stop at either end', async () => {
  const user = userEvent.setup()
  const { location } = renderApp('/overview?month=2026-09')

  const picker = await screen.findByRole('combobox', { name: 'Month' })
  const previous = screen.getByRole('button', { name: 'Previous month' })
  const next = screen.getByRole('button', { name: 'Next month' })

  await user.click(previous)
  expect(location()).toBe('/overview?month=2026-08')
  expect(picker).toHaveValue('2026-08')

  await user.click(next)
  await user.click(next)
  expect(picker).toHaveValue('2026-10')
  expect(next).toBeDisabled()

  await user.selectOptions(picker, '2026-04')
  expect(previous).toBeDisabled()
  expect(next).toBeEnabled()
})

test('a month without data in the URL falls back to the latest complete month', async () => {
  renderApp('/overview?month=2019-01')

  expect(await screen.findByRole('combobox', { name: 'Month' })).toHaveValue('2026-09')
})

test('the partial month can still be chosen', async () => {
  renderApp('/overview?month=2026-10')

  expect(await screen.findByRole('combobox', { name: 'Month' })).toHaveValue('2026-10')
})

test('when no month is complete, the latest month', async () => {
  renderApp('/overview', { '/api/analytics/coverage': { ...fixtures.coverage, latestCompleteMonth: null } })

  expect(await screen.findByRole('combobox', { name: 'Month' })).toHaveValue('2026-10')
})

test('without statements there is no picker and the tabs still work', async () => {
  renderApp('/settings', {
    '/api/analytics/coverage': { lastCoveredDay: null, latestMonth: null, latestCompleteMonth: null, accounts: [] },
    '/api/analytics/coverage/months': { latestMonth: null, latestCompleteMonth: null, months: [] },
    '/api/accounts': [],
  })

  expect(await screen.findByRole('heading', { level: 1, name: 'Settings' })).toBeInTheDocument()
  expect(screen.queryByRole('combobox', { name: 'Month' })).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Previous month' })).not.toBeInTheDocument()
  const menu = await openMenu(userEvent.setup())
  expect(menu).toHaveTextContent('0 accounts')
  expect(within(menu).getAllByRole('link')).toHaveLength(8)
})

test('an unreachable backend is said plainly', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('Failed to fetch')))
  const { MemoryRouter } = await import('react-router-dom')
  const { render } = await import('@testing-library/react')
  const { default: AppRoutes } = await import('../routes')
  render(
    <MemoryRouter initialEntries={['/overview']}>
      <AppRoutes />
    </MemoryRouter>,
  )

  await waitFor(() => expect(screen.getByText('Backend unreachable: Failed to fetch')).toBeInTheDocument())
})
