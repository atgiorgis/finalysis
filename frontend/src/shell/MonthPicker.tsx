import { formatMonth } from '../format'
import { monthsBetween } from '../months'
import { useMonth, useShellData } from './ShellData'

/**
 * The month every tab shows (UI-01), year first and then month (docs/plans/phase-10.md §16.1): ten years are ten
 * entries and twelve, not one list of 120. The Year list has the years with data; the Month list has that year's
 * twelve months, where one with no statements can't be chosen and a partial one is marked, since its figures can
 * still grow. ‹ and › step through the months with data, across years.
 */
export default function MonthPicker() {
  const { months } = useShellData()
  const { month, setMonth } = useMonth()

  if (months.length === 0 || !month) {
    return null
  }
  const index = months.findIndex((m) => m.month === month)
  const previous = index > 0 ? months[index - 1] : null
  const next = index >= 0 && index < months.length - 1 ? months[index + 1] : null

  const year = month.slice(0, 4)
  const years = [...new Set(months.map((m) => m.month.slice(0, 4)))].reverse()
  const coverage = new Map(months.map((m) => [m.month, m.coverage]))

  /** The same month of the year chosen when it has statements, else that year's latest month that does. */
  const chooseYear = (chosen: string) => {
    const same = `${chosen}-${month.slice(5)}`
    const target = coverage.has(same) ? same : [...months].reverse().find((m) => m.month.startsWith(`${chosen}-`))?.month
    if (target) {
      setMonth(target)
    }
  }

  return (
    <div className="month-picker">
      <button
        type="button"
        className="icon-button"
        aria-label="Previous month"
        disabled={!previous}
        onClick={() => previous && setMonth(previous.month)}
      >
        ‹
      </button>
      <label className="month-picker-year">
        <span className="visually-hidden">Year</span>
        <select value={year} onChange={(e) => chooseYear(e.target.value)}>
          {years.map((y) => (
            <option key={y} value={y}>
              {y}
            </option>
          ))}
        </select>
      </label>
      <label>
        <span className="visually-hidden">Month</span>
        <select value={month} onChange={(e) => setMonth(e.target.value)}>
          {monthsBetween(`${year}-01`, `${year}-12`).map((m) => {
            const state = coverage.get(m)
            return (
              <option key={m} value={m} disabled={!state}>
                {formatMonth(m, 'name')}
                {!state ? ' (no statements)' : state === 'PARTIAL' ? ' (partial)' : ''}
              </option>
            )
          })}
        </select>
      </label>
      <button
        type="button"
        className="icon-button"
        aria-label="Next month"
        disabled={!next}
        onClick={() => next && setMonth(next.month)}
      >
        ›
      </button>
    </div>
  )
}
