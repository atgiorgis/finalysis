import { useEffect, useId, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import {
  corrections,
  reads,
  type MerchantCategoryResult,
  type ReviewQueueResponse,
  type StatementDetail,
  type Transaction,
  type TransactionPage,
  type UncategorizedMerchantGroup,
  type UncategorizedMerchantsPage,
} from '../api'
import CategorizeNow from '../components/categorize/CategorizeNow'
import ExportMenu from '../components/transactions/ExportMenu'
import { AI_NAME } from '../corgi'
import { formatCount, formatDate, formatMoney, formatMonth, formatPeriod } from '../format'
import { monthDays } from '../months'
import { useDataVersion, useMonth, useShellData } from '../shell/ShellData'
import { CATEGORY_GROUPS } from '../shell/TxnActions'
import { PaperclipIcon, TaxIcon } from '../shell/icons'
import { taxMarkSummary } from '../shell/TaxMark'
import { useTxnSheet } from '../shell/TxnSheet'
import { TAX_LABEL, TAX_TYPES } from '../tax'

const PAGE_SIZE = 50

const REVIEW_REASONS: Record<string, string> = {
  LOW_CONFIDENCE: `${AI_NAME} wasn’t sure`,
  INVALID_ANSWER: `${AI_NAME}’s answers were invalid`,
}

/** Review kinds this page doesn't resolve: the Import tab does (UI-02, step 7d). */
const ELSEWHERE: { key: keyof ReviewQueueResponse['counts']; one: string; many: string }[] = [
  { key: 'statements', one: 'statement needs review', many: 'statements need review' },
  { key: 'unparsedUploads', one: 'upload wasn’t recognized', many: 'uploads weren’t recognized' },
  { key: 'transferCandidates', one: 'transfer match needs a decision', many: 'transfer matches need a decision' },
  { key: 'competingCandidates', one: 'transfer match competes with another', many: 'transfer matches compete' },
  { key: 'possibleMatches', one: 'possible transfer match', many: 'possible transfer matches' },
]

type Load<T> = { state: 'loading' } | { state: 'error'; message: string } | { state: 'done'; value: T }

/** Pages of a list, the first replaced when its query changes, Show more appending the next. */
function usePages(query: Record<string, string | number | boolean | undefined> | null, version: number) {
  const [pages, setPages] = useState<TransactionPage[]>([])
  const [error, setError] = useState<string | null>(null)
  const key = JSON.stringify(query)

  useEffect(() => {
    if (query === null) {
      return
    }
    let live = true
    setPages([])
    setError(null)
    reads
      .transactions({ ...query, page: 0, size: PAGE_SIZE })
      .then((page) => live && setPages([page]))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
    // The query is compared by value, through its key.
  }, [key, version])

  const more = () =>
    reads
      .transactions({ ...query, page: pages.length, size: PAGE_SIZE })
      .then((page) => setPages((current) => [...current, page]))
      .catch((e: Error) => setError(e.message))

  const items = pages.flatMap((p) => p.items)
  const total = pages[0]?.total ?? null
  return { items, total, error, more, hasMore: total !== null && items.length < total, loaded: pages.length > 0 }
}

/**
 * A marked transaction carries a small tax icon at the right end of its row and one with receipts a paperclip, each
 * with an accessible name; marking is done in the transaction's sheet (step 10-13d).
 *
 * `withYear` for a list that can span more than one year (the review list, a statement's rows); a list of one chosen
 * month leaves the year to its heading (docs/plans/phase-10.md §16.1).
 */
function TxnRows({
  items,
  showReason = false,
  withYear = false,
}: {
  items: Transaction[]
  showReason?: boolean
  withYear?: boolean
}) {
  const { open } = useTxnSheet()
  return (
    <ul className="txn-list">
      {items.map((t) => (
        <li key={t.id}>
          <button type="button" className="txn-row txn-row-wide row-button" onClick={() => open(t.id)}>
            <span className="txn-date">{formatDate(t.txnDate, withYear)}</span>
            <span className="txn-merchant">
              {t.merchant ?? t.rawDescription}
              <span className="txn-meta muted">
                {t.accountName}
                {' · '}
                {t.category ? t.category.name : 'Uncategorized'}
                {t.isTransfer && ' · transfer'}
                {showReason && t.aiReviewReason && ` · ${REVIEW_REASONS[t.aiReviewReason] ?? t.aiReviewReason}`}
                {showReason && t.transferExcluded && ' · marked not a transfer'}
              </span>
              {t.receiptLine && (
                <span className="txn-meta txn-receipt-line">
                  <span className="muted">On its receipt: </span>
                  {t.receiptLine}
                </span>
              )}
            </span>
            <span className="txn-amount">
              {formatMoney(t.amount)}
              {(t.taxDeductible || t.receiptCount > 0) && (
                <span className="txn-flags">
                  {t.taxDeductible && (
                    <span role="img" aria-label={taxMarkSummary(t) ?? 'Tax deductible'}>
                      <TaxIcon />
                    </span>
                  )}
                  {t.receiptCount > 0 && (
                    <span
                      role="img"
                      aria-label={t.receiptCount === 1 ? '1 receipt' : `${formatCount(t.receiptCount)} receipts`}
                    >
                      <PaperclipIcon />
                    </span>
                  )}
                </span>
              )}
            </span>
          </button>
        </li>
      ))}
    </ul>
  )
}

/** The longest receipt search the API takes. */
const RECEIPT_WORDS_MAX = 60

export const RECEIPT_SEARCH_NOTE =
  'Searches the text read from your receipt images on this computer. Close spellings match too, so a misread or abbreviated word can still be found; weaker matches are listed last.'

function countText(total: number | null, what: string): string {
  return total === null ? '' : total === 1 ? `1 ${what}` : `${formatCount(total)} ${what}s`
}

/** The statement a `?statement=` filter names, for its chip; null while loading or when it can't be read. */
function useStatement(id: string | null): { statement: StatementDetail | null; error: string | null } {
  const [statement, setStatement] = useState<StatementDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    setStatement(null)
    setError(null)
    if (!id) {
      return
    }
    let live = true
    reads
      .statement(id)
      .then((s) => live && setStatement(s))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
  }, [id])
  return { statement, error }
}

