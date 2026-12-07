import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { reads } from '../../api'
import { AI_NAME } from '../../corgi'
import { formatCount } from '../../format'
import { isYearMonth } from '../../months'
import { useDataVersion, useShellData } from '../../shell/ShellData'

/**
 * The Overview's notice while transactions wait for Corgi (docs/plans/phase-10.md §16.1): shown when a path is
 * selected (not Off) and the API counts transactions Corgi hasn't tried. It links to Transactions → To review, where
 * "Categorize now" is. Reading the count starts nothing: no model is called until the user starts the run. After a
 * run the count is 0, even while transactions Corgi wasn't sure of still need a category from the user.
 */
export default function WaitingForCorgi() {
  const { status } = useShellData()
  const { version } = useDataVersion()
  const [params] = useSearchParams()
  const [waiting, setWaiting] = useState<number | null>(null)
  const path = status?.ai.path
  const selected = !!path && path !== 'OFF'

  useEffect(() => {
    if (!selected) {
      setWaiting(null)
      return
    }
    let live = true
    reads
      .categorizationPending()
      .then((pending) => live && setWaiting(pending.waitingForAi))
      .catch(() => live && setWaiting(null))
    return () => {
      live = false
    }
  }, [selected, version])

  if (!selected || waiting === null || waiting === 0) {
    return null
  }
  const month = params.get('month')
  const to = `/transactions?${isYearMonth(month) ? `month=${month}&` : ''}view=review`
  return (
    <p className="corgi-waiting" role="status">
      {waiting === 1
        ? `1 transaction is waiting for ${AI_NAME} to categorize it. `
        : `${formatCount(waiting)} transactions are waiting for ${AI_NAME} to categorize them. `}
      Nothing is sent until you start it: <Link to={to}>go to Categorize now</Link>.
    </p>
  )
}
