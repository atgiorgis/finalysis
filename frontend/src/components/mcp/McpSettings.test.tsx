import '@testing-library/jest-dom/vitest'
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { McpEnabled, McpStatus } from '../../api'
import { SHORT_NAME } from '../../brand'
import { mcpOffFixture, mcpOnFixture } from '../../test/fixtures'
import { renderApp, type Write } from '../../test/renderApp'

/**
 * Settings → Outside AI clients (docs/plans/phase-10.md §24.1 A, E; §24.3): off by default, the token shown once and
 * kept nowhere, the status, the unavailable and phone states, and the two client configurations.
 */

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  localStorage.clear()
  sessionStorage.clear()
})

const TOKEN = 'synthetic-token-one-AAAAAAAAAAAAAAAAAAAAAAAAAA'
const SECOND = 'synthetic-token-two-BBBBBBBBBBBBBBBBBBBBBBBBBB'
const STATUS = '/api/mcp/status'

/** A backend that keeps the switch: `enable` answers the next token, `status` never one. */
function backend(start: McpStatus, tokens: string[] = [TOKEN, SECOND]) {
  let status = start
  const left = [...tokens]
  const onWrite = (write: Write) => {
    if (write.url === '/api/mcp/enable') {
      status = { ...mcpOnFixture, lastCallAt: status.lastCallAt, refusedSinceSeen: status.refusedSinceSeen }
      const enabled: McpEnabled = {
        enabled: true,
        enabledAt: status.enabledAt,
        endpoint: status.endpoint,
        address: status.address,
        token: left.shift() ?? 'no-more-tokens',
      }
      return Response.json(enabled)
    }
    if (write.url === '/api/mcp/disable') {
      status = { ...status, enabled: false, enabledAt: null }
      return Response.json(status)
    }
    return undefined
  }
  return { routes: { [STATUS]: () => Response.json(status) }, onWrite }
}

async function section(): Promise<HTMLElement> {
  return screen.findByRole('region', { name: 'Outside AI clients (MCP)' })
}

test('off by default: what it does in plain words, one control, and no token anywhere', async () => {
  const { writes } = renderApp('/settings')
  const card = await section()

  expect(await within(card).findByText('Off')).toBeInTheDocument()
  expect(card).toHaveTextContent('no program can connect')
  expect(card).toHaveTextContent(
    'Lets other AI programs on this computer, such as a coding assistant, read the same figures Corgi can. ' +
      'They cannot change anything. When such a program uses a cloud model, the figures it asks for go to that ' +
      `provider, and ${SHORT_NAME} does not check what that program writes about them.`,
  )
  expect(within(card).getAllByRole('button').map((b) => b.textContent)).toEqual(['Turn on'])
  expect(within(card).queryByLabelText('Token')).toBeNull()
  expect(within(card).queryByLabelText('Address')).toBeNull()
  expect(within(card).queryByText('Connect a client')).toBeNull()
  expect(within(card).getByRole('link', { name: 'Access log' })).toHaveAttribute('href', '/settings/outside-clients')
  expect(writes).toEqual([])
})

test('turning it on shows the token once, with Copy and the address, and says it will not be shown again', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  const { writes, location } = renderApp('/settings', routes, onWrite)
  const card = await section()

  await user.click(await within(card).findByRole('button', { name: 'Turn on' }))

  const token = await within(card).findByLabelText('Token')
  expect(token).toHaveValue(TOKEN)
  expect(token).toHaveAttribute('readonly')
  expect(within(card).getByLabelText('Address')).toHaveValue('http://127.0.0.1:8080/mcp')
  const shown = within(card).getByRole('group', { name: 'Your new token' })
  expect(shown).toHaveTextContent('Copy the token now: it will not be shown again.')
  expect(shown).toHaveTextContent('If you lose it, make a new one here; the old one then stops working.')
  expect(within(card).getByText('On')).toBeInTheDocument()
  expect(within(card).getByText('On. Programs on this computer can connect with the token.')).toHaveAttribute(
    'role',
    'status',
  )
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual(['POST /api/mcp/enable'])
  expect(writes[0].body).toBeUndefined()

  await user.click(within(shown).getByRole('button', { name: 'Copy token' }))
  expect(await navigator.clipboard.readText()).toBe(TOKEN)
  expect(shown).toHaveTextContent('Copied. Paste it into the client, then clear the clipboard.')

  // Kept in the component only: not in the address bar, not in the browser's storage.
  expect(location()).toBe('/settings')
  expect(JSON.stringify({ ...localStorage }) + JSON.stringify({ ...sessionStorage })).not.toContain(TOKEN)
})

