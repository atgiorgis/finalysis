import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import {
  ApiProblem,
  imports,
  type Account,
  type AccountMatch,
  type ImportCheck,
  type ImportSummary,
  type ImportTotals,
  type UnparsedUpload,
} from '../../api'
import { formatBytes, formatPeriod } from '../../format'
import { AddAccountForm } from './AccountPicker'
import AfterBatch from './AfterBatch'
import type { PickedFile } from './fileHandles'
import { MAX_BATCH, REASON_TEXT, STATUS_TEXT, accountLabel, plural } from './importText'

/** One file of the batch; the key tells the same file chosen twice apart from two files. */
export interface BatchFile {
  key: string
  picked: PickedFile
}

export function batchKey(file: File): string {
  return `${file.name}|${file.size}|${file.lastModified}`
}

type Check =
  | { state: 'checking' }
  | { state: 'done'; value: ImportCheck }
  /** A file no import could take, or a check that could not be made. */
  | { state: 'refused'; message: string }

type Outcome =
  | { kind: 'imported'; summary: ImportSummary }
  | { kind: 'duplicate'; statementId: number | null }
  | { kind: 'held'; upload: UnparsedUpload }
  /** `mapping`: the account's CSV columns need setting up, which the single import does. */
  | { kind: 'failed'; reason: string; mapping: boolean }
  | { kind: 'alone' }

interface Row {
  accountId: number | null
  /** The user set the account: a later suggestion never replaces it. */
  chosen: boolean
  check: Check
  outcome: Outcome | null
}

type Phase = 'listing' | 'running' | 'done'

const MATCH_TEXT: Record<AccountMatch, string> = {
  CONTENT: 'Suggested from the file’s contents.',
  ONLY_ACCOUNT: 'Your only account.',
  LAST_FOUR_IN_NAME: 'Suggested from the digits in the file name.',
  EARLIER_FILE_NAME: 'Suggested from an earlier statement’s file name.',
  ACCOUNT_NAME: 'Suggested from the file name.',
}

const slugOf = (type: string | undefined) => type?.split(':').at(-1)

/** What a check found that the user should know before importing, in the page's words. */
function checkNote(check: ImportCheck): { text: string; warning: boolean } | null {
  if (check.alreadyImported) {
    return { text: 'Already imported: it will be skipped and reported as a duplicate.', warning: false }
  }
  if (check.unrecognized) {
    return { text: `${REASON_TEXT[check.unrecognized]} It will be held for review, not imported.`, warning: true }
  }
  if (!check.problem) {
    return null
  }
  switch (slugOf(check.problem.type)) {
    case 'account-mismatch':
      return { text: 'The file is for a different account than this one. Choose another account.', warning: true }
    case 'mapping-required':
      return {
        text: 'This account’s CSV columns aren’t set up yet, so this file will fail here. Import it on its own first.',
        warning: true,
      }
    case 'mapping-mismatch':
      return {
        text: 'The file’s columns don’t match this account’s CSV setup, so it will fail here. Import it on its own.',
        warning: true,
      }
    default:
      return { text: `${check.problem.title}: ${check.problem.detail}`, warning: true }
  }
}

function failure(e: unknown): Outcome {
  if (!(e instanceof ApiProblem)) {
    return { kind: 'failed', reason: `The request didn’t get through (${(e as Error).message}).`, mapping: false }
  }
  if (e.slug === 'already-imported') {
    return { kind: 'duplicate', statementId: typeof e.body.statementId === 'number' ? e.body.statementId : null }
  }
  if (e.slug === 'mapping-required') {
    return { kind: 'failed', reason: 'The account’s CSV columns aren’t set up yet.', mapping: true }
  }
  if (e.slug === 'mapping-mismatch') {
    return { kind: 'failed', reason: 'The file’s columns don’t match the account’s CSV setup.', mapping: true }
  }
  return { kind: 'failed', reason: e.title ? `${e.title}: ${e.message}` : e.message, mapping: false }
}

