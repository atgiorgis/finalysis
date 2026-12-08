import { useId, useState, type FormEvent } from 'react'
import {
  ApiProblem,
  taxMarks,
  type MerchantTaxMarkResult,
  type MerchantTaxUnmarkResult,
  type TaxType,
  type Transaction,
} from '../api'
import { formatCount } from '../format'
import { TAX_LABEL, TAX_NOTE_MAX, TAX_TRANSFER_NOTE, TAX_TYPES, taxTypeLabel } from '../tax'

function transactions(n: number, merchant: string): string {
  return n === 1 ? `1 ${merchant} transaction` : `${formatCount(n)} ${merchant} transactions`
}

/** What marking a merchant did, from the response's counts. */
export function merchantMarkText(result: MerchantTaxMarkResult): string {
  const kept =
    result.keptYours === 0
      ? ''
      : ` ${result.keptYours === 1 ? '1 you set yourself was' : `${formatCount(result.keptYours)} you set yourself were`} left as you set ${result.keptYours === 1 ? 'it' : 'them'}.`
  const transfers =
    result.transfersSkipped === 0
      ? ''
      : ` ${result.transfersSkipped === 1 ? '1 transfer between your own accounts was' : `${formatCount(result.transfersSkipped)} transfers between your own accounts were`} not marked.`
  return `${transactions(result.marked, result.merchant)} marked tax deductible: ${taxTypeLabel(result.taxType)}. Future ones will be marked too.${kept}${transfers}`
}

/** What removing a merchant's mark did. */
export function merchantUnmarkText(result: MerchantTaxUnmarkResult): string {
  if (!result.ruleRemoved) {
    return `${result.merchant} had no mark for all of its transactions.`
  }
  const kept =
    result.keptYours === 0
      ? ''
      : ` ${result.keptYours === 1 ? '1 you marked yourself keeps its mark' : `${formatCount(result.keptYours)} you marked yourself keep theirs`}.`
  return `The mark was removed from ${transactions(result.unmarked, result.merchant)}, and future ones won’t be marked.${kept}`
}

/** A transaction's mark in a few words, for a row: "Tax deductible: Medical", or nothing while unmarked. */
export function taxMarkSummary(txn: Pick<Transaction, 'taxDeductible' | 'taxType'>): string | null {
  return txn.taxDeductible ? `Tax deductible: ${taxTypeLabel(txn.taxType)}` : null
}

/** Whether the transaction is a transfer between the user's own accounts, which can't be marked. */
function isTransfer(txn: Transaction): boolean {
  return txn.isTransfer || (txn.category?.kind === 'TRANSFER' && !txn.transferExcluded)
}

/**
 * The tax-deductible mark of one transaction (ACC-02, docs/plans/phase-10.md §18.2): mark or unmark it, pick the
 * type, add a note, or do it for every transaction of its merchant, which also marks future ones. The mark is the
 * user's own judgment: the app never sets or suggests it. Under a list row (`compact`) it is a small button that
 * opens the form; in the transaction's sheet it is one line, No or Yes, that opens only what the choice needs
 * (step 10-13c).
 */
export default function TaxMark(props: {
  txn: Transaction
  /** After a write: the transaction as it now is, when the response has it. */
  onChanged: (txn?: Transaction) => void
  compact?: boolean
}) {
  return props.compact ? <RowTaxMark {...props} /> : <DetailTaxMark txn={props.txn} onChanged={props.onChanged} />
}

/** The mark in a few words for the sheet's one line: the type, and the note when there is one. */
export function taxMarkDetail(txn: Pick<Transaction, 'taxType' | 'taxNote'>): string {
  return txn.taxNote ? `${taxTypeLabel(txn.taxType)} · ${txn.taxNote}` : taxTypeLabel(txn.taxType)
}

/**
 * The sheet's tax section (docs/plans/phase-10.md §18, step 10-13c): one line with a radio pair. An unmarked
 * transaction shows No and nothing else; Yes opens the type, the note and Save, and nothing is saved before Save,
 * since a mark needs a type. A marked one shows Yes with its type and note in a line and an Edit control. No on a
 * marked transaction removes the mark, after asking when a note would be lost. A transfer shows the line disabled,
 * with the reason. What opens under the line is a live region, so a screen reader hears it appear.
 */
