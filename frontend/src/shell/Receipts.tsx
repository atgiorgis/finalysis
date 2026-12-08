import { useEffect, useId, useState, type ChangeEvent } from 'react'
import { ApiProblem, receipts as receiptsApi, type Receipt, type ReceiptKind, type Transaction } from '../api'
import { formatDate } from '../format'

const KIND_TEXT: Record<ReceiptKind, string> = { JPEG: 'JPEG image', PNG: 'PNG image', HEIC: 'HEIC image', PDF: 'PDF' }

/** What the file picker offers; the server decides the type from the file's content, whatever this says. */
const ACCEPT = 'image/jpeg,image/png,image/heic,image/heif,application/pdf,.jpg,.jpeg,.png,.heic,.pdf'

export const RECEIPTS_NOTE =
  'Receipts are kept in the vault on this computer and are never sent anywhere. Up to 10 per transaction, 10 MB each: JPEG, PNG, HEIC or PDF.'

/** The one line's count: "No receipts", "1 receipt", "3 receipts". */
export function receiptCountText(count: number): string {
  return count === 0 ? 'No receipts' : count === 1 ? '1 receipt' : `${count} receipts`
}

/** What attaching some files did: how many were stored, and each refusal in the API's own words. */
export function attachedText(stored: string[], refused: string[]): string {
  const done = stored.length === 0 ? '' : stored.length === 1 ? '1 receipt attached.' : `${stored.length} receipts attached.`
  return [done, ...refused].filter(Boolean).join(' ')
}

/**
 * A transaction's receipts (ACC-03, docs/plans/phase-10.md §20.2): attach files or a photo, see them, delete one.
 * One line, the count and Attach, until there is more to show: the list when the transaction has receipts, the
 * pickers when Attach is used (step 10-13c).
 * Any transaction can have them, marked tax deductible or not. An image is drawn in the app's own viewer; a PDF or a
 * HEIC is offered as a download, never opened as a page.
 */
