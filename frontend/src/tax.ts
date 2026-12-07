import type { TaxType } from './api'

/**
 * The tax-deductible mark's words (docs/plans/phase-10.md §18.5). The mark is the user's own judgment, and every
 * label says so: never "IRS deductible", "qualifies" or anything that reads as the app's opinion.
 */
export const TAX_LABEL = 'Tax deductible (marked by you)'

/** Beside the export, and in the README. */
export const TAX_DISCLAIMER =
  'This is not tax software. Check IRS guidance or a tax professional about what qualifies and how long to keep records.'

/** The types, in the order every picker shows them; the labels are `TaxType.java`'s, held to it by `tax.test.ts`. */
export const TAX_TYPES: { type: TaxType; label: string }[] = [
  { type: 'CHARITABLE_DONATION', label: 'Charitable donation' },
  { type: 'MEDICAL', label: 'Medical' },
  { type: 'BUSINESS_EXPENSE', label: 'Business expense' },
  { type: 'HOME_AND_PROPERTY', label: 'Home and property' },
  { type: 'EDUCATION', label: 'Education' },
  { type: 'TAXES_PAID', label: 'Taxes paid' },
  { type: 'OTHER', label: 'Other' },
]

export const TAX_NOTE_MAX = 200

export function taxTypeLabel(type: string | null | undefined): string {
  return TAX_TYPES.find((t) => t.type === type)?.label ?? type ?? ''
}

/** The year's export (`GET /api/tax/export`), a CSV download. */
export function taxExportHref(year: string): string {
  return `/api/tax/export?year=${encodeURIComponent(year)}`
}