/**
 * Several statement files in one action (docs/plans/phase-10.md §22). The list: each file with the account the API
 * suggests, which the user can set or correct here, its period when it can be read, and what is already known about
 * it. Nothing starts until every file has an account. Then the files are imported one at a time through the single
 * import's own request, by account and period, oldest first; one file's failure doesn't stop the rest, and a file
 * already imported is a duplicate, not an error. At the end: each file's outcome, the totals as the API counts them,
 * and one question about the original files.
 *
 * The batch lives in this page only: if the page goes away part-way (closed, or the vault locks), the files already
 * imported stay, the rest never start, and choosing the same files again finishes the job.
 */
export default function BatchImport({
  files,
  accounts,
  leftOut,
  onRemove,
  onClear,
  onAccountAdded,
  onImportAlone,
  onRunning,
  onImported,
}: {
  files: BatchFile[]
  accounts: Account[]
  /** Files over the batch's limit that were not listed. */
  leftOut: number
  onRemove: (key: string) => void
  onClear: () => void
  onAccountAdded: (account: Account) => void
  /** Hands one file to the single import, where the CSV mapping step is. */
  onImportAlone: (accountId: number, picked: PickedFile) => void
  onRunning: (running: boolean) => void
  /** Imports happened: the page reads its statements and review queue again. */
  onImported: () => void
}) {
  const [rows, setRows] = useState<Record<string, Row>>({})
  const [phase, setPhase] = useState<Phase>('listing')
  const [progress, setProgress] = useState<{ done: number; total: number; name: string } | null>(null)
  const [totals, setTotals] = useState<ImportTotals | { error: string } | null>(null)
  const [adding, setAdding] = useState(false)
  /** The latest check asked for each file, so an answer that arrives late for an older question is dropped. */
  const asked = useRef<Record<string, number>>({})
  const live = useRef(true)
  useEffect(() => {
    live.current = true
    return () => {
      live.current = false
    }
  }, [])

  const update = (key: string, change: (row: Row) => Row) =>
    setRows((current) => (current[key] ? { ...current, [key]: change(current[key]) } : current))

  /** Asks the API about one file: with an account, the check of that choice; without, a suggestion. */
  function check(file: BatchFile, accountId: number | null) {
    const mine = (asked.current[file.key] ?? 0) + 1
    asked.current[file.key] = mine
    update(file.key, (row) => ({ ...row, check: { state: 'checking' } }))
    imports.check(file.picked.file, accountId ?? undefined).then(
      (value) => {
        if (asked.current[file.key] !== mine) {
          return
        }
        update(file.key, (row) => ({
          ...row,
          check: { state: 'done', value },
          accountId: row.chosen ? row.accountId : (value.accountId ?? null),
        }))
      },
      (e: Error) => {
        if (asked.current[file.key] === mine) {
          update(file.key, (row) => ({ ...row, check: { state: 'refused', message: e.message } }))
        }
      },
    )
  }

  // A file new to the list is checked once; a removed file's row goes.
  const keys = files.map((f) => f.key).join('\n')
  useEffect(() => {
    const fresh = files.filter((f) => !(f.key in rows))
    setRows((current) => {
      const next: Record<string, Row> = {}
      for (const file of files) {
        next[file.key] = current[file.key] ?? { accountId: null, chosen: false, check: { state: 'checking' }, outcome: null }
      }
      return next
    })
    fresh.forEach((file) => check(file, null))
    // The files are compared by their keys.
  }, [keys])

  // A new account may be the one a file without an account was waiting for.
  const accountIds = accounts.map((a) => a.id).join(',')
  const knownAccounts = useRef(accountIds)
  useEffect(() => {
    if (knownAccounts.current === accountIds) {
      return
    }
    knownAccounts.current = accountIds
    if (phase === 'listing') {
      files.filter((f) => rows[f.key] && rows[f.key].accountId === null && !rows[f.key].chosen).forEach((f) => check(f, null))
    }
  }, [accountIds])

  // Leaving mid-batch is warned about: the browser's own prompt on close or reload, and a question on any link of
  // the app (the router here can't block navigation; the Back button is not caught).
  useEffect(() => {
    if (phase !== 'running') {
      return
    }
    const beforeUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault()
      event.returnValue = ''
    }
    const onClick = (event: MouseEvent) => {
      const link = (event.target as Element | null)?.closest?.('a[href]')
      if (link && !window.confirm('Files are still being imported. Leave, and the rest of the batch won’t be imported?')) {
        event.preventDefault()
        event.stopPropagation()
      }
    }
    window.addEventListener('beforeunload', beforeUnload)
    document.addEventListener('click', onClick, true)
    return () => {
      window.removeEventListener('beforeunload', beforeUnload)
      document.removeEventListener('click', onClick, true)
    }
  }, [phase])

  const setAccount = (file: BatchFile, accountId: number | null) => {
    update(file.key, (row) => ({ ...row, accountId, chosen: true }))
    if (accountId !== null) {
      check(file, accountId)
    }
  }

  /** By account, in the account list's order, then by period, oldest first; a period not known last, by name. */
  function ordered(of: BatchFile[]): BatchFile[] {
    const position = (file: BatchFile) => accounts.findIndex((a) => a.id === rows[file.key]?.accountId)
    const start = (file: BatchFile) => {
      const state = rows[file.key]?.check
      return (state?.state === 'done' && state.value.periodStart) || '9999-99-99'
    }
    return [...of].sort(
      (a, b) =>
        position(a) - position(b) ||
        start(a).localeCompare(start(b)) ||
        a.picked.file.name.localeCompare(b.picked.file.name),
    )
  }

  async function run(of: BatchFile[]) {
    const queue = ordered(of).map((file) => ({ file, accountId: rows[file.key].accountId as number }))
    setPhase('running')
    setTotals(null)
    setRows((current) => {
      const next = { ...current }
      queue.forEach(({ file }) => (next[file.key] = { ...next[file.key], outcome: null }))
      return next
    })
    onRunning(true)
    const statementIds = files.flatMap((f) => {
      const outcome = rows[f.key]?.outcome
      return outcome?.kind === 'imported' ? [outcome.summary.statementId] : []
    })
    for (const [index, { file, accountId }] of queue.entries()) {
      if (!live.current) {
        return // the page went away: the files after the one in flight never start
      }
      setProgress({ done: index, total: queue.length, name: file.picked.file.name })
      let outcome: Outcome
      let locked = false
      try {
        const result = await imports.importFile(accountId, file.picked.file)
        outcome =
          result.kind === 'imported' ? { kind: 'imported', summary: result.summary } : { kind: 'held', upload: result.upload }
        if (result.kind === 'imported') {
          statementIds.push(result.summary.statementId)
        }
      } catch (e) {
        outcome = failure(e)
        locked = e instanceof ApiProblem && e.status === 423
      }
      update(file.key, (row) => ({ ...row, outcome }))
      if (locked) {
        break // the vault locked: the app shows the unlock screen, and nothing more is sent
      }
    }
    if (!live.current) {
      return
    }
    setProgress(null)
    setPhase('done')
    onRunning(false)
    onImported()
    if (statementIds.length > 0) {
      // In id order, so the same batch always asks the same question.
      imports.totals([...statementIds].sort((a, b) => a - b)).then(
        (value) => live.current && setTotals(value),
        (e: Error) => live.current && setTotals({ error: e.message }),
      )
    }
  }

  const listed = files.filter((f) => rows[f.key])
  const checking = listed.some((f) => rows[f.key].check.state === 'checking')
  const withoutAccount = listed.filter((f) => rows[f.key].accountId === null)
  const ready = listed.length > 0 && listed.length === files.length && !checking && withoutAccount.length === 0
  const failed = listed.filter((f) => rows[f.key].outcome?.kind === 'failed')
  const kept = listed.flatMap((f) => {
    const outcome = rows[f.key].outcome
    return outcome?.kind === 'imported' ? [{ statementId: outcome.summary.statementId, picked: f.picked }] : []
  })
  const count = (kind: Outcome['kind']) => listed.filter((f) => rows[f.key].outcome?.kind === kind).length

  return (
    <section className="card batch-import" aria-labelledby="batch-title">
      <h2 id="batch-title">
        {phase === 'done' ? 'Batch import: the result' : `Import ${plural(files.length, 'file')}`}
      </h2>
      {leftOut > 0 && (
        <p role="alert" className="error">
          A batch takes {MAX_BATCH} files at most: {plural(leftOut, 'file was', 'files were')} left out.
          Import them in a second batch.
        </p>
      )}
      {phase === 'listing' && (
        <p className="muted">
          Check each file’s account before importing. The files are imported one at a time, by account and period,
          oldest first.
        </p>
      )}
      <ul className="batch-list">
        {(phase === 'listing' ? listed : ordered(listed)).map((file) => {
          const row = rows[file.key]
          const name = file.picked.file.name
          const done = row.check.state === 'done' ? row.check.value : null
          const note = done ? checkNote(done) : null
          const suggested = done?.matchedBy && done.accountId === row.accountId && !row.chosen ? done.matchedBy : null
          return (
            <li key={file.key} className="batch-row" data-testid="batch-row">
              <div className="batch-file">
                <span className="import-file-name">{name}</span>
                <span className="muted"> · {formatBytes(file.picked.file.size)}</span>
              </div>
              {phase === 'listing' ? (
                <>
                  <div className="batch-account">
                    <select
                      aria-label={`Account for ${name}`}
                      value={row.accountId === null ? '' : String(row.accountId)}
                      onChange={(e) =>
                        setAccount(file, accounts.find((a) => String(a.id) === e.target.value)?.id ?? null)
                      }
                    >
                      <option value="">Choose an account</option>
                      {accounts.map((a) => (
                        <option key={a.id} value={a.id}>
                          {accountLabel(a)}
                          {a.closedOn ? ' (closed)' : ''}
                        </option>
                      ))}
                    </select>
                    <button
                      type="button"
                      className="button-secondary"
                      aria-label={`Remove ${name}`}
                      onClick={() => onRemove(file.key)}
                    >
                      Remove
                    </button>
                  </div>
                  <div className="batch-notes">
                    {row.check.state === 'checking' && <span className="muted">Reading the file…</span>}
                    {row.check.state === 'refused' && (
                      <span role="alert" className="error">
                        This file can’t be imported: {row.check.message} Remove it, or it will be reported as failed.
                      </span>
                    )}
                    {done && (
                      <span className="muted">
                        {done.periodStart && done.periodEnd
                          ? formatPeriod(done.periodStart, done.periodEnd)
                          : 'Period read at import'}
                        {suggested ? ` · ${MATCH_TEXT[suggested]}` : ''}
                        {row.accountId === null ? ' · No account could be suggested: choose one.' : ''}
                      </span>
                    )}
                    {note && <span className={note.warning ? 'error' : 'muted'}>{note.text}</span>}
                  </div>
                </>
              ) : (
                <div className="batch-notes">
                  <span className="muted">{accountLabel(accounts.find((a) => a.id === row.accountId) ?? { name: 'No account', lastFour: '' })}</span>
                  <OutcomeLine
                    outcome={row.outcome}
                    current={progress?.name === name && phase === 'running'}
                    onAlone={
                      phase === 'done' && row.accountId !== null
                        ? () => {
                            update(file.key, (r) => ({ ...r, outcome: { kind: 'alone' } }))
                            onImportAlone(row.accountId as number, file.picked)
                          }
                        : undefined
                    }
                  />
                </div>
              )}
            </li>
          )
        })}
      </ul>

      {phase === 'listing' && (
        <>
          {!adding && (
            <button type="button" className="button-secondary" onClick={() => setAdding(true)}>
              Add an account
            </button>
          )}
          {adding && (
            <AddAccountForm
              onAdded={(account) => {
                setAdding(false)
                onAccountAdded(account)
              }}
              onCancel={() => setAdding(false)}
            />
          )}
          <div className="import-actions">
            <button type="button" className="button-primary" disabled={!ready} onClick={() => void run(listed)}>
              Import {plural(files.length, 'file')}
            </button>
            <button type="button" className="button-secondary" onClick={onClear}>
              Cancel
            </button>
            {checking && <span className="muted">Reading the files…</span>}
            {!checking && withoutAccount.length > 0 && (
              <span className="muted">
                {plural(withoutAccount.length, 'file needs', 'files need')} an account before anything is imported.
              </span>
            )}
          </div>
        </>
      )}

      {phase === 'running' && progress && (
        <div className="import-progress" role="status">
          <progress aria-label="Importing the batch" value={progress.done} max={progress.total} />
          <span>
            Importing {progress.name}… {progress.done} of {progress.total} done
          </span>
        </div>
      )}

      {phase === 'done' && (
        <div className="batch-summary">
          <p role="status">
            {plural(count('imported'), 'file')} imported, {plural(count('duplicate'), 'duplicate')},{' '}
            {plural(count('held'), 'held for review', 'held for review')}, {count('failed')} failed.
          </p>
          {totals && 'error' in totals && (
            <p role="alert" className="error">
              The totals couldn’t be read: {totals.error}
            </p>
          )}
          {totals && !('error' in totals) && (
            <p data-testid="batch-totals">
              In all: {plural(totals.statements, 'statement')} with {plural(totals.transactions, 'new transaction')}
              {totals.needsReview > 0
                ? `; ${plural(totals.needsReview, 'statement needs', 'statements need')} review.`
                : '; none needs review.'}
            </p>
          )}
          <p className="muted">
            Corgi was not started. If transactions wait for categorization, the Overview says so.
          </p>
          <div className="import-actions">
            {failed.length > 0 && (
              <button type="button" className="button-secondary" onClick={() => void run(failed)}>
                Try the {plural(failed.length, 'failed file')} again
              </button>
            )}
            <a className="button-secondary" href="#statements-title">
              See the statements
            </a>
            <a className="button-secondary" href="#review">
              Open the review queue
            </a>
            <button type="button" className="button-primary" onClick={onClear}>
              Done
            </button>
          </div>
        </div>
      )}
      {phase === 'done' && kept.length > 0 && (
        <AfterBatch key={kept.map((k) => k.statementId).join(',')} files={kept} />
      )}
    </section>
  )
}