test('the token is not shown again: opening Settings later shows the switch on and no token', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  const first = renderApp('/settings', routes, onWrite)
  await user.click(await within(await section()).findByRole('button', { name: 'Turn on' }))
  expect(await screen.findByLabelText('Token')).toHaveValue(TOKEN)
  first.unmount()

  const { requests } = renderApp('/settings', routes, onWrite)
  const card = await section()

  expect(await within(card).findByText('On')).toBeInTheDocument()
  expect(within(card).queryByLabelText('Token')).toBeNull()
  expect(document.body.innerHTML).not.toContain(TOKEN)
  expect(within(card).getByLabelText('Address')).toHaveValue('http://127.0.0.1:8080/mcp')
  expect(requests.filter((r) => r.includes('/api/mcp'))).toEqual([STATUS])
})

test('New token asks first, then replaces the token shown; keeping the current one sends nothing', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  const { writes } = renderApp('/settings', routes, onWrite)
  const card = await section()
  await user.click(await within(card).findByRole('button', { name: 'Turn on' }))
  expect(await within(card).findByLabelText('Token')).toHaveValue(TOKEN)

  await user.click(within(card).getByRole('button', { name: 'New token' }))
  const question = within(card).getByRole('alertdialog', { name: 'Make a new token?' })
  expect(question).toHaveTextContent('The current one stops working at once, in every program that uses it.')
  await user.click(within(question).getByRole('button', { name: 'Keep the current one' }))
  expect(within(card).queryByRole('alertdialog')).toBeNull()
  expect(writes).toHaveLength(1)
  expect(within(card).getByLabelText('Token')).toHaveValue(TOKEN)

  await user.click(within(card).getByRole('button', { name: 'New token' }))
  await user.click(within(card).getByRole('button', { name: 'Make a new token' }))

  await waitFor(() => expect(within(card).getByLabelText('Token')).toHaveValue(SECOND))
  expect(document.body.innerHTML).not.toContain(TOKEN)
  expect(within(card).getByText('New token made. The old one no longer works.')).toBeInTheDocument()
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual(['POST /api/mcp/enable', 'POST /api/mcp/enable'])
})

test('turning it off is one click, takes the token off the page and leaves only Turn on', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  const { writes } = renderApp('/settings', routes, onWrite)
  const card = await section()
  await user.click(await within(card).findByRole('button', { name: 'Turn on' }))
  await within(card).findByLabelText('Token')

  await user.click(within(card).getByRole('button', { name: 'Turn off' }))

  expect(await within(card).findByText('Off. No program can connect, and the token no longer works.')).toBeInTheDocument()
  expect(writes.at(-1)).toMatchObject({ method: 'POST', url: '/api/mcp/disable' })
  expect(within(card).queryByLabelText('Token')).toBeNull()
  expect(document.body.innerHTML).not.toContain(TOKEN)
  expect(within(card).getAllByRole('button').map((b) => b.textContent)).toEqual(['Turn on'])
})

test('the status: on since when, the last call, and the refused requests since the last visit', async () => {
  renderApp('/settings', { [STATUS]: mcpOnFixture })
  const card = await section()

  expect(await within(card).findByText('On')).toBeInTheDocument()
  const terms = within(card).getAllByRole('term').map((dt) => [dt.textContent, dt.nextElementSibling?.textContent])
  expect(terms).toEqual([
    ['Status', 'On · since Oct 20, 2026, 09:15'],
    ['Last call', 'Oct 23, 2026, 14:05'],
    ['Refused requests', '3 since you last looked'],
  ])
  expect(within(card).getByRole('link', { name: '3 since you last looked' })).toHaveAttribute(
    'href',
    '/settings/outside-clients?view=refused',
  )
  cleanup()

  renderApp('/settings', { [STATUS]: { ...mcpOnFixture, lastCallAt: null, refusedSinceSeen: 0 } })
  const quiet = await section()
  expect(await within(quiet).findByText('None recorded')).toBeInTheDocument()
  expect(within(quiet).queryByText('Refused requests')).toBeNull()
})

