import { useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import {
  accountWrites,
  ApiProblem,
  imports,
  type Account,
  type StatementDeleteResult,
  type StatementListItem,
} from '../../api'
import { formatDate, formatPeriod } from '../../format'
import { useDataVersion } from '../../shell/ShellData'
import { BALANCE_TEXT, STATUS_TEXT, accountLabel, plural } from './importText'

/** What a delete removes, said before it happens: the statement and the rows it imported (ING-07). */
export function deleteQuestion(period: string, account: string, transactionCount: number | null): string {
  const rows =
    transactionCount === null ? 'the transactions it imported' : `the ${plural(transactionCount, 'transaction')} it imported`
  return `Delete the statement ${period} of ${account}? This removes ${rows}, and any transfer links on them. The file can be imported again afterwards.`
}

/**
 * What deleting the statement would lose for good, from the API's counts (docs/plans/phase-10.md §20.6): tax marks set
 * one by one and receipts. A new import brings back neither.
 */
export function lossText(marks: unknown, receipts: unknown): string {
  const markCount = typeof marks === 'number' ? marks : 0
  const receiptCount = typeof receipts === 'number' ? receipts : 0
  const parts: string[] = []
  if (markCount > 0) {
    parts.push(markCount === 1 ? '1 tax mark you set yourself' : `${markCount} tax marks you set yourself`)
  }
  if (receiptCount > 0) {
    parts.push(receiptCount === 1 ? '1 receipt' : `${receiptCount} receipts`)
  }
  const what = parts.length > 0 ? parts.join(' and ') : 'tax marks or receipts'
  const one = (markCount === 1 && receiptCount === 0) || (markCount === 0 && receiptCount === 1)
  const them = one ? 'it' : 'them'
  return `Nothing was deleted yet. This statement’s transactions have ${what}. Deleting the statement deletes ${them} for good: importing the file again does not bring ${them} back. Marks made by “Mark all from this merchant” do come back.`
}

export function deletedText(result: StatementDeleteResult): string {
  return `Statement deleted: ${plural(result.transactionsDeleted, 'transaction')} and ${plural(result.transferLinksRemoved, 'transfer link')} removed.`
}

/**
 * Asks before `DELETE /api/statements/{id}`, then says what the response removed. After it, every page reads again,
 * the shell's accounts and months included.
 */
export function ConfirmDelete({
  statementId,
  question,
  onDone,
  onCancel,
}: {
  statementId: number
  question: string
  onDone: (result: StatementDeleteResult) => void
  onCancel: () => void
}) {
  const { dataChanged } = useDataVersion()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [loss, setLoss] = useState<string | null>(null)
  const titleId = `delete-${statementId}`

  async function confirm() {
    setBusy(true)
    setError(null)
    try {
      // The first request deletes only when nothing irreplaceable goes with the statement; the API says what would.
      const result = await imports.deleteStatement(statementId, loss !== null)
      onDone(result)
      dataChanged({ shell: true })
    } catch (e) {
      if (e instanceof ApiProblem && e.slug === 'confirmation-required') {
        setLoss(lossText(e.body.taxMarksSetByYou, e.body.receipts))
      } else {
        setError((e as Error).message)
      }
      setBusy(false)
    }
  }

  return (
    <div role="alertdialog" aria-labelledby={titleId} className="confirm">
      <p id={titleId}>{question}</p>
      {loss && (
        <p role="alert" className="vault-notice">
          {loss}
        </p>
      )}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      <div className="import-actions">
        <button type="button" className="button-danger" disabled={busy} onClick={() => void confirm()}>
          {busy ? 'Deleting…' : loss ? 'Delete it and lose them' : 'Delete statement'}
        </button>
        <button type="button" className="button-secondary" disabled={busy} onClick={onCancel}>
          Cancel
        </button>
      </div>
    </div>
  )
}

function StatementRow({
  account,
  statement,
  onDeleted,
}: {
  account: Account
  statement: StatementListItem
  onDeleted: (text: string) => void
}) {
  const [confirming, setConfirming] = useState(false)
  const period = formatPeriod(statement.periodStart, statement.periodEnd)
  return (
    <li className="statement-row">
      <div className="statement-main">
        <Link to={`/transactions?statement=${statement.id}`} className="statement-link">
          {period}
        </Link>
        <span className="txn-meta muted">
          {plural(statement.transactionCount, 'transaction')}
          {statement.parsedCount !== null && ` · ${plural(statement.parsedCount, 'row')} in the file`}
          {' · '}
          {STATUS_TEXT[statement.status]}
          {statement.status === 'NEEDS_REVIEW' && statement.reviewedAt && ', accepted'}
          {' · '}
          {BALANCE_TEXT[statement.balanceCheck]}
          {' · imported '}
          {formatDate(statement.importedAt.slice(0, 10), true)}
        </span>
      </div>
      {!confirming && (
        <button
          type="button"
          className="button-secondary"
          aria-label={`Delete the statement ${period}`}
          onClick={() => setConfirming(true)}
        >
          Delete
        </button>
      )}
      {confirming && (
        <ConfirmDelete
          statementId={statement.id}
          question={deleteQuestion(period, accountLabel(account), statement.transactionCount)}
          onDone={(result) => {
            setConfirming(false)
            onDeleted(deletedText(result))
          }}
          onCancel={() => setConfirming(false)}
        />
      )}
    </li>
  )
}

/**
 * An account's closing date (DAT-01, docs/plans/phase-10.md §16.1): set, changed or cleared through
 * `PUT` and `DELETE /api/accounts/{id}/closure`. The date offered for an open account is the end of its latest
 * statement, as the API returned it; the user can type another. After a write the shell reads again, since the
 * months' coverage follows the date.
 */
function AccountClosure({ account, latestEnd }: { account: Account; latestEnd: string | null }) {
  const { dataChanged } = useDataVersion()
  const [editing, setEditing] = useState(false)
  const [date, setDate] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const label = accountLabel(account)

  const edit = () => {
    setDate(account.closedOn ?? latestEnd ?? '')
    setError(null)
    setEditing(true)
  }

  async function write(action: () => Promise<unknown>) {
    setBusy(true)
    setError(null)
    try {
      await action()
      setEditing(false)
      dataChanged({ shell: true })
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const save = (e: FormEvent) => {
    e.preventDefault()
    if (date) {
      void write(() => accountWrites.close(account.id, date))
    }
  }

  return (
    <div className="account-closure">
      {!editing && account.closedOn && (
        <div className="account-closure-row">
          <span className="muted">
            Closed on {formatDate(account.closedOn, true)}. Later months don’t wait for its statements.
          </span>
          <button
            type="button"
            className="button-secondary"
            aria-label={`Change the closing date of ${label}`}
            disabled={busy}
            onClick={edit}
          >
            Change date
          </button>
          <button
            type="button"
            className="button-secondary"
            aria-label={`Reopen ${label}`}
            disabled={busy}
            onClick={() => void write(() => accountWrites.reopen(account.id))}
          >
            {busy ? 'Reopening…' : 'Reopen'}
          </button>
        </div>
      )}
      {!editing && !account.closedOn && (
        <div className="account-closure-row">
          <button type="button" className="button-secondary" aria-label={`Mark ${label} as closed`} onClick={edit}>
            Mark as closed
          </button>
        </div>
      )}
      {editing && (
        <form onSubmit={save} aria-label={`Closing date of ${label}`}>
          <label>
            Last day it was open
            <input type="date" value={date} onChange={(e) => setDate(e.target.value)} disabled={busy} required />
          </label>
          <button type="submit" className="button-primary" disabled={busy || !date}>
            {busy ? 'Saving…' : 'Save closing date'}
          </button>
          <button type="button" className="button-secondary" disabled={busy} onClick={() => setEditing(false)}>
            Cancel
          </button>
          <p className="muted">
            Months after this date won’t wait for this account’s statements. Its transactions stay as they are.
          </p>
        </form>
      )}
      {error && (
        <p role="alert" className="error">
          Couldn’t save the closing date: {error}
        </p>
      )}
    </div>
  )
}

export type StatementsByAccount = Map<number, StatementListItem[] | { error: string }>

/**
 * Every statement, grouped by account, each group newest period first as the API returns it (one read per account,
 * `GET /api/accounts/{id}/statements`). A statement opens the Transactions tab filtered to it. Under each account's
 * name: its closing date, to set or clear.
 */
export default function StatementsList({
  accounts,
  statements,
  deleted,
  onDeleted,
}: {
  accounts: Account[]
  statements: StatementsByAccount | null
  deleted: string | null
  onDeleted: (text: string) => void
}) {
  return (
    <section className="card" aria-labelledby="statements-title">
      <h2 id="statements-title">Statements</h2>
      {deleted && (
        <p role="status" className="import-done">
          {deleted}
        </p>
      )}
      {statements === null && <p className="muted">Loading…</p>}
      {statements !== null && accounts.length === 0 && <p>No accounts yet: add one above, then import its statements.</p>}
      {statements !== null &&
        accounts.map((account) => {
          const list = statements.get(account.id)
          return (
            <section key={account.id} className="statement-group" aria-labelledby={`statements-${account.id}`}>
              <h3 id={`statements-${account.id}`}>
                {accountLabel(account)}
                {account.closedOn && <span className="muted"> · closed</span>}
              </h3>
              <AccountClosure
                account={account}
                latestEnd={Array.isArray(list) && list.length > 0 ? list[0].periodEnd : null}
              />
              {list === undefined && <p className="muted">Loading…</p>}
              {list !== undefined && 'error' in list && (
                <p className="error">Couldn’t load its statements: {list.error}</p>
              )}
              {Array.isArray(list) && list.length === 0 && <p className="muted">No statements yet.</p>}
              {Array.isArray(list) && list.length > 0 && (
                <ul className="statement-list">
                  {list.map((statement) => (
                    <StatementRow key={statement.id} account={account} statement={statement} onDeleted={onDeleted} />
                  ))}
                </ul>
              )}
            </section>
          )
        })}
    </section>
  )
}