function OutcomeLine({
  outcome,
  current,
  onAlone,
}: {
  outcome: Outcome | null
  current: boolean
  onAlone?: () => void
}) {
  if (!outcome) {
    return <span className="muted">{current ? 'Importing…' : 'Waiting'}</span>
  }
  switch (outcome.kind) {
    case 'imported':
      return (
        <span>
          Imported: {plural(outcome.summary.inserted, 'transaction')}
          {outcome.summary.duplicates > 0 ? `, ${outcome.summary.duplicates} already there` : ''} ·{' '}
          {STATUS_TEXT[outcome.summary.status]} ·{' '}
          <Link to={`/transactions?statement=${outcome.summary.statementId}`}>See its transactions</Link>
        </span>
      )
    case 'duplicate':
      return (
        <span>
          Duplicate: this file was already imported; nothing was added.
          {outcome.statementId !== null && (
            <>
              {' '}
              <Link to={`/transactions?statement=${outcome.statementId}`}>See its transactions</Link>
            </>
          )}
        </span>
      )
    case 'held':
      return <span>Held for review: {REASON_TEXT[outcome.upload.reason]}</span>
    case 'alone':
      return <span className="muted">Handed to the single import, below.</span>
    case 'failed':
      return (
        <span className="error">
          Failed: {outcome.reason}
          {outcome.mapping && onAlone && (
            <>
              {' '}
              <button type="button" className="button-secondary" onClick={onAlone}>
                Import it on its own
              </button>
            </>
          )}
        </span>
      )
  }
}
