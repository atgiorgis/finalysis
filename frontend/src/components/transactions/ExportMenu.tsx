import { useEffect, useId, useRef, useState, type KeyboardEvent, type MouseEvent } from 'react'
import { reads } from '../../api'
import { TAX_DISCLAIMER, taxExportHref } from '../../tax'

const ITEMS: { format: 'csv' | 'zip'; label: (year: string) => string }[] = [
  { format: 'csv', label: (year) => `Tax-deductible transactions, ${year} (CSV)` },
  { format: 'zip', label: (year) => `Tax-deductible transactions with receipts, ${year} (ZIP)` },
]

/** Whether the year has a marked transaction: not known until the menu's read answers. */
type Marked = 'checking' | 'some' | 'none'

/**
 * The Transactions heading's Export menu (docs/plans/phase-10.md §28): the year's tax export as a CSV or as a ZIP with
 * its receipts, and under them the line that this is not tax software. A menu button: it opens on click, Enter, Space
 * or the down arrow; the arrows, Home and End move between the items; Escape closes it and returns focus to the
 * button; a click outside or Tab closes it.
 *
 * Whether the year has anything to export is asked when the menu opens, as the count of the transaction list's own
 * read (`total`), so a page that never opens the menu asks nothing. With none marked the items are disabled and say
 * so; they stay focusable, so the reason can be read with the keyboard. If the count can't be read the items stay
 * usable: the export answers for itself.
 */
export default function ExportMenu({ year }: { year: string }) {
  const [open, setOpen] = useState(false)
  const [marked, setMarked] = useState<Marked>('checking')
  const root = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  const menu = useRef<HTMLDivElement>(null)
  const menuId = useId()
  const noteId = useId()

  const items = () => [...(menu.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? [])]

  const close = (returnFocus: boolean) => {
    setOpen(false)
    if (returnFocus) {
      button.current?.focus()
    }
  }

  useEffect(() => {
    if (!open) {
      return
    }
    items()[0]?.focus()
    let live = true
    setMarked('checking')
    reads
      .transactions({ from: `${year}-01-01`, to: `${year}-12-31`, taxDeductible: true, page: 0, size: 1 })
      .then((page) => live && setMarked(page.total === 0 ? 'none' : 'some'))
      .catch(() => live && setMarked('some'))
    const outside = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) {
        setOpen(false)
      }
    }
    document.addEventListener('pointerdown', outside)
    return () => {
      live = false
      document.removeEventListener('pointerdown', outside)
    }
  }, [open, year])

  const onMenuKey = (e: KeyboardEvent) => {
    const all = items()
    const at = all.indexOf(document.activeElement as HTMLElement)
    const move = (to: number) => {
      e.preventDefault()
      all[(to + all.length) % all.length]?.focus()
    }
    switch (e.key) {
      case 'ArrowDown':
        return move(at + 1)
      case 'ArrowUp':
        return move(at - 1)
      case 'Home':
        return move(0)
      case 'End':
        return move(all.length - 1)
      case 'Escape':
        e.preventDefault()
        return close(true)
      case 'Tab':
        return close(false)
      case ' ':
        // A link answers Enter by itself; a menu item answers Space too.
        e.preventDefault()
        return all[at]?.click()
    }
  }

  const onItem = (e: MouseEvent) => {
    if (marked !== 'some') {
      e.preventDefault()
      return
    }
    // After the click has started the download: a link taken out of the page during its own click downloads nothing.
    window.setTimeout(() => close(true), 0)
  }

  return (
    <div className="export-menu" ref={root}>
      <button
        type="button"
        ref={button}
        className="button-secondary export-menu-button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? menuId : undefined}
        onClick={() => setOpen((v) => !v)}
        onKeyDown={(e) => {
          if (e.key === 'ArrowDown' && !open) {
            e.preventDefault()
            setOpen(true)
          }
        }}
      >
        Export
        <span className="export-menu-caret" aria-hidden="true" />
      </button>
      {open && (
        <div className="export-menu-pop">
          <div
            id={menuId}
            ref={menu}
            role="menu"
            aria-label="Export"
            aria-describedby={noteId}
            aria-busy={marked === 'checking'}
            onKeyDown={onMenuKey}
          >
            {ITEMS.map((item) => (
              <a
                key={item.format}
                role="menuitem"
                tabIndex={-1}
                className="export-menu-item"
                {...(marked === 'some'
                  ? { href: taxExportHref(year, item.format), download: true }
                  : { 'aria-disabled': true })}
                onClick={onItem}
              >
                <span>{item.label(year)}</span>
                {marked === 'none' && <span className="export-menu-why">No transactions marked for {year}</span>}
              </a>
            ))}
          </div>
          <p id={noteId} className="export-menu-note muted">
            {TAX_DISCLAIMER}
          </p>
        </div>
      )}
    </div>
  )
}
