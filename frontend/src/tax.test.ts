import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from 'vitest'
import { TAX_DISCLAIMER, TAX_LABEL, TAX_TYPES, taxExportHref, taxTypeLabel } from './tax'

const SRC = dirname(fileURLToPath(import.meta.url))

test('the types and their labels are TaxType.java’s, in its order', () => {
  const java = readFileSync(
    join(SRC, '..', '..', 'backend', 'src', 'main', 'java', 'com', 'finalysis', 'tax', 'TaxType.java'),
    'utf8',
  )
  const constants = [...java.matchAll(/^\s+([A-Z_]+)\("([^"]+)"\)[,;]$/gm)].map((m) => ({ type: m[1], label: m[2] }))

  expect(constants).toHaveLength(7)
  expect(TAX_TYPES).toEqual(constants)
})

test('the label says whose judgment the mark is, and nothing reads as the app’s', () => {
  expect(TAX_LABEL).toBe('Tax deductible (marked by you)')
  for (const text of [TAX_LABEL, TAX_DISCLAIMER, ...TAX_TYPES.map((t) => t.label)]) {
    expect(text).not.toMatch(/IRS deductible|qualif(?:y|ies) as|eligible|approved/i)
  }
  expect(TAX_DISCLAIMER).toBe(
    'This is not tax software. Check IRS guidance or a tax professional about what qualifies and how long to keep records.',
  )
})

test('a type’s label, and the export’s address for a year', () => {
  expect(taxTypeLabel('TAXES_PAID')).toBe('Taxes paid')
  expect(taxTypeLabel(null)).toBe('')
  expect(taxExportHref('2025')).toBe('/api/tax/export?year=2025')
})
