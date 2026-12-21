import { useEffect, useId, useState } from 'react'
import { Link } from 'react-router-dom'
import { ApiProblem, mcp, type McpStatus } from '../../api'
import { SHORT_NAME } from '../../brand'
import { AI_NAME } from '../../corgi'
import { formatCount, formatDateTime } from '../../format'
import { MCP_LOG_PATH, MCP_TITLE, ONLY_HERE } from './mcpText'

const TOKEN_PLACEHOLDER = '<token>'

/** The two clients' configurations, as the README gives them, with this computer's address and no token. */
function claudeCodeSetup(address: string): string {
  return `claude mcp add --transport http finalysis ${address} \\\n  --header "Authorization: Bearer ${TOKEN_PLACEHOLDER}"`
}

function geminiSetup(address: string): string {
  return JSON.stringify(
    { mcpServers: { finalysis: { httpUrl: address, headers: { Authorization: `Bearer ${TOKEN_PLACEHOLDER}` } } } },
    null,
    2,
  )
}

/** A value to copy: a read-only field with its label, and a Copy button that says whether it worked. */
function CopyField({ label, value, secret = false }: { label: string; value: string; secret?: boolean }) {
  const [copied, setCopied] = useState<'yes' | 'failed' | null>(null)

  async function copy() {
    try {
      await navigator.clipboard.writeText(value)
      setCopied('yes')
    } catch {
      setCopied('failed')
    }
  }

  return (
    <div className="mcp-copy">
      <label>
        {label}
        <input
          type="text"
          readOnly
          value={value}
          spellCheck={false}
          autoComplete="off"
          onFocus={(e) => e.currentTarget.select()}
        />
      </label>
      <button
        type="button"
        className="button-secondary"
        aria-label={`Copy ${label.toLowerCase()}`}
        onClick={() => void copy()}
      >
        Copy
      </button>
      <span role="status" className="muted">
        {copied === 'yes' && (secret ? 'Copied. Paste it into the client, then clear the clipboard.' : 'Copied.')}
        {copied === 'failed' && 'Copying didn’t work here; select the text and copy it yourself.'}
      </span>
    </div>
  )
}

/** "Connect a client": the two configurations, neither tried against this server yet, and said so on each. */
function ConnectAClient({ address }: { address: string }) {
  return (
    <details className="mcp-connect">
      <summary>Connect a client</summary>
      <p className="muted">
        Put your token in place of <code>{TOKEN_PLACEHOLDER}</code>. The token then sits in that program’s settings
        file in clear text, so turn this off when you aren’t using it.
      </p>
      <h3>
        Claude Code <span className="mcp-unverified">Not yet verified</span>
      </h3>
      <p className="muted">Run this in a terminal:</p>
      <pre className="mcp-code" tabIndex={0} aria-label="Claude Code command">
        <code>{claudeCodeSetup(address)}</code>
      </pre>
      <h3>
        Gemini CLI <span className="mcp-unverified">Not yet verified</span>
      </h3>
      <p className="muted">
        Add this to <code>~/.gemini/settings.json</code>:
      </p>
      <pre className="mcp-code" tabIndex={0} aria-label="Gemini CLI settings">
        <code>{geminiSetup(address)}</code>
      </pre>
      <p className="muted">
        Neither has been tried against this server yet; they follow each program’s own instructions for a server with
        a header.
      </p>
    </details>
  )
}

/**
 * Settings → Outside AI clients (docs/plans/phase-10.md §24.1 A, E): the MCP server's switch, off by default. Turning
 * it on, or asking for a new token, shows the token once: it lives in this component's state until the section is left
 * or the server is turned off, and nowhere else in the page (no storage, no URL). No read of the API returns it. On
 * the phone the section only says where it is available.
 */
