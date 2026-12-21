import { describe, expect, test } from 'vitest'
import {
  formatBytes,
  formatCost,
  formatCount,
  formatDate,
  formatDateTime,
  formatMoney,
  formatMonth,
  formatPercent,
  formatPeriod,
  formatSpent,
} from './format'

const MINUS = '−'

describe('formatMoney', () => {
  test.each([
    ['-1850.00', `${MINUS}$1,850.00`],
    ['1234567.89', '$1,234,567.89'],
    ['0.00', '$0.00'],
    ['-0.05', `${MINUS}$0.05`],
    ['999.99', '$999.99'],
    ['1000.00', '$1,000.00'],
    ['0.214300', '$0.214300'],
    ['12', '$12'],
  ])('%s → %s', (value, shown) => {
    expect(formatMoney(value)).toBe(shown)
  })

  test('magnitude drops the sign', () => {
    expect(formatMoney('-3412.20', { sign: 'magnitude' })).toBe('$3,412.20')
    expect(formatMoney('3412.20', { sign: 'magnitude' })).toBe('$3,412.20')
  })

  test('change adds a plus to positive values, never to zero', () => {
    expect(formatMoney('12.30', { sign: 'change' })).toBe('+$12.30')
    expect(formatMoney('-12.30', { sign: 'change' })).toBe(`${MINUS}$12.30`)
    expect(formatMoney('0.00', { sign: 'change' })).toBe('$0.00')
  })

  test('a negative zero shows no sign', () => {
    expect(formatMoney('-0.00')).toBe('$0.00')
  })

  test('null shows a dash, and an unexpected value is shown as it came', () => {
    expect(formatMoney(null)).toBe('—')
    expect(formatMoney(undefined)).toBe('—')
    expect(formatMoney('1e3')).toBe('1e3')
    expect(formatMoney('')).toBe('')
  })
})

describe('formatPercent', () => {
  test.each([
    ['93.8', '93.8%'],
    ['-3.0', `${MINUS}3.0%`],
    ['0.0', '0.0%'],
    ['1250.5', '1,250.5%'],
  ])('%s → %s', (value, shown) => {
    expect(formatPercent(value)).toBe(shown)
  })

  test('change and null', () => {
    expect(formatPercent('12.5', { sign: 'change' })).toBe('+12.5%')
    expect(formatPercent(null)).toBe('—')
  })
})

describe('formatMonth and formatDate', () => {
  test('months', () => {
    expect(formatMonth('2026-10')).toBe('October 2026')
    expect(formatMonth('2026-01', 'short')).toBe('Jan')
    expect(formatMonth('2026-08', 'name')).toBe('August')
    expect(formatMonth('2026-13')).toBe('2026-13')
    expect(formatMonth(null)).toBe('—')
  })

  test('dates', () => {
    expect(formatDate('2026-10-04')).toBe('Oct 4')
    expect(formatDate('2026-10-14', true)).toBe('Oct 14, 2026')
    expect(formatDate('2026-00-04')).toBe('2026-00-04')
    expect(formatDate(null)).toBe('—')
  })
})

describe('formatSpent', () => {
  test('money out as its size, money in with a plus, zero and null plain', () => {
    expect(formatSpent('-74.09')).toBe('$74.09')
    expect(formatSpent('85.00')).toBe('+$85.00')
    expect(formatSpent('0.00')).toBe('$0.00')
    expect(formatSpent(null)).toBe('\u2014')
  })
})

describe('formatPeriod, formatCount and formatBytes (step 7d)', () => {
  test('a period is both dates with their years', () => {
    expect(formatPeriod('2026-05-01', '2026-05-27')).toBe('May 1, 2026 to May 27, 2026')
    expect(formatPeriod('2026-12-10', '2027-01-09')).toBe('Dec 10, 2026 to Jan 9, 2027')
  })

  test('counts and sizes are grouped by string handling, never rounded', () => {
    expect(formatCount(0)).toBe('0')
    expect(formatCount(999)).toBe('999')
    expect(formatCount(48213)).toBe('48,213')
    expect(formatCount('1234567')).toBe('1,234,567')
    expect(formatBytes(1)).toBe('1 byte')
    expect(formatBytes(0)).toBe('0 bytes')
    expect(formatBytes(10485760)).toBe('10,485,760 bytes')
  })
})

describe('formatCost (step 7e): an estimated cost to the cent, half up, on the digits', () => {
  test.each([
    ['0.029515', '$0.03'],
    ['0.214300', '$0.21'],
    ['0.215000', '$0.22'],
    ['0.214999', '$0.21'],
    ['1.00', '$1.00'],
    ['0.995000', '$1.00'],
    ['9.999999', '$10.00'],
    ['1234.565', '$1,234.57'],
    ['0.000000', '$0.00'],
    ['0', '$0.00'],
    ['0.004100', 'under $0.01'],
    ['0.005000', '$0.01'],
  ])('%s → %s', (value, shown) => {
    expect(formatCost(value)).toBe(shown)
  })

  test('null is a dash; anything else is shown as it came', () => {
    expect(formatCost(null)).toBe('—')
    expect(formatCost('-0.01')).toBe('-0.01')
    expect(formatCost('n/a')).toBe('n/a')
  })
})

describe('formatDateTime', () => {
  test('the date with its year and the time of day as sent, whatever the offset', () => {
    expect(formatDateTime('2026-12-21T09:05:31.25-05:00')).toBe('Dec 21, 2026, 09:05')
    expect(formatDateTime('2026-01-04T23:59:00Z')).toBe('Jan 4, 2026, 23:59')
  })

  test('nothing is a dash, and anything else is shown as it came', () => {
    expect(formatDateTime(null)).toBe(formatDate(null))
    expect(formatDateTime('yesterday')).toBe('yesterday')
  })
})