/**
 * All transactions of the month, or of its whole year (`?span=year`), filtered by category and account, and, in the
 * More filters panel (docs/plans/phase-10.md §28), by the tax-deductible mark (`?tax=`, §18.3), by having a receipt
 * and by a receipt's words (§26); or, with `?statement=` (the Import tab's link, step 7d), every row that statement
 * imported, whatever its month (docs/plans/phase-7.md §2.4).
 *
 * The panel is closed until asked for, except when one of its three filters is set: then it is open, on load or when
 * a link sets one, and its button carries their count, so a filter that is narrowing the list is never out of sight.
 */
function AllTransactions({ month }: { month: string }) {
  const [params, setParams] = useSearchParams()
  const { accounts, categories } = useShellData()
  const { version } = useDataVersion()
  const category = params.get('category') ?? ''
  const accountId = params.get('accountId') ?? ''
  const statementParam = params.get('statement')
  const statementId = statementParam && /^\d{1,18}$/.test(statementParam) ? statementParam : null
  const { statement, error: statementError } = useStatement(statementId)
  const tax = params.get('tax') ?? ''
  const wholeYear = params.get('span') === 'year'
  const receiptsParam = params.get('receipts')
  const receipts = receiptsParam === 'with' || receiptsParam === 'without' ? receiptsParam : ''
  const receiptWords = (params.get('receipt') ?? '').trim().slice(0, RECEIPT_WORDS_MAX)
  const [typedWords, setTypedWords] = useState(receiptWords)
  useEffect(() => setTypedWords(receiptWords), [receiptWords])
  const year = month.slice(0, 4)
  const { first, last } = monthDays(month)
  const taxType = TAX_TYPES.find((t) => t.type === tax)?.type
  const taxSet = tax === 'marked' || !!taxType
  // Words are found on receipts, so with words the receipts choice is theirs and counts once.
  const moreCount = (taxSet ? 1 : 0) + (receiptWords || receipts ? 1 : 0)
  const [moreOpen, setMoreOpen] = useState(moreCount > 0)
  useEffect(() => {
    if (moreCount > 0) {
      setMoreOpen(true)
    }
  }, [moreCount > 0])
  const moreId = useId()
  const query = {
    from: statementId ? undefined : wholeYear ? `${year}-01-01` : first,
    to: statementId ? undefined : wholeYear ? `${year}-12-31` : last,
    taxDeductible: taxSet ? true : undefined,
    taxType,
    hasReceipt: receipts === 'with' ? true : receipts === 'without' ? false : undefined,
    receiptWords: receiptWords || undefined,
    statementId: statementId ?? undefined,
    categoryId: /^\d+$/.test(category) ? category : undefined,
    uncategorized: category === 'none' ? true : undefined,
    accountId: /^\d+$/.test(accountId) ? accountId : undefined,
  }
  const list = usePages(query as Record<string, string | boolean | undefined>, version)

  const set = (name: string, value: string) =>
    setParams((current) => {
      const updated = new URLSearchParams(current)
      if (value) {
        updated.set(name, value)
      } else {
        updated.delete(name)
      }
      return updated
    })

  const clearMore = () => {
    setTypedWords('')
    setParams((current) => {
      const updated = new URLSearchParams(current)
      for (const name of ['tax', 'receipts', 'receipt']) {
        updated.delete(name)
      }
      return updated
    })
  }

  const statementAccount = statement ? accounts.find((a) => a.id === statement.accountId) : undefined

  return (
    <>
      {statementId && (
        <div className="chips" aria-label="Statement filter">
          <span className="chip chip-filter">
            {statement
              ? `Statement ${formatPeriod(statement.periodStart, statement.periodEnd)}${statementAccount ? ` · ${statementAccount.name}` : ''}`
              : statementError
                ? `Statement ${statementId}`
                : 'Statement…'}
            <button
              type="button"
              className="chip-clear"
              aria-label="Clear the statement filter"
              onClick={() => set('statement', '')}
            >
              ✕
            </button>
          </span>
        </div>
      )}
      {statementError && <p className="error">Couldn’t read the statement: {statementError}</p>}
      <div className="filters">
        <label>
          Category
          <select value={category} onChange={(e) => set('category', e.target.value)}>
            <option value="">All categories</option>
            <option value="none">Uncategorized</option>
            {categories.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Account
          <select value={accountId} onChange={(e) => set('accountId', e.target.value)}>
            <option value="">All accounts</option>
            {accounts.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </select>
        </label>
        {!statementId && (
          <label>
            Period
            <select value={wholeYear ? 'year' : ''} onChange={(e) => set('span', e.target.value)}>
              <option value="">{formatMonth(month)}</option>
              <option value="year">All of {year}</option>
            </select>
          </label>
        )}
        <button
          type="button"
          className="button-secondary more-filters-button"
          aria-expanded={moreOpen}
          aria-controls={moreOpen ? moreId : undefined}
          onClick={() => setMoreOpen((v) => !v)}
        >
          More filters{moreCount > 0 && ` · ${moreCount}`}
        </button>
      </div>
      {moreOpen && (
        <div id={moreId} className="more-filters" role="group" aria-label="More filters">
          <div className="filters">
            <label>
              {TAX_LABEL}
              <select value={tax} onChange={(e) => set('tax', e.target.value)}>
                <option value="">All transactions</option>
                <option value="marked">Marked, any type</option>
                {TAX_TYPES.map((t) => (
                  <option key={t.type} value={t.type}>
                    Marked: {t.label}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Receipts
              <select
                value={receiptWords ? 'with' : receipts}
                disabled={!!receiptWords}
                onChange={(e) => set('receipts', e.target.value)}
              >
                <option value="">With or without a receipt</option>
                <option value="with">With a receipt</option>
                <option value="without">Without a receipt</option>
              </select>
            </label>
          </div>
          <form
            className="receipt-search"
            role="search"
            aria-label="Search receipts"
            onSubmit={(e) => {
              e.preventDefault()
              setParams((current) => {
                const updated = new URLSearchParams(current)
                const words = typedWords.trim()
                if (words) {
                  updated.set('receipt', words)
                  updated.delete('receipts') // words are found on receipts: "without a receipt" can't apply
                } else {
                  updated.delete('receipt')
                }
                return updated
              })
            }}
          >
            <label>
              Receipt words
              <input
                type="search"
                value={typedWords}
                maxLength={RECEIPT_WORDS_MAX}
                placeholder="An item or a shop, as printed"
                autoComplete="off"
                spellCheck={false}
                onChange={(e) => setTypedWords(e.target.value)}
              />
            </label>
            <button type="submit" className="button-secondary">
              Search receipts
            </button>
            {receiptWords && (
              <button type="button" className="button-secondary" onClick={() => set('receipt', '')}>
                Clear words
              </button>
            )}
            <p className="muted receipt-note">{RECEIPT_SEARCH_NOTE}</p>
          </form>
          <button
            type="button"
            className="button-secondary more-filters-clear"
            disabled={moreCount === 0 && !typedWords}
            onClick={clearMore}
          >
            Clear
          </button>
        </div>
      )}
      {list.error && <p className="error">Couldn’t load the transactions: {list.error}</p>}
      {!list.error && !list.loaded && <p className="muted">Loading…</p>}
      {list.loaded && (
        <section className="card" aria-label="Transactions list">
          <p className="muted">
            {countText(list.total, 'transaction')} {statementId ? 'in this statement' : wholeYear ? `in ${year}` : `in ${formatMonth(month)}`}
            {receiptWords && ` with “${receiptWords}” on a receipt, best match first`}
          </p>
          {list.items.length === 0 ? (
            <p>{receiptWords ? 'No receipt in this period has those words. Try the whole year, or fewer words.' : 'No transactions match.'}</p>
          ) : (
            <TxnRows items={list.items} withYear={!!statementId} />
          )}
          {list.hasMore && (
            <button type="button" className="link-button" onClick={() => void list.more()}>
              Show more
            </button>
          )}
        </section>
      )}
    </>
  )
}

/** The uncategorized transactions by merchant, the first page read again after every write; Show more appends. */
function useMerchantGroups(version: number) {
  const [pages, setPages] = useState<UncategorizedMerchantsPage[]>([])
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let live = true
    setError(null)
    reads
      .uncategorizedMerchants({ page: 0, size: PAGE_SIZE })
      .then((page) => live && setPages([page]))
      .catch((e: Error) => live && setError(e.message))
    return () => {
      live = false
    }
  }, [version])

  const more = () =>
    reads
      .uncategorizedMerchants({ page: pages.length, size: PAGE_SIZE })
      .then((page) => setPages((current) => [...current, page]))
      .catch((e: Error) => setError(e.message))

  const groups = pages.flatMap((p) => p.items)
  const total = pages[0]?.total ?? null
  return {
    groups,
    total,
    transactions: pages[0]?.transactions ?? null,
    error,
    more,
    hasMore: total !== null && groups.length < total,
    loaded: pages.length > 0,
  }
}

const NO_MERCHANT = 'No merchant'

/** What assigning a category to a merchant did, from the response's counts. */
export function merchantCategoryText(result: MerchantCategoryResult, category: string): string {
  const left =
    result.left === 0
      ? ''
      : ` ${result.left === 1 ? '1 is' : `${formatCount(result.left)} are`} left: open ${result.left === 1 ? 'it' : 'them'} to set ${result.left === 1 ? 'it' : 'each one'}.`
  if (result.categorized === 0) {
    return `No ${result.merchant} transaction changed.${left}`
  }
  return `${countText(result.categorized, 'transaction')} of ${result.merchant} saved as ${category}, and future ones will follow.${left}`
}

/** A merchant's uncategorized transactions, each opening its sheet; read only when the group is opened. */
function MerchantTxns({ merchant }: { merchant: string | null }) {
  const { version } = useDataVersion()
  const list = usePages(
    merchant === null ? { uncategorized: true, noMerchant: true } : { uncategorized: true, merchant },
    version,
  )
  return (
    <div className="merchant-group-txns">
      {list.error && <p className="error">Couldn’t load them: {list.error}</p>}
      {!list.error && !list.loaded && <p className="muted">Loading…</p>}
      {list.loaded && <TxnRows items={list.items} showReason withYear />}
      {list.hasMore && (
        <button type="button" className="link-button" onClick={() => void list.more()}>
          Show more
        </button>
      )}
    </div>
  )
}

/**
 * One merchant of the review list (docs/plans/phase-10.md §16.1): its count and dates, one action that gives all of its
 * transactions a category, and its individual transactions on request. The group without a merchant has no action.
 */
function MerchantGroup({
  group,
  onAssigned,
}: {
  group: UncategorizedMerchantGroup
  onAssigned: (text: string) => void
}) {
  const { categories } = useShellData()
  const { dataChanged } = useDataVersion()
  const [shown, setShown] = useState(false)
  const [categoryId, setCategoryId] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const name = group.merchant ?? NO_MERCHANT
  const dates =
    group.firstDate === group.lastDate
      ? formatDate(group.firstDate, true)
      : `${formatDate(group.firstDate, true)} to ${formatDate(group.lastDate, true)}`

  const assign = async (e: FormEvent) => {
    e.preventDefault()
    const chosen = categories.find((c) => String(c.id) === categoryId)
    if (!chosen || group.merchant === null) {
      return
    }
    setBusy(true)
    setError(null)
    try {
      onAssigned(merchantCategoryText(await corrections.setMerchantCategory(group.merchant, chosen.id), chosen.name))
      dataChanged()
    } catch (problem) {
      setError((problem as Error).message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <li className="merchant-group">
      <div className="merchant-group-head">
        <span className="merchant-group-name">
          {name}
          <span className="txn-meta muted">
            {countText(group.count, 'transaction')} · {dates}
          </span>
        </span>
        <button
          type="button"
          className="button-secondary"
          aria-expanded={shown}
          aria-label={`${shown ? 'Hide' : 'Show'} the transactions of ${name}`}
          onClick={() => setShown((v) => !v)}
        >
          {shown ? 'Hide transactions' : 'Show transactions'}
        </button>
      </div>
      {group.merchant === null ? (
        <p className="muted">No merchant was read from these, so each one is set on its own.</p>
      ) : (
        <form className="merchant-group-assign" onSubmit={(e) => void assign(e)}>
          <label>
            <span className="visually-hidden">Category for {name}</span>
            <select value={categoryId} onChange={(e) => setCategoryId(e.target.value)} disabled={busy}>
              <option value="">Choose a category</option>
              {CATEGORY_GROUPS.map((kind) => (
                <optgroup key={kind.kind} label={kind.label}>
                  {categories
                    .filter((c) => c.kind === kind.kind)
                    .map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                </optgroup>
              ))}
            </select>
          </label>
          <button type="submit" className="button-primary" disabled={busy || !categoryId}>
            {busy ? 'Saving…' : group.count === 1 ? 'Assign' : `Assign to all ${formatCount(group.count)}`}
          </button>
        </form>
      )}
      {error && (
        <p role="alert" className="error">
          Couldn’t save it: {error}
        </p>
      )}
      {shown && <MerchantTxns merchant={group.merchant} />}
    </li>
  )
}

/**
 * What waits for you (ING-07, CAT-02, CAT-08): transactions without a category, grouped by merchant, and
 * Transfer-category ones with no match. Every month, not only the one picked.
 */
function Review({ queue }: { queue: Load<ReviewQueueResponse> }) {
  const { version } = useDataVersion()
  const { open } = useTxnSheet()
  const uncategorized = useMerchantGroups(version)
  const [assigned, setAssigned] = useState<string | null>(null)

  const suggested =
    queue.state === 'done' ? queue.value.items.filter((i) => i.kind === 'SUGGESTED_ONE_SIDED_TRANSFER') : []
  const elsewhere =
    queue.state === 'done' ? ELSEWHERE.filter((e) => queue.value.counts[e.key] > 0) : []

  return (
    <>
      <section className="card" aria-labelledby="review-uncategorized">
        <h2 id="review-uncategorized">Needs a category</h2>
        <CategorizeNow uncategorized={uncategorized.transactions} />
        {assigned && (
          <p role="status" className="import-done">
            {assigned}
          </p>
        )}
        {uncategorized.error && <p className="error">Couldn’t load them: {uncategorized.error}</p>}
        {uncategorized.loaded &&
          (uncategorized.groups.length === 0 ? (
            <p>Every transaction has a category.</p>
          ) : (
            <>
              <p className="muted">
                {countText(uncategorized.transactions, 'transaction')} from {countText(uncategorized.total, 'merchant')},
                every month. A category you assign here goes to all of a merchant’s transactions, and to future ones.
              </p>
              <ul className="merchant-groups">
                {uncategorized.groups.map((group) => (
                  <MerchantGroup key={group.merchant ?? ''} group={group} onAssigned={setAssigned} />
                ))}
              </ul>
            </>
          ))}
        {uncategorized.hasMore && (
          <button type="button" className="link-button" onClick={() => void uncategorized.more()}>
            Show more
          </button>
        )}
      </section>
      <section className="card" aria-labelledby="review-transfers">
        <h2 id="review-transfers">Transfers without a match</h2>
        {queue.state === 'error' && <p className="error">Couldn’t load the review queue: {queue.message}</p>}
        {queue.state === 'done' &&
          (suggested.length === 0 ? (
            <p>None.</p>
          ) : (
            <>
              <p className="muted">
                In a transfer category, but no matching transaction in another account. If it isn’t a transfer, mark
                it so; if it is one with an account you don’t import, it can stay.
              </p>
              <ul className="txn-list">
                {suggested.map((item) => {
                  const txn = item.txn as {
                    id: number
                    txnDate: string
                    amount: string
                    rawDescription: string
                    accountName: string
                  }
                  return (
                    <li key={item.key as string}>
                      <button type="button" className="txn-row txn-row-wide row-button" onClick={() => open(txn.id)}>
                        <span className="txn-date">{formatDate(txn.txnDate, true)}</span>
                        <span className="txn-merchant">
                          {txn.rawDescription}
                          <span className="txn-meta muted">{txn.accountName}</span>
                        </span>
                        <span className="txn-amount">{formatMoney(txn.amount)}</span>
                      </button>
                    </li>
                  )
                })}
              </ul>
            </>
          ))}
      </section>
      {elsewhere.length > 0 && queue.state === 'done' && (
        <section className="card" aria-labelledby="review-elsewhere">
          <h2 id="review-elsewhere">Also in the review queue</h2>
          <ul>
            {elsewhere.map((e) => (
              <li key={e.key}>
                {queue.value.counts[e.key] === 1 ? `1 ${e.one}` : `${queue.value.counts[e.key]} ${e.many}`}
              </li>
            ))}
          </ul>
          <p>
            <Link to="/import#review">Resolve them on the Import tab</Link>
          </p>
        </section>
      )}
    </>
  )
}

/**
 * Transactions (docs/plans/phase-7.md §2.4): every transaction of the month with filters, and the review queue's
 * transactions. A row opens its sheet, where its category and transfer state are corrected.
 */
export default function TransactionsPage() {
  const [params, setParams] = useSearchParams()
  const { month } = useMonth()
  const { version } = useDataVersion()
  const view = params.get('view') === 'review' ? 'review' : 'all'
  const [queue, setQueue] = useState<Load<ReviewQueueResponse>>({ state: 'loading' })

  useEffect(() => {
    let live = true
    reads
      .reviewQueue()
      .then((value) => live && setQueue({ state: 'done', value }))
      .catch((e: Error) => live && setQueue({ state: 'error', message: e.message }))
    return () => {
      live = false
    }
  }, [version])

  const show = (next: 'all' | 'review') =>
    setParams((current) => {
      const updated = new URLSearchParams(current)
      if (next === 'review') {
        updated.set('view', 'review')
      } else {
        updated.delete('view')
      }
      return updated
    })

  return (
    <section className="page">
      <div className="page-head">
        <h1>Transactions</h1>
        {view === 'all' && month && <ExportMenu year={month.slice(0, 4)} />}
      </div>
      <div className="segmented" role="group" aria-label="Show">
        <button type="button" aria-pressed={view === 'all'} onClick={() => show('all')}>
          All
        </button>
        <button type="button" aria-pressed={view === 'review'} onClick={() => show('review')}>
          To review
        </button>
      </div>
      {view === 'all' && month && <AllTransactions month={month} />}
      {view === 'all' && !month && <p className="card">No statements yet.</p>}
      {view === 'review' && <Review queue={queue} />}
    </section>
  )
}