export default function McpSettings() {
  const id = useId()
  const [status, setStatus] = useState<McpStatus | null>(null)
  const [phone, setPhone] = useState(false)
  const [token, setToken] = useState<string | null>(null)
  const [confirming, setConfirming] = useState(false)
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    mcp
      .status()
      .then(setStatus)
      .catch((e: Error) => {
        if (e instanceof ApiProblem && e.slug === 'local-only') {
          setPhone(true)
        } else {
          setMessage({ ok: false, text: `Couldn’t read this setting: ${e.message}` })
        }
      })
  }, [])

  /** On, or a new token: either way the server makes a token, shows it this once, and forgets the one before. */
  async function newToken(said: string) {
    setBusy(true)
    setMessage(null)
    setConfirming(false)
    try {
      const enabled = await mcp.enable()
      setToken(enabled.token)
      setStatus(await mcp.status())
      setMessage({ ok: true, text: said })
    } catch (err) {
      setMessage({ ok: false, text: (err as Error).message })
    }
    setBusy(false)
  }

  async function turnOff() {
    setBusy(true)
    setMessage(null)
    setConfirming(false)
    try {
      setStatus(await mcp.disable())
      setToken(null)
      setMessage({ ok: true, text: 'Off. No program can connect, and the token no longer works.' })
    } catch (err) {
      setMessage({ ok: false, text: (err as Error).message })
    }
    setBusy(false)
  }

  return (
    <section className="card" aria-labelledby={`${id}-title`}>
      <h2 id={`${id}-title`}>{MCP_TITLE}</h2>
      <p className="muted">
        Lets other AI programs on this computer, such as a coding assistant, read the same figures {AI_NAME} can. They
        cannot change anything. When such a program uses a cloud model, the figures it asks for go to that provider,
        and {SHORT_NAME} does not check what that program writes about them.
      </p>
      {phone && <p>{ONLY_HERE}</p>}
      {status && !status.allowed && (
        <p className="vault-notice">
          Unavailable: this copy of {SHORT_NAME} is configured not to allow it (<code>finalysis.mcp.allowed=false</code>{' '}
          in the backend’s configuration).
        </p>
      )}
      {status && status.allowed && (
        <>
          <dl className="facts">
            <dt>Status</dt>
            <dd>
              {status.enabled ? (
                <>
                  <strong>On</strong>
                  {status.enabledAt && <span className="muted"> · since {formatDateTime(status.enabledAt)}</span>}
                </>
              ) : (
                <>
                  <strong>Off</strong>
                  <span className="muted"> · no program can connect</span>
                </>
              )}
            </dd>
            <dt>Last call</dt>
            <dd>{status.lastCallAt ? formatDateTime(status.lastCallAt) : 'None recorded'}</dd>
            {status.refusedSinceSeen > 0 && (
              <>
                <dt>Refused requests</dt>
                <dd>
                  <Link to={`${MCP_LOG_PATH}?view=refused`}>
                    {formatCount(status.refusedSinceSeen)} since you last looked
                  </Link>
                </dd>
              </>
            )}
          </dl>
          {token && status.enabled && (
            <div className="mcp-token" role="group" aria-label="Your new token">
              <p>
                <strong>Copy the token now: it will not be shown again.</strong> If you lose it, make a new one here;
                the old one then stops working.
              </p>
              <CopyField label="Token" value={token} secret />
            </div>
          )}
          {status.enabled && <CopyField label="Address" value={status.address} />}
          {message && (
            <p role={message.ok ? 'status' : 'alert'} className={message.ok ? undefined : 'error'}>
              {message.text}
            </p>
          )}
          {confirming && (
            <div role="alertdialog" aria-label="Make a new token?" className="confirm">
              <p>Make a new token? The current one stops working at once, in every program that uses it.</p>
              <div className="import-actions">
                <button
                  type="button"
                  className="button-danger"
                  disabled={busy}
                  onClick={() => void newToken('New token made. The old one no longer works.')}
                >
                  Make a new token
                </button>
                <button type="button" className="button-secondary" disabled={busy} onClick={() => setConfirming(false)}>
                  Keep the current one
                </button>
              </div>
            </div>
          )}
          <div className="import-actions">
            {!status.enabled && (
              <button
                type="button"
                className="button-primary"
                disabled={busy}
                onClick={() => void newToken('On. Programs on this computer can connect with the token.')}
              >
                Turn on
              </button>
            )}
            {status.enabled && (
              <>
                <button type="button" className="button-secondary" disabled={busy} onClick={() => void turnOff()}>
                  Turn off
                </button>
                <button
                  type="button"
                  className="button-secondary"
                  disabled={busy || confirming}
                  onClick={() => setConfirming(true)}
                >
                  New token
                </button>
              </>
            )}
            <Link to={MCP_LOG_PATH} className="card-head-link">
              Access log
            </Link>
          </div>
          {status.enabled && <ConnectAClient address={status.address} />}
        </>
      )}
      {!status && !phone && message && (
        <p role="alert" className="error">
          {message.text}
        </p>
      )}
    </section>
  )
}
