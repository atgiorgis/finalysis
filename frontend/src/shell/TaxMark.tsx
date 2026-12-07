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

/**
 * The tax-deductible mark of one transaction (ACC-02, docs/plans/phase-10.md §18.2): mark or unmark it, pick the
 * type, add a note, or do it for every transaction of its merchant, which also marks future ones. The mark is the
 * user's own judgment: the app never sets or suggests it. In a list row (`compact`) the form opens under the row; in
 * the transaction's sheet it is shown.
 */
export default function TaxMark({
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
  const transfer = txn.isTransfer || (txn.category?.kind === 'TRANSFER' && !txn.transferExcluded)
  if (transfer && !txn.taxDeductible) {
    return compact ? null : <p className="muted tax-mark">{TAX_TRANSFER_NOTE}</p>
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