export default function Receipts({ txn, onChanged }: { txn: Transaction; onChanged: () => void }) {
  const filesId = useId()
  const cameraId = useId()
  const [list, setList] = useState<Receipt[]>([])
  const [loading, setLoading] = useState(txn.receiptCount > 0)
  const [viewing, setViewing] = useState<number | null>(null)
  const [deleting, setDeleting] = useState<number | null>(null)
  const [attaching, setAttaching] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (txn.receiptCount === 0) {
      return
    }
    let live = true
    receiptsApi
      .list(txn.id)
      .then((found) => live && setList(found))
      .catch((e: Error) => live && setError(`Couldn’t load the receipts: ${e.message}`))
      .finally(() => live && setLoading(false))
    return () => {
      live = false
    }
    // Read once per transaction: afterwards the list is kept from each write's own answer.
  }, [txn.id])

  async function attach(e: ChangeEvent<HTMLInputElement>) {
    const files = Array.from(e.target.files ?? [])
    e.target.value = ''
    if (files.length === 0) {
      return
    }
    setBusy(true)
    setMessage(null)
    setError(null)
    const stored: string[] = []
    const refused: string[] = []
    for (const file of files) {
      try {
        const receipt = await receiptsApi.attach(txn.id, file)
        stored.push(receipt.name)
        setList((current) => [...current, receipt])
      } catch (problem) {
        const why = problem instanceof ApiProblem || problem instanceof Error ? problem.message : 'The upload failed.'
        refused.push(`${file.name} was not attached: ${why}`)
      }
    }
    if (refused.length > 0) {
      setError(refused.join(' '))
    }
    if (stored.length > 0) {
      setMessage(attachedText(stored, []))
      onChanged()
    }
    setBusy(false)
  }

  async function remove(receipt: Receipt) {
    setBusy(true)
    setMessage(null)
    setError(null)
    try {
      await receiptsApi.remove(txn.id, receipt.id)
      setList((current) => current.filter((r) => r.id !== receipt.id))
      setViewing((current) => (current === receipt.id ? null : current))
      setMessage(`${receipt.name} was deleted, and its file with it.`)
      onChanged()
    } catch (problem) {
      setError(`Couldn’t delete it: ${(problem as Error).message}`)
    } finally {
      setDeleting(null)
      setBusy(false)
    }
  }

  // One line until there is something to show (step 10-13c): the count and Attach. The list opens when the
  // transaction has receipts; the file and camera pickers when Attach is used.
  const count = loading ? txn.receiptCount : list.length
  return (
    <section className="receipts" aria-label="Receipts">
      <p className="receipt-line">
        <span>{receiptCountText(count)}</span>
        <button
          type="button"
          className="link-button"
          aria-expanded={attaching}
          aria-controls={`${filesId}-more`}
          onClick={() => setAttaching((open) => !open)}
        >
          {attaching ? 'Close' : 'Attach'}
        </button>
      </p>
      <div id={`${filesId}-more`} role="region" aria-label="Receipt details" aria-live="polite">
        {loading && <p className="muted">Loading…</p>}
        {list.length > 0 && (
          <ul className="receipt-list">
            {list.map((receipt) => (
              <li key={receipt.id} className="receipt">
                <div className="receipt-head">
                  <span className="receipt-name">
                    {receipt.name}
                    <span className="txn-meta muted">
                      {KIND_TEXT[receipt.kind]} · {receipt.size} · added {formatDate(receipt.createdAt.slice(0, 10), true)}
                    </span>
                  </span>
                  <span className="receipt-actions">
                    {receipt.shownInline && (
                      <button
                        type="button"
                        className="button-secondary"
                        aria-expanded={viewing === receipt.id}
                        aria-label={`${viewing === receipt.id ? 'Hide' : 'View'} ${receipt.name}`}
                        onClick={() => setViewing((current) => (current === receipt.id ? null : receipt.id))}
                      >
                        {viewing === receipt.id ? 'Hide' : 'View'}
                      </button>
                    )}
                    <a
                      className="button-secondary receipt-download"
                      href={receiptsApi.fileHref(txn.id, receipt.id)}
                      download
                      aria-label={`Download ${receipt.name}`}
                    >
                      Download
                    </a>
                    <button
                      type="button"
                      className="button-secondary"
                      disabled={busy}
                      aria-label={`Delete ${receipt.name}`}
                      onClick={() => setDeleting(receipt.id)}
                    >
                      Delete
                    </button>
                  </span>
                </div>
                {deleting === receipt.id && (
                  <div role="alertdialog" aria-label={`Delete ${receipt.name}?`} className="confirm">
                    <p>Delete this receipt? Its file is deleted from the vault and can’t be brought back.</p>
                    <div className="import-actions">
                      <button type="button" className="button-danger" disabled={busy} onClick={() => void remove(receipt)}>
                        Delete receipt
                      </button>
                      <button type="button" className="button-secondary" disabled={busy} onClick={() => setDeleting(null)}>
                        Cancel
                      </button>
                    </div>
                  </div>
                )}
                {viewing === receipt.id && (
                  <img className="receipt-image" src={receiptsApi.fileHref(txn.id, receipt.id)} alt={`Receipt: ${receipt.name}`} />
                )}
              </li>
            ))}
          </ul>
        )}
        {attaching && (
          <>
            <div className="receipt-attach">
              <label htmlFor={filesId} className={busy ? 'button-secondary receipt-pick receipt-pick-busy' : 'button-secondary receipt-pick'}>
                Attach files
              </label>
              <input id={filesId} className="visually-hidden" type="file" accept={ACCEPT} multiple disabled={busy} onChange={(e) => void attach(e)} />
              <label htmlFor={cameraId} className={busy ? 'button-secondary receipt-pick receipt-pick-busy' : 'button-secondary receipt-pick'}>
                Take a photo
              </label>
              <input
                id={cameraId}
                className="visually-hidden"
                type="file"
                accept="image/*"
                capture="environment"
                disabled={busy}
                onChange={(e) => void attach(e)}
              />
            </div>
            <p className="muted receipt-note">{RECEIPTS_NOTE}</p>
          </>
        )}
      </div>
      {busy && <p className="muted">Working…</p>}
      {message && (
        <p className="txn-action-result" role="status">
          {message}
        </p>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </section>
  )
}
