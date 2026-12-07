import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { reads, type DashboardResponse, type DashboardSlice } from '../api'
import CategoryDetails from '../components/CategoryDetails'
import WaitingForCorgi from '../components/categorize/WaitingForCorgi'
import CashFlowChart from '../components/charts/CashFlowChart'
import SpendingDonut from '../components/charts/SpendingDonut'
import DataQualityTile from '../components/DataQualityTile'
import KpiTiles, { partialNote } from '../components/KpiTiles'
import { leadSentence } from '../components/leadSentence'
import { AlertsSummary, AtAGlance, RecurringSummary } from '../components/OverviewSummaries'
import { detailParam, parseDetail, type Detail } from '../detailParam'
import { formatMonth } from '../format'
import { CheckIcon } from '../shell/icons'
import { accountsLine, useDataVersion, useMonth, useShellData } from '../shell/ShellData'

type Load = { state: 'loading' } | { state: 'error'; message: string } | { state: 'done'; dashboard: DashboardResponse }

/**
 * The Overview (UI-01, docs/plans/phase-7.md §2.2): one call, `GET /api/dashboard`, for the month the picker shows.
 * Every figure is the API's.
 */
export default function OverviewPage() {
  const { accounts } = useShellData()
  const { month, setMonth } = useMonth()
  const [params, setParams] = useSearchParams()
  const detail = parseDetail(params.get('detail'))
  const { version } = useDataVersion()
  const [load, setLoad] = useState<Load>({ state: 'loading' })
  const setDetail = (next: Detail | null) =>
    setParams((current) => {
      const updated = new URLSearchParams(current)
      if (next) {
        updated.set('detail', detailParam(next))
      } else {
        updated.delete('detail')
      }
      return updated
    })

  useEffect(() => {
    let live = true
    setLoad({ state: 'loading' })
    reads
      .dashboard(month)
      .then((dashboard) => live && setLoad({ state: 'done', dashboard }))
      .catch((e: Error) => live && setLoad({ state: 'error', message: e.message }))
    return () => {
      live = false
    }
  }, [month, version])

  return (
    <section className="page overview">
      {!(load.state === 'done' && load.dashboard.totals) && <h1>Overview</h1>}
      <WaitingForCorgi />
      {load.state === 'loading' && <p className="muted">Loading…</p>}
      {load.state === 'error' && <p className="error">Couldn’t load the overview: {load.message}</p>}
      {load.state === 'done' && (
        <OverviewBody
          dashboard={load.dashboard}
          onSelectMonth={setMonth}
          accounts={accounts}
          detail={detail}
          onDetail={setDetail}
        />
      )}
    </section>
  )
}

/** The panel a slice opens. */
function sliceDetail(slice: DashboardSlice): Detail {
  switch (slice.kind) {
    case 'CATEGORY':
      return { kind: 'category', categoryId: slice.category?.id ?? -1 }
    case 'OTHER':
      return { kind: 'other' }
    case 'UNCATEGORIZED':
      return { kind: 'uncategorized' }
  }
}

function sameDetail(a: Detail | null, b: Detail): boolean {
  return !!a && detailParam(a) === detailParam(b)
}

function OverviewBody({
  dashboard,
  onSelectMonth,
  accounts,
  detail,
  onDetail,
}: {
  dashboard: DashboardResponse
  onSelectMonth: (month: string) => void
  accounts: ReturnType<typeof useShellData>['accounts']
  detail: Detail | null
  onDetail: (detail: Detail | null) => void
}) {
  if (!dashboard.month || !dashboard.totals) {
    return (
      <p className="card">
        No statements yet. Import statements for your accounts, and the overview fills in from them.
      </p>
    )
  }
  const month = dashboard.month
  return (
    <div className="overview-grid">
      <OverviewHero dashboard={dashboard} accountCount={accounts.length} />
      <KpiTiles dashboard={dashboard} />
      <section className="card overview-cash-flow" aria-labelledby="cash-flow-title">
        <h2 id="cash-flow-title">Cash flow · 6 months</h2>
        <CashFlowChart months={dashboard.cashFlow} selected={month} onSelect={onSelectMonth} />
      </section>
      <section className="card overview-donut" aria-labelledby="donut-title">
        <h2 id="donut-title">Where it went</h2>
        {dashboard.spendingSlices.rows.length === 0 ? (
          <p>No spending this month.</p>
        ) : (
          <SpendingDonut
            spending={dashboard.spendingSlices.spending}
            slices={dashboard.spendingSlices.rows}
            selected={dashboard.spendingSlices.rows.find((s) => sameDetail(detail, sliceDetail(s))) ?? null}
            onSelect={(slice) => onDetail(sliceDetail(slice))}
          />
        )}
        <p className="muted">Choose a category, Other or Uncategorized to see its trend and transactions.</p>
      </section>
      {detail && (
        <div className="overview-details">
          <CategoryDetails dashboard={dashboard} detail={detail} onOpen={onDetail} onClose={() => onDetail(null)} />
        </div>
      )}
      <AlertsSummary dashboard={dashboard} />
      <RecurringSummary dashboard={dashboard} />
      <DataQualityTile dashboard={dashboard} accounts={accounts} />
      <AtAGlance dashboard={dashboard} onOpenIncome={() => onDetail({ kind: 'income' })} />
    </div>
  )
}

const COVERAGE_BADGE = { COMPLETE: 'Complete month', PARTIAL: 'Partial month', NONE: 'No statements' } as const

/**
 * The top of the Overview (mockup v2): the coverage badge with the account count, the month, and the lead sentence
 * from the API's figures, or on a partial month the partial-month note in its place.
 */
function OverviewHero({ dashboard, accountCount }: { dashboard: DashboardResponse; accountCount: number }) {
  const totals = dashboard.totals
  if (!totals) {
    return null
  }
  const note = partialNote(dashboard)
  const lead = note ? null : leadSentence(dashboard)
  return (
    <header className="overview-hero">
      <p className={`hero-badge hero-badge-${totals.coverage.toLowerCase()}`}>
        {totals.coverage === 'COMPLETE' && <CheckIcon />}
        {COVERAGE_BADGE[totals.coverage]} · {accountsLine(accountCount)}
      </p>
      <h1>{formatMonth(dashboard.month)}</h1>
      {note && <p className="hero-note">{note}</p>}
      {lead && (
        <p className="hero-lead">
          {lead.map((part, i) =>
            part.figure ? (
              <strong key={i} className={`lead-figure lead-figure-${part.figure}`}>
                {part.text}
              </strong>
            ) : (
              <span key={i}>{part.text}</span>
            ),
          )}
        </p>
      )}
    </header>
  )
}