test('forbidden by configuration: shown as unavailable with the reason, and no control', async () => {
  const { writes } = renderApp('/settings', { [STATUS]: { ...mcpOffFixture, allowed: false } })
  const card = await section()

  expect(await within(card).findByText(new RegExp(`Unavailable: this copy of ${SHORT_NAME} is configured not to allow it`))).toBeInTheDocument()
  expect(card).toHaveTextContent('finalysis.mcp.allowed=false')
  expect(within(card).queryAllByRole('button')).toEqual([])
  expect(within(card).queryAllByRole('link')).toEqual([])
  expect(within(card).queryByText('Off')).toBeNull()
  expect(writes).toEqual([])
})

test('on the phone listener the section says it is available only on this computer, with no control', async () => {
  renderApp('/settings', {
    [STATUS]: () => Response.json({ type: 'urn:finalysis:problem:local-only', status: 403 }, { status: 403 }),
  })
  const card = await section()

  expect(await within(card).findByText(/Available only on this computer\./)).toBeInTheDocument()
  expect(within(card).queryAllByRole('button')).toEqual([])
  expect(within(card).queryAllByRole('textbox')).toEqual([])
  expect(within(card).queryByRole('alert')).toBeNull()
  // The rest of Settings is as it was.
  expect(screen.getByRole('region', { name: 'Chat costs' })).toBeInTheDocument()
})

test('a status that can’t be read is said plainly', async () => {
  renderApp('/settings', { [STATUS]: undefined })

  expect(await within(await section()).findByRole('alert')).toHaveTextContent('Couldn’t read this setting')
})

test('Connect a client: both configurations with this computer’s address and a placeholder, both not yet verified', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  renderApp('/settings', routes, onWrite)
  const card = await section()
  await user.click(await within(card).findByRole('button', { name: 'Turn on' }))
  await within(card).findByLabelText('Token')

  await user.click(within(card).getByText('Connect a client'))

  const claude = within(card).getByLabelText('Claude Code command')
  const gemini = within(card).getByLabelText('Gemini CLI settings')
  expect(claude.textContent).toBe(
    'claude mcp add --transport http finalysis http://127.0.0.1:8080/mcp \\\n  --header "Authorization: Bearer <token>"',
  )
  expect(JSON.parse(gemini.textContent ?? '')).toEqual({
    mcpServers: {
      finalysis: { httpUrl: 'http://127.0.0.1:8080/mcp', headers: { Authorization: 'Bearer <token>' } },
    },
  })
  // The token just shown is never written into a configuration: the placeholder stays.
  expect(claude.textContent + (gemini.textContent ?? '')).not.toContain(TOKEN)
  const panel = claude.closest('details') as HTMLElement
  expect(within(panel).getAllByText('Not yet verified')).toHaveLength(2)
  expect(within(panel).getByRole('heading', { level: 3, name: /Claude Code/ })).toBeInTheDocument()
  expect(within(panel).getByRole('heading', { level: 3, name: /Gemini CLI/ })).toBeInTheDocument()
  expect(panel).toHaveTextContent('Neither has been tried against this server yet')
})

test('every control is a real one with a name, reachable by keyboard in order', async () => {
  const user = userEvent.setup()
  const { routes, onWrite } = backend(mcpOffFixture)
  renderApp('/settings', routes, onWrite)
  const card = await section()
  await user.click(await within(card).findByRole('button', { name: 'Turn on' }))
  await within(card).findByLabelText('Token')

  const names = [...card.querySelectorAll<HTMLElement>('input, button, a[href], summary, pre[tabindex]')].map(
    (el) => `${el.tagName.toLowerCase()}:${el.getAttribute('aria-label') ?? (el as HTMLInputElement).labels?.[0]?.textContent ?? el.textContent}`,
  )
  expect(names).toEqual([
    'input:Token',
    'button:Copy token',
    'input:Address',
    'button:Copy address',
    'button:Turn off',
    'button:New token',
    'a:Access log',
    'summary:Connect a client',
    'pre:Claude Code command',
    'pre:Gemini CLI settings',
  ])
  for (const el of card.querySelectorAll<HTMLElement>('input, button, a[href]')) {
    expect(el.tabIndex, el.textContent ?? '').toBeGreaterThanOrEqual(0)
  }
  within(card).getByLabelText('Token').focus()
  await user.tab()
  expect(within(card).getByRole('button', { name: 'Copy token' })).toHaveFocus()
})