function DetailTaxMark({ txn, onChanged }: { txn: Transaction; onChanged: (txn?: Transaction) => void }) {
  const id = useId()
  const [opening, setOpening] = useState(false)
  const [editing, setEditing] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const [type, setType] = useState<string>(txn.taxType ?? '')
  const [note, setNote] = useState(txn.taxNote ?? '')
  const [forMerchant, setForMerchant] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const merchant = txn.merchant
  const marked = txn.taxDeductible
  const transfer = isTransfer(txn) && !marked
  const yes = marked || opening
  const fields = opening || (marked && editing)

  async function run(action: () => Promise<{ text: string; txn?: Transaction }>) {
    setBusy(true)
    setError(null)
    setMessage(null)
    try {
      const result = await action()
      setMessage(result.text)
      setOpening(false)
      setEditing(false)
      setConfirming(false)
      setForMerchant(false)
      onChanged(result.txn)
    } catch (e) {
      setError(e instanceof ApiProblem || e instanceof Error ? e.message : 'The request failed.')
    } finally {
      setBusy(false)
    }
  }

  const unmark = () =>
    void run(async () => {
      const updated = await taxMarks.unmark(txn.id)
      setType('')
      setNote('')
      return { text: 'The mark was removed.', txn: updated }
    })

  const chooseYes = () => {
    if (!marked) {
      setMessage(null)
      setError(null)
      setOpening(true)
    }
  }

  const chooseNo = () => {
    if (!marked) {
      setOpening(false)
    } else if (txn.taxNote) {
      setEditing(false)
      setConfirming(true) // the note goes with the mark: asked first
    } else {
      unmark()
    }
  }

  const edit = () => {
    setType(txn.taxType ?? '')
    setNote(txn.taxNote ?? '')
    setForMerchant(false)
    setConfirming(false)
    setEditing((open) => !open)
  }

  const save = (e: FormEvent) => {
    e.preventDefault()
    const chosen = TAX_TYPES.find((t) => t.type === type)
    if (!chosen) {
      return
    }
    const taxType: TaxType = chosen.type
    void run(async () => {
      if (forMerchant && merchant) {
        return { text: merchantMarkText(await taxMarks.markMerchant(merchant, taxType, note)) }
      }
      const updated = await taxMarks.mark(txn.id, taxType, note)
      return { text: `Marked tax deductible: ${chosen.label}.`, txn: updated }
    })
  }

  const unchanged = marked && type === txn.taxType && note === (txn.taxNote ?? '') && !forMerchant

  return (
    <div className="tax-mark tax-mark-detail">
      <fieldset className="tax-choice" disabled={busy || transfer}>
        <legend>{TAX_LABEL}</legend>
        <label>
          <input type="radio" name={`${id}-tax`} checked={!yes} onChange={chooseNo} />
          No
        </label>
        <label>
          <input type="radio" name={`${id}-tax`} checked={yes} onChange={chooseYes} aria-controls={`${id}-more`} />
          Yes
        </label>
        {marked && (
          <span className="tax-summary">
            {taxMarkDetail(txn)}
            <button
              type="button"
              className="link-button"
              aria-expanded={fields}
              aria-controls={`${id}-more`}
              onClick={edit}
            >
              {fields ? 'Close' : 'Edit'}
            </button>
          </span>
        )}
      </fieldset>
      {transfer && <p className="muted">{TAX_TRANSFER_NOTE}</p>}
      <div id={`${id}-more`} role="region" aria-label="Tax deductible details" aria-live="polite">
        {confirming && (
          <div role="alertdialog" aria-label="Remove the mark and its note?" className="confirm">
            <p>Remove the mark? Its note, “{txn.taxNote}”, is deleted with it.</p>
            <div className="import-actions">
              <button type="button" className="button-danger" disabled={busy} onClick={unmark}>
                Remove the mark
              </button>
              <button type="button" className="button-secondary" disabled={busy} onClick={() => setConfirming(false)}>
                Keep it
              </button>
            </div>
          </div>
        )}
        {fields && (
          <form className="tax-mark-form" onSubmit={save} aria-label={`${TAX_LABEL}: ${txn.merchant ?? txn.rawDescription}`}>
            <label>
              Type
              <select value={type} onChange={(e) => setType(e.target.value)} disabled={busy}>
                <option value="">Choose a type</option>
                {TAX_TYPES.map((t) => (
                  <option key={t.type} value={t.type}>
                    {t.label}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Note (optional)
              <input
                type="text"
                value={note}
                maxLength={TAX_NOTE_MAX}
                onChange={(e) => setNote(e.target.value)}
                disabled={busy}
              />
            </label>
            {merchant && (
              <label className="checkbox">
                <input
                  type="checkbox"
                  checked={forMerchant}
                  onChange={(e) => setForMerchant(e.target.checked)}
                  disabled={busy}
                />
                Mark all from {merchant}, and future ones
              </label>
            )}
            <div className="txn-action-buttons">
              <button type="submit" className="button-primary" disabled={busy || !type || unchanged}>
                {marked && !forMerchant ? 'Save mark' : 'Save'}
              </button>
              {txn.taxSource === 'RULE' && merchant && (
                <button
                  type="button"
                  className="button-secondary"
                  disabled={busy}
                  onClick={() =>
                    void run(async () => ({ text: merchantUnmarkText(await taxMarks.unmarkMerchant(merchant)) }))
                  }
                >
                  Remove the mark from all of {merchant}
                </button>
              )}
            </div>
            {!marked && <p className="muted">Nothing is saved until you choose a type and press Save.</p>}
          </form>
        )}
      </div>
      {busy && <p className="muted">Saving…</p>}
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
    </div>
  )
}

/**
 * The control under a transaction row (step 10-13a, left as it was): a small button, "Tax" or the mark, that opens
 * the whole form under the row.
 */
function RowTaxMark({
  txn,
  onChanged,
  compact = false,
}: {
  txn: Transaction
  /** After a write: the transaction as it now is, when the response has it. */
  onChanged: (txn?: Transaction) => void
  compact?: boolean
}) {
  const formId = useId()
  const [open, setOpen] = useState(!compact)
  const [type, setType] = useState<string>(txn.taxType ?? '')
  const [note, setNote] = useState(txn.taxNote ?? '')
  const [forMerchant, setForMerchant] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const merchant = txn.merchant
  const name = txn.merchant ?? txn.rawDescription

  async function run(action: () => Promise<{ text: string; txn?: Transaction }>) {
    setBusy(true)
    setError(null)
    setMessage(null)
    try {
      const result = await action()
      setMessage(result.text)
      onChanged(result.txn)
    } catch (e) {
      setError(e instanceof ApiProblem || e instanceof Error ? e.message : 'The request failed.')
    } finally {
      setBusy(false)
    }
  }

  const save = (e: FormEvent) => {
    e.preventDefault()
    const chosen = TAX_TYPES.find((t) => t.type === type)
    if (!chosen) {
      return
    }
    const taxType: TaxType = chosen.type
    void run(async () => {
      if (forMerchant && merchant) {
        return { text: merchantMarkText(await taxMarks.markMerchant(merchant, taxType, note)) }
      }
      const updated = await taxMarks.mark(txn.id, taxType, note)
      return { text: `Marked tax deductible: ${chosen.label}.`, txn: updated }
    })
  }

  // A transfer between your own accounts is not spending, so it can't be marked (the API refuses it too); a mark
  // already on one can still be removed.
  if (isTransfer(txn) && !txn.taxDeductible) {
    return null
  }

  const unchanged = txn.taxDeductible && type === txn.taxType && note === (txn.taxNote ?? '') && !forMerchant

  return (
    <div className={compact ? 'tax-mark tax-mark-compact' : 'tax-mark'}>
      {compact && (
        <button
          type="button"
          className={txn.taxDeductible ? 'tax-mark-toggle tax-mark-on' : 'tax-mark-toggle'}
          aria-expanded={open}
          aria-controls={formId}
          aria-label={`${taxMarkSummary(txn) ?? 'Not marked tax deductible'}: ${name}, ${open ? 'close' : 'change'}`}
          onClick={() => setOpen((v) => !v)}
        >
          {taxMarkSummary(txn) ?? 'Tax'}
        </button>
      )}
      {open && (
        <form id={formId} className="tax-mark-form" onSubmit={save} aria-label={`${TAX_LABEL}: ${name}`}>
          <label>
            {TAX_LABEL}
            <select value={type} onChange={(e) => setType(e.target.value)} disabled={busy}>
              <option value="">Choose a type</option>
              {TAX_TYPES.map((t) => (
                <option key={t.type} value={t.type}>
                  {t.label}
                </option>
              ))}
            </select>
          </label>
          <label>
            Note (optional)
            <input
              type="text"
              value={note}
              maxLength={TAX_NOTE_MAX}
              onChange={(e) => setNote(e.target.value)}
              disabled={busy}
            />
          </label>
          {merchant && (
            <label className="checkbox">
              <input
                type="checkbox"
                checked={forMerchant}
                onChange={(e) => setForMerchant(e.target.checked)}
                disabled={busy}
              />
              Mark all from {merchant}, and future ones
            </label>
          )}
          <div className="txn-action-buttons">
            <button type="submit" className="button-primary" disabled={busy || !type || unchanged}>
              {txn.taxDeductible && !forMerchant ? 'Save mark' : 'Mark tax deductible'}
            </button>
            {txn.taxDeductible && (
              <button
                type="button"
                className="button-secondary"
                disabled={busy}
                onClick={() =>
                  void run(async () => ({ text: 'The mark was removed.', txn: await taxMarks.unmark(txn.id) }))
                }
              >
                Remove the mark
              </button>
            )}
            {txn.taxSource === 'RULE' && merchant && (
              <button
                type="button"
                className="button-secondary"
                disabled={busy}
                onClick={() =>
                  void run(async () => ({ text: merchantUnmarkText(await taxMarks.unmarkMerchant(merchant)) }))
                }
              >
                Remove the mark from all of {merchant}
              </button>
            )}
          </div>
          {busy && <p className="muted">Saving…</p>}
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
        </form>
      )}
    </div>
  )
}
