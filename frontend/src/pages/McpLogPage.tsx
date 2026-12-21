import { useCallback, useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import {
  ApiProblem,
  mcp,
  type McpCallsPage,
  type McpRefusalsPage,
  type McpStatus,
  type McpSummary,
} from '../api'
import { AS_REPORTED, clientLabel, MCP_TITLE, ONLY_HERE, REFUSAL_REASONS } from '../components/mcp/mcpText'
import { formatBytes, formatCount, formatDate, formatDateTime } from '../format'

/** The filter's value for the clients that sent no name: no real name can be it, since names are never empty. */
const UNNAMED = ''
const EVERY = '*'

function calls(count: number): string {
  return count === 1 ? '1 call' : `${formatCount(count)} calls`
}

/** Previous and Next, with the page said between them; the page numbers are the API's. */
function Pager({
  label,
  page,
  pages,
  previous,
  next,
  go,
}: {
  label: string
  page: number
  pages: number
  previous: number | null
  next: number | null
  go: (page: number) => void
}) {
  return (
    <nav className="mcp-pager" aria-label={label}>
      <button type="button" className="button-secondary" disabled={previous === null} onClick={() => previous !== null && go(previous)}>
        Previous
      </button>
      <span role="status">
        Page {formatCount(page)} of {formatCount(pages)}
      </span>
      <button type="button" className="button-secondary" disabled={next === null} onClick={() => next !== null && go(next)}>
        Next
      </button>
    </nav>
  )
}

/** A delete that asks first: the control, then the question in its place. */
function ClearControl({
  label,
  question,
  disabled,
  onClear,
}: {
  label: string
  question: string
  disabled: boolean
  onClear: () => Promise<void>
}) {
  const [asking, setAsking] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function clear() {
    setBusy(true)
    setError(null)
    try {
      await onClear()
      setAsking(false)
    } catch (e) {
      setError((e as Error).message)
    }
    setBusy(false)
  }

  if (!asking) {
    return (
      <button type="button" className="button-secondary" disabled={disabled} onClick={() => setAsking(true)}>
        {label}
      </button>
    )
  }
  return (
    <div role="alertdialog" aria-label={`${label}?`} className="confirm">
      <p>{question}</p>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      <div className="import-actions">
        <button type="button" className="button-danger" disabled={busy} onClick={() => void clear()}>
          {label}
        </button>
        <button type="button" className="button-secondary" disabled={busy} onClick={() => setAsking(false)}>
          Keep it
        </button>
      </div>
    </div>
  )
}

/** The calls: the counts, the two filters, the list, its pages, and Clear log. */
function Calls() {
  const [summary, setSummary] = useState<McpSummary | null>(null)
  const [list, setList] = useState<McpCallsPage | null>(null)
  const [client, setClient] = useState(EVERY)
  const [tool, setTool] = useState(EVERY)
  const [page, setPage] = useState(1)
  const [error, setError] = useState<string | null>(null)
  const [cleared, setCleared] = useState(false)

  const load = useCallback(() => {
    let live = true
    mcp
      .calls({
        client: client === EVERY || client === UNNAMED ? null : client,
        unnamed: client === UNNAMED,
        tool: tool === EVERY ? null : tool,
        page,
      })
      .then((read) => live && setList(read))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
  }, [client, tool, page])

  useEffect(load, [load])

  const loadSummary = useCallback(() => {
    mcp
      .summary()
      .then(setSummary)
      .catch((e: Error) => setError(e.message))
  }, [])

  useEffect(loadSummary, [loadSummary])

  async function clear() {
    await mcp.clearCalls()
    setCleared(true)
    setClient(EVERY)
    setTool(EVERY)
    setPage(1)
    loadSummary()
    load()
  }

  return (
    <section className="card" aria-labelledby="mcp-calls">
      <h2 id="mcp-calls">Calls</h2>
      {error && (
        <p role="alert" className="error">
          Couldn’t read the log: {error}
        </p>
      )}
      {summary && (
        <div className="mcp-summary" role="group" aria-label="Calls per client">
          <p>
            <strong>{calls(summary.callsToday)} today</strong> ({formatDate(summary.day, true)}),{' '}
            <strong>{formatCount(summary.callsLast30Days)} in the last 30 days.</strong>
          </p>
          {summary.clients.length > 0 && (
            <ul>
              {summary.clients.map((c) => (
                <li key={c.clientName ?? UNNAMED}>
                  <span className="mcp-client">{clientLabel(c.clientName)}</span>: {formatCount(c.callsToday)} today,{' '}
                  {formatCount(c.callsLast30Days)} in the last 30 days
                </li>
              ))}
            </ul>
          )}
          <p className="muted">
            A client’s name is {AS_REPORTED}: any program can give any name, so read it as what the program said.
          </p>
        </div>
      )}
      <div className="filters mcp-filters">
        <label>
          Client
          <select
            value={client}
            onChange={(e) => {
              setClient(e.target.value)
              setPage(1)
            }}
          >
            <option value={EVERY}>Every client</option>
            {summary?.clients.map((c) => (
              <option key={c.clientName ?? UNNAMED} value={c.clientName ?? UNNAMED}>
                {clientLabel(c.clientName)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Tool
          <select
            value={tool}
            onChange={(e) => {
              setTool(e.target.value)
              setPage(1)
            }}
          >
            <option value={EVERY}>Every tool</option>
            {summary?.tools.map((t) => (
              <option key={t} value={t}>
                {t}
              </option>
            ))}
          </select>
        </label>
      </div>
      {cleared && <p role="status">The log is cleared.</p>}
      {list && list.total === 0 && <p className="muted">No calls {client === EVERY && tool === EVERY ? 'recorded' : 'match'}.</p>}
      {list && list.total > 0 && (
        <>
          <p className="muted" role="status">
            {calls(list.total)}, newest first.
          </p>
          <div className="table-scroll" tabIndex={0} role="region" aria-label="Calls, newest first">
            <table className="preview-table mcp-table">
              <thead>
                <tr>
                  <th scope="col">Time</th>
                  <th scope="col">
                    Client <span className="muted">({AS_REPORTED})</span>
                  </th>
                  <th scope="col">Tool</th>
                  <th scope="col">Arguments</th>
                  <th scope="col">Outcome</th>
                  <th scope="col">Result size</th>
                  <th scope="col">Embedding request</th>
                </tr>
              </thead>
              <tbody>
                {list.calls.map((call) => (
                  <tr key={call.id}>
                    <td>{formatDateTime(call.calledAt)}</td>
                    <td className="mcp-client">{clientLabel(call.clientName)}</td>
                    <td>
                      <code>{call.tool}</code>
                    </td>
                    <td className="mcp-arguments">
                      <code>{call.arguments}</code>
                      {call.argumentsCut && <span className="muted"> (cut to 4,000 characters)</span>}
                    </td>
                    <td>{call.status === 'OK' ? 'OK' : `Error: ${call.status}`}</td>
                    <td>{formatBytes(call.resultBytes)}</td>
                    <td>{call.embeddingRequest ? 'Yes' : 'No'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager
            label="Pages of calls"
            page={list.page}
            pages={list.pages}
            previous={list.previousPage}
            next={list.nextPage}
            go={setPage}
          />
        </>
      )}
      <p className="muted">
        “Embedding request” says whether a search asked the embedding model for a vector, as a search in chat does.
        Calls are kept as long as chat history, then deleted.
      </p>
      <ClearControl
        label="Clear log"
        question="Delete every recorded call? This can’t be undone. Refused requests are kept apart and stay."
        disabled={!summary || summary.clients.length === 0}
        onClear={clear}
      />
    </section>
  )
}

/** The refused requests: no tool ran, so only when, why and the client's own name. Opening the list marks it seen. */
function Refused({ onSeen }: { onSeen: () => void }) {
  const [list, setList] = useState<McpRefusalsPage | null>(null)
  const [page, setPage] = useState(1)
  const [error, setError] = useState<string | null>(null)
  const [cleared, setCleared] = useState(false)

  const load = useCallback(() => {
    let live = true
    mcp
      .refusals(page)
      .then((read) => live && setList(read))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
  }, [page])

  useEffect(load, [load])

  useEffect(() => {
    mcp
      .refusalsSeen()
      .then(onSeen)
      .catch(() => undefined) // The count in Settings stays; the list itself is unaffected.
    // Once, when the list opens.
  }, [])

  async function clear() {
    await mcp.clearRefusals()
    setCleared(true)
    setPage(1)
    load()
  }

  return (
    <section className="card" aria-labelledby="mcp-refused">
      <h2 id="mcp-refused">Refused requests</h2>
      <p className="muted">
        Requests the server turned away before any tool ran. Only the time, the reason and the client’s name are kept:
        never what was asked, and never any part of a token.
      </p>
      {error && (
        <p role="alert" className="error">
          Couldn’t read the refused requests: {error}
        </p>
      )}
      {cleared && <p role="status">The refused requests are cleared.</p>}
      {list && list.total === 0 && <p className="muted">No refused requests.</p>}
      {list && list.total > 0 && (
        <>
          <p className="muted" role="status">
            {formatCount(list.total)} refused, newest first. At most {formatCount(list.kept)} are kept; older ones are
            deleted as new ones come.
          </p>
          <div className="table-scroll" tabIndex={0} role="region" aria-label="Refused requests, newest first">
            <table className="preview-table mcp-table">
              <thead>
                <tr>
                  <th scope="col">Time</th>
                  <th scope="col">Reason</th>
                  <th scope="col">
                    Client <span className="muted">({AS_REPORTED})</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {list.refusals.map((refusal) => (
                  <tr key={refusal.id}>
                    <td>{formatDateTime(refusal.refusedAt)}</td>
                    <td>{REFUSAL_REASONS[refusal.reason] ?? refusal.reason}</td>
                    <td className="mcp-client">{clientLabel(refusal.clientName)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager
            label="Pages of refused requests"
            page={list.page}
            pages={list.pages}
            previous={list.previousPage}
            next={list.nextPage}
            go={setPage}
          />
        </>
      )}
      <ClearControl
        label="Clear refused requests"
        question="Delete every refused request? This can’t be undone."
        disabled={!list || list.total === 0}
        onClear={clear}
      />
    </section>
  )
}

/**
 * Settings → Outside AI clients → Access log (docs/plans/phase-10.md §24.1 B, C): what outside programs asked the MCP
 * server for, and in a second view what it refused. Read-only but for the two clears and "seen". On the phone it only
 * says where it is available: the API answers this computer alone.
 */
export default function McpLogPage() {
  const [params, setParams] = useSearchParams()
  const view = params.get('view') === 'refused' ? 'refused' : 'calls'
  const [status, setStatus] = useState<McpStatus | null>(null)
  const [phone, setPhone] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const readStatus = useCallback(() => {
    mcp
      .status()
      .then(setStatus)
      .catch((e: Error) => {
        if (e instanceof ApiProblem && e.slug === 'local-only') {
          setPhone(true)
        } else {
          setError(e.message)
        }
      })
  }, [])

  useEffect(readStatus, [readStatus])

  const show = (next: 'calls' | 'refused') =>
    setParams((current) => {
      const updated = new URLSearchParams(current)
      if (next === 'refused') {
        updated.set('view', 'refused')
      } else {
        updated.delete('view')
      }
      return updated
    })

  return (
    <section className="page">
      <h1>Access log</h1>
      <p className="muted">
        {MCP_TITLE} · <Link to="/settings">Back to Settings</Link>
      </p>
      {phone && <p className="card">{ONLY_HERE}</p>}
      {error && (
        <p role="alert" className="card error">
          Couldn’t read this setting: {error}
        </p>
      )}
      {status && (
        <>
          <p>
            The server is <strong>{status.enabled ? 'on' : 'off'}</strong>
            {!status.allowed && ' (not allowed by the backend’s configuration)'}.
          </p>
          <div className="segmented" role="group" aria-label="Show">
            <button type="button" aria-pressed={view === 'calls'} onClick={() => show('calls')}>
              Calls
            </button>
            <button type="button" aria-pressed={view === 'refused'} onClick={() => show('refused')}>
              Refused requests
              {view !== 'refused' && status.refusedSinceSeen > 0 && ` (${formatCount(status.refusedSinceSeen)} new)`}
            </button>
          </div>
          {view === 'calls' && <Calls />}
          {view === 'refused' && <Refused onSeen={readStatus} />}
        </>
      )}
    </section>
  )
}
