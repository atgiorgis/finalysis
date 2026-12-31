import { expect, test, type Page } from '@playwright/test'
import {
  fixtures,
  mcpCallsFixture,
  mcpOnFixture,
  mcpRefusalsFixture,
  mcpSummaryFixture,
  merchantGroupsFixture,
  receiptListFixture,
  receiptTextFixture,
  usageFixture,
} from '../src/test/fixtures'
import { mockApi, withStatus } from './mockApi'
import { conversation } from '../src/test/chatFixtures'
import { NAME_REST, PRODUCT_NAME, SHORT_NAME } from '../src/brand'

/**
 * UI-07 (docs/plans/phase-7.md §7): every screen fits a 375 px phone with no horizontal scroll and its touch targets are
 * at least 44 px tall. Since step 7c one top bar and a slide-in menu serve every width: the menu button shows, the tabs
 * don't until it is opened.
 */

const MIN_TARGET = 44
const GROCERIES = fixtures.detailsCategory.category?.id
const CLOUD = {
  ...fixtures.statusOff,
  ai: { path: 'CLOUD', provider: 'bedrock', models: { main: 'm', categorization: 'c', embedding: 'e' } },
}

const MCP_LOG = {
  '/api/mcp/status': mcpOnFixture,
  '/api/mcp/calls': mcpCallsFixture,
  '/api/mcp/calls/summary': mcpSummaryFixture,
  '/api/mcp/refusals': mcpRefusalsFixture,
  '/api/mcp/refusals/seen': withStatus(204, null),
}

/** A transaction with a receipt in every text state (step 10-19). The reading one stays reading: the list is fixed. */
const RECEIPTS = {
  [`/api/transactions/${fixtures.transactionDetail.id}`]: { ...fixtures.transactionDetail, receiptCount: receiptListFixture.length },
  [`/api/transactions/${fixtures.transactionDetail.id}/receipts`]: receiptListFixture,
  [`/api/transactions/${fixtures.transactionDetail.id}/receipts/41/text`]: receiptTextFixture,
}

/** A receipt search's rows (step 10-20): a matching line under each merchant, one of them long and unbroken. */
const RECEIPT_SEARCH = {
  '/api/transactions': {
    ...fixtures.transactionsPage,
    items: fixtures.transactionsPage.items.slice(0, 6).map((t, i) => ({
      ...t,
      receiptCount: 1,
      receiptLine: i === 1 ? `ITEM-CODE-${'0000000000'.repeat(9)}` : 'BOSCH DISHWASHER 24IN STAINLESS STEEL 649.00',
    })),
    total: 6,
  },
}

/** Every screen, with the state that makes it widest: open panels, a sheet, long text. */
const SCREENS: { name: string; path: string; ready: string; overrides?: Record<string, unknown> }[] = [
  { name: 'overview', path: '/overview?month=2026-09', ready: 'Where it went' },
  {
    name: 'overview, cloud banner',
    path: '/overview?month=2026-09',
    ready: 'Where it went',
    overrides: { '/api/status': CLOUD },
  },
  { name: 'overview, partial month', path: '/overview?month=2026-10', ready: 'Data quality' },
  { name: 'details panel', path: `/overview?month=2026-09&detail=cat:${GROCERIES}`, ready: '6-month trend' },
  { name: 'details: other', path: '/overview?month=2026-09&detail=other', ready: 'each category opens its own panel' },
  { name: 'details: income', path: '/overview?month=2026-09&detail=income', ready: '6-month trend' },
  { name: 'transaction sheet', path: `/overview?month=2026-09&txn=${fixtures.transactionDetail.id}`, ready: 'Statement line' },
  {
    name: 'transactions: a receipt search with its matching lines',
    path: '/transactions?month=2026-09&receipt=dishwsr&tax=marked&span=year',
    ready: 'On its receipt:',
    overrides: RECEIPT_SEARCH,
  },
  {
    name: 'transaction sheet: receipts and their text states',
    path: `/overview?month=2026-09&txn=${fixtures.transactionDetail.id}`,
    ready: 'Couldn’t read its text. Reading took too long and was stopped.',
    overrides: RECEIPTS,
  },
  { name: 'transactions', path: '/transactions?month=2026-09', ready: 'transactions in September 2026' },
  { name: 'to review', path: '/transactions?view=review', ready: 'Transfers without a match' },
  { name: 'alerts', path: '/alerts?month=2026-09', ready: 'Why this alert' },
  { name: 'recurring', path: '/recurring', ready: 'See its charges' },
  { name: 'drill', path: '/drill?month=2026-09&bucket=EXPENSE&categoryId=2&label=Groceries&expect=-477.94', ready: 'add up to' },
  { name: 'chat list', path: '/chat', ready: 'New conversation' },
  { name: 'chat conversation', path: '/chat/7', ready: 'You spent $477.94' },
  { name: 'goals', path: '/goals', ready: 'No goals yet' },
  {
    name: 'import: statements and a candidate group',
    path: '/import?account=1',
    ready: 'Which transactions are one transfer?',
    overrides: { '/api/review-queue': fixtures.reviewQueueCandidates },
  },
  {
    name: 'import: a competing candidate',
    path: '/import',
    ready: 'An automatic link with a rival',
    overrides: { '/api/review-queue': fixtures.reviewQueueCompeting },
  },
  {
    name: 'import: a possible match',
    path: '/import',
    ready: 'One-sided transfers that may be one',
    overrides: { '/api/review-queue': fixtures.reviewQueuePossibleMatch },
  },
  {
    name: 'transactions: one statement',
    path: `/transactions?month=2026-09&statement=${fixtures.statementDetail.id}`,
    ready: 'in this statement',
    overrides: { '/api/transactions': fixtures.transactionsStatement },
  },
  { name: 'settings', path: '/settings', ready: 'Chat costs' },
  // Phase 10 step 10-18: the access log's two views, with a long client name and arguments cut at 4,000 characters.
  { name: 'outside clients: calls', path: '/settings/outside-clients', ready: '124 calls, newest first', overrides: MCP_LOG },
  {
    name: 'outside clients: refused requests',
    path: '/settings/outside-clients?view=refused',
    ready: 'Addressed to another host name',
    overrides: MCP_LOG,
  },
  {
    name: 'outside clients: on the phone listener',
    path: '/settings/outside-clients',
    ready: 'Available only on this computer',
    overrides: { '/api/mcp/status': withStatus(403, { type: 'urn:finalysis:problem:local-only', status: 403 }) },
  },
]

/** Interactive elements under 44 px tall that aren't inline links in running text (WCAG 2.5.8's inline exception). */
async function smallTargets(page: Page): Promise<string[]> {
  return page.evaluate((min) => {
    const out: string[] = []
    for (const control of document.querySelectorAll<HTMLElement>('a[href], button, select, input, textarea, [role="button"]')) {
      // A visually hidden input (the Import tab's file input) is reached through its label: measure the label. So is a
      // radio (Settings → Corgi's path cards): its label is the target, the whole row.
      const hiddenInput = control.tagName === 'INPUT' && control.getBoundingClientRect().width <= 1
      const radio = control.tagName === 'INPUT' && (control as HTMLInputElement).type === 'radio'
      const el = hiddenInput || radio ? (control as HTMLInputElement).labels?.[0] ?? control : control
      const box = el.getBoundingClientRect()
      const style = getComputedStyle(el)
      if (box.width === 0 || box.height === 0 || style.visibility === 'hidden') {
        continue
      }
      const inline = style.display === 'inline' && el.tagName === 'A'
      const checkbox = el.tagName === 'INPUT' && (el as HTMLInputElement).type === 'checkbox'
      if (inline || checkbox) {
        continue
      }
      if (box.height < min - 0.5) {
        const label = (el.getAttribute('aria-label') ?? el.textContent ?? el.tagName).trim().slice(0, 40)
        out.push(`${el.tagName.toLowerCase()} "${label}" ${Math.round(box.height)}px`)
      }
    }
    return out
  }, MIN_TARGET)
}

for (const screen of SCREENS) {
  test(`${screen.name} fits`, async ({ page }, info) => {
    await mockApi(page, screen.overrides)
    await page.goto(screen.path)
    const ready = screen.ready.startsWith('h1:')
      ? page.getByRole('heading', { level: 1, name: screen.ready.slice(3) })
      : page.getByText(screen.ready, { exact: false }).first()
    await expect(ready).toBeVisible()

    const { scrollWidth, innerWidth } = await page.evaluate(() => ({
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
    }))
    expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)

    const phone = info.project.name === 'phone'
    await expect(page.getByRole('button', { name: 'Open menu' })).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Main' })).toHaveCount(0)

    if (phone) {
      expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
    }
  })
}

test('the touch-target check finds a small button and skips inline links', async ({ page }, info) => {
  test.skip(info.project.name !== 'phone', 'phone only')
  await mockApi(page)
  await page.goto('/settings')
  await expect(page.getByText('Chat costs')).toBeVisible()
  expect(await smallTargets(page)).toEqual([])
  await page.evaluate(() => {
    const small = document.createElement('button')
    small.textContent = 'tiny'
    small.style.height = '20px'
    const inline = document.createElement('a')
    inline.href = '/x'
    inline.textContent = 'inline'
    const p = document.createElement('p')
    p.append('text with an ', inline, ' link')
    // A visually hidden file input is measured by its label.
    const input = document.createElement('input')
    input.type = 'file'
    input.id = 'tiny-file'
    input.className = 'visually-hidden'
    const label = document.createElement('label')
    label.htmlFor = 'tiny-file'
    label.textContent = 'tiny label'
    label.style.display = 'inline-block'
    label.style.height = '20px'
    document.querySelector('main')?.append(small, p, label, input)
  })
  expect(await smallTargets(page)).toEqual(['button "tiny" 20px', 'label "tiny label" 20px'])
})

async function noHorizontalScroll(page: Page) {
  const { scrollWidth, innerWidth } = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }))
  expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)
}

for (const theme of ['dark', 'light'] as const) {
  test(`the open menu fits, its targets are 44 px, and a tab is reachable (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page)
    await page.goto('/overview?month=2026-09')
    await expect(page.getByText('Where it went')).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)

    await page.getByRole('button', { name: 'Open menu' }).click()
    const menu = page.getByRole('dialog', { name: 'Menu' })
    await expect(menu).toBeVisible()
    await expect(menu.getByRole('link', { name: 'Overview' })).toBeFocused()
    // Measured once the slide-in has finished.
    await expect.poll(async () => (await menu.boundingBox())!.x).toBe(0)
    const box = (await menu.boundingBox())!
    expect(box.x + box.width).toBeLessThanOrEqual(page.viewportSize()!.width)
    await noHorizontalScroll(page)
    if (info.project.name === 'phone') {
      expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
    }

    await menu.getByRole('link', { name: 'Recurring' }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'Recurring charges' })).toBeVisible()
    await expect(menu).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Open menu' })).toBeFocused()
    await noHorizontalScroll(page)
  })
}

test('Escape closes the menu and focus returns to the menu button', async ({ page }) => {
  await mockApi(page)
  await page.goto('/settings')
  await expect(page.getByText('Chat costs')).toBeVisible()
  await page.getByRole('button', { name: 'Open menu' }).click()
  await expect(page.getByRole('dialog', { name: 'Menu' })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog', { name: 'Menu' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Open menu' })).toBeFocused()
})

test('the light theme fits too: the Overview at its widest', async ({ page }, info) => {
  await page.addInitScript(() => localStorage.setItem('finalysis.theme', 'light'))
  await mockApi(page, { '/api/status': CLOUD })
  await page.goto(`/overview?month=2026-09&detail=cat:${GROCERIES}`)
  await expect(page.getByText('6-month trend').first()).toBeVisible()
  await noHorizontalScroll(page)
  if (info.project.name === 'phone') {
    expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
  }
})

test('the transaction sheet is a bottom sheet on a phone, a side panel on desktop', async ({ page }, info) => {
  await mockApi(page)
  await page.goto(`/overview?month=2026-09&txn=${fixtures.transactionDetail.id}`)
  const sheet = page.getByRole('dialog')
  await expect(sheet).toBeVisible()
  const box = (await sheet.boundingBox())!
  const viewport = page.viewportSize()!
  if (info.project.name === 'phone') {
    expect(box.width).toBeCloseTo(viewport.width, 0)
    expect(box.y + box.height).toBeCloseTo(viewport.height, 0)
  } else {
    expect(box.width).toBeLessThanOrEqual(420)
    expect(box.x + box.width).toBeCloseTo(viewport.width, 0)
  }
})


/**
 * The sheet's tax row (step 10-13d): the label and the switch on one line, the switch at the right end, for an
 * unmarked transaction and for a marked one with its summary under the row. The owner's screenshot had the second
 * of two radios wrapped under the first.
 */
test('a receipt’s text opens inside the sheet: long lines wrap, and its controls are big enough on a phone', async ({ page }, info) => {
  const long = { ...receiptTextFixture, text: `${receiptTextFixture.text}\n${'ITEM-CODE-0000000000'.repeat(12)}` }
  await mockApi(page, { ...RECEIPTS, [`/api/transactions/${fixtures.transactionDetail.id}/receipts/41/text`]: long })
  await page.goto(`/overview?month=2026-09&txn=${fixtures.transactionDetail.id}`)
  const sheet = page.getByRole('dialog')
  await sheet.getByRole('button', { name: 'Show the text of IMG_4471.jpg' }).click()
  const block = sheet.getByRole('region', { name: 'Text of IMG_4471.jpg' })
  await expect(block.getByText('CORNER MARKET 0412')).toBeVisible()
  await expect(block.getByRole('button', { name: 'Copy the text of IMG_4471.jpg' })).toBeVisible()

  const { scrollWidth, innerWidth } = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }))
  expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)
  const pre = await block.locator('pre').boundingBox()
  const panel = await sheet.boundingBox()
  expect(pre!.x + pre!.width, 'the text stays inside the sheet').toBeLessThanOrEqual(panel!.x + panel!.width + 0.5)
  if (info.project.name === 'phone') {
    expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
  }
})

test('the tax row is a single line with the switch at its right end', async ({ page }) => {
  const marked = { ...fixtures.transactionDetail, taxDeductible: true, taxType: 'MEDICAL', taxNote: 'copay', taxSource: 'USER' }
  for (const txn of [fixtures.transactionDetail, marked]) {
    await mockApi(page, { [`/api/transactions/${txn.id}`]: txn })
    await page.goto(`/overview?month=2026-09&txn=${txn.id}`)
    const sheet = page.getByRole('dialog')
    const toggle = sheet.getByRole('switch', { name: 'Tax deductible (marked by you)' })
    await expect(toggle).toBeVisible()
    await toggle.scrollIntoViewIfNeeded()
    const label = (await sheet.getByText('Tax deductible (marked by you)', { exact: true }).boundingBox())!
    const control = (await toggle.boundingBox())!
    const row = (await sheet.locator('.detail-row').first().boundingBox())!
    const box = (await sheet.boundingBox())!

    expect(row.height, 'one line: no taller than a touch target').toBeLessThanOrEqual(48)
    expect(label.height, 'the label is not wrapped').toBeLessThanOrEqual(30)
    const labelMiddle = label.y + label.height / 2
    expect(Math.abs(labelMiddle - (control.y + control.height / 2)), 'vertically centred on the label').toBeLessThanOrEqual(2)
    expect(control.x, 'the switch is to the right of the label').toBeGreaterThanOrEqual(label.x + label.width - 1)
    expect(box.x + box.width - (control.x + control.width), 'at the right end of the sheet').toBeLessThanOrEqual(24)
    expect(control.height, 'a touch target').toBeGreaterThanOrEqual(44)
    await expect(toggle).toBeChecked({ checked: txn.taxDeductible })
  }
})

/** The Import tab's states that need a click: a result, the mapping step, the add-account form, a delete question. */
const FILE = { name: 'transfers-northfield-checking_2026-05.csv', mimeType: 'text/csv', buffer: Buffer.from('Date\n') }

async function fitsAt375(page: Page, phone: boolean) {
  await noHorizontalScroll(page)
  if (phone) {
    expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
  }
}

/**
 * Chromium offers the File System Access picker, so the Import tab shows a button that opens it (Phase 8 §7). The check
 * replaces the browser's picker with one that hands back a synthetic file and a handle that deletes nothing.
 */
async function chooseFile(page: Page) {
  await page.evaluate(({ name, text }) => {
    const file = new File([text], name, { type: 'text/csv' })
    ;(window as unknown as { showOpenFilePicker: unknown }).showOpenFilePicker = async () => [
      { name, getFile: async () => file, requestPermission: async () => 'granted', remove: async () => {} },
    ]
  }, { name: FILE.name, text: FILE.buffer.toString() })
  await page.getByRole('button', { name: 'Choose files' }).click()
  await expect(page.getByText(FILE.name)).toBeVisible()
}

async function importFile(page: Page) {
  await page.getByLabel('Account').selectOption('1')
  await chooseFile(page)
  await page.getByRole('button', { name: 'Import', exact: true }).click()
}

test('import: the choice after an import, and its delete question, fit', async ({ page }, info) => {
  await mockApi(page, {
    '/api/status': vaultStatus('UNLOCKED'),
    '/api/accounts/1/imports': withStatus(201, fixtures.importSummary),
    '/api/imports/settings': { afterImport: 'ASK' },
  })
  await page.goto('/import')
  await importFile(page)
  await expect(page.getByRole('button', { name: 'Keep a copy in the vault' })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
  expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])

  await page.getByRole('button', { name: 'Delete the original' }).click()
  await expect(page.getByRole('button', { name: 'Delete it permanently' })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
  expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
})

test('import: a result with long warnings fits', async ({ page }, info) => {
  await mockApi(page, { '/api/accounts/1/imports': withStatus(201, fixtures.importNeedsReview) })
  await page.goto('/import')
  await importFile(page)
  await expect(page.getByRole('heading', { name: 'Warnings' })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

test('import: the mapping step’s wide preview scrolls inside its card', async ({ page }, info) => {
  await mockApi(page, {
    '/api/accounts/1/imports': withStatus(422, fixtures.importMappingRequired),
    '/api/accounts/1/imports/preview': fixtures.importPreviewCsv,
  })
  await page.goto('/import')
  await importFile(page)
  await expect(page.getByRole('button', { name: 'Use this mapping' })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

test('import: the already-imported notice fits', async ({ page }, info) => {
  await mockApi(page, { '/api/accounts/1/imports': withStatus(409, fixtures.importAlreadyImported) })
  await page.goto('/import')
  await importFile(page)
  await expect(page.getByText('Nothing was imported again.')).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

/** Several synthetic files with long names through the app's own picker, as `chooseFile` does for one. */
async function chooseBatch(page: Page) {
  const names = [
    'northfield-bank-checking-account-activity-export_2026-05-01_to_2026-05-31.csv',
    'northfield-bank-savings-account-activity-export_2026-05-01_to_2026-05-31.csv',
    'apex-visa-travel-card-statement-download_2026-05.csv',
  ]
  await page.evaluate((list) => {
    ;(window as unknown as { showOpenFilePicker: unknown }).showOpenFilePicker = async () =>
      list.map((name) => {
        const file = new File(['Date\n'], name, { type: 'text/csv' })
        return { name, getFile: async () => file, requestPermission: async () => 'granted', remove: async () => {} }
      })
  }, names)
  await page.getByRole('button', { name: 'Choose files' }).click()
  await expect(page.getByRole('heading', { name: 'Import 3 files' })).toBeVisible()
}

const BATCH_CHECK = {
  format: 'csv',
  accountId: 1,
  matchedBy: 'EARLIER_FILE_NAME',
  periodStart: '2026-05-01',
  periodEnd: '2026-05-31',
  transactionCount: 12,
  problem: { type: 'urn:finalysis:problem:mapping-required', title: 'CSV mapping required', detail: 'x' },
}

test('import: a batch’s list, with long file names and a note on every row, fits', async ({ page }, info) => {
  await mockApi(page, { '/api/imports/check': BATCH_CHECK })
  await page.goto('/import')
  await chooseBatch(page)
  await expect(page.getByText('Suggested from an earlier statement’s file name.').first()).toBeVisible()
  await expect(page.getByRole('button', { name: 'Import 3 files' })).toBeEnabled()
  await fitsAt375(page, info.project.name === 'phone')
  expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
})

test('import: a batch’s result, its totals and the question about the files fit', async ({ page }, info) => {
  await mockApi(page, {
    '/api/status': vaultStatus('UNLOCKED'),
    '/api/imports/check': { ...BATCH_CHECK, problem: undefined },
    '/api/accounts/1/imports': withStatus(201, fixtures.importNeedsReview),
    '/api/statements/totals': { statements: 3, transactions: 36, needsReview: 3 },
    '/api/imports/settings': { afterImport: 'ASK' },
  })
  await page.goto('/import')
  await chooseBatch(page)
  await page.getByRole('button', { name: 'Import 3 files' }).click()
  await expect(page.getByRole('heading', { name: 'Batch import: the result' })).toBeVisible()
  await expect(page.getByTestId('batch-totals')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Keep copies in the vault' })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
  expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
})

test('import: the add-account form fits', async ({ page }, info) => {
  await mockApi(page)
  await page.goto('/import')
  await page.getByRole('button', { name: 'Add an account' }).click()
  await expect(page.getByLabel('Last four digits')).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

test('import: the delete question fits', async ({ page }, info) => {
  await mockApi(page)
  await page.goto('/import')
  const checking = page.getByRole('region', { name: 'Northfield Bank Checking ···1001' })
  await checking.getByRole('button', { name: 'Delete the statement Sep 1, 2026 to Sep 30, 2026' }).click()
  await expect(checking.getByRole('alertdialog')).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

// ---------------------------------------------------------------------------- step 7e: Corgi, sign choice, run summary

const CLOUD_STATUS = {
  ...fixtures.statusOff,
  ai: { path: 'CLOUD', provider: 'bedrock', models: { main: 'test-main-model', categorization: 'c', embedding: 'e' } },
}

for (const [where, status, label] of [
  ['cloud', CLOUD_STATUS, 'Cloud · Bedrock'],
  ['local', { ...CLOUD_STATUS, ai: { ...CLOUD_STATUS.ai, path: 'LOCAL', provider: 'ollama' } }, 'Local'],
  [
    'self-hosted',
    { ...CLOUD_STATUS, ai: { ...CLOUD_STATUS.ai, path: 'SELF_HOSTED', provider: 'ollama', server: 'finalysis-selfhost' } },
    'Self-hosted · finalysis-selfhost',
  ],
] as const) {
  test(`chat: Corgi’s header with the ${where} badge fits, and the input line under it`, async ({ page }, info) => {
    await mockApi(page, { '/api/status': status, '/api/chat/usage': { ...usageFixture, spentToday: '0.214300' } })
    await page.goto('/chat/7')
    await expect(page.locator('.path-badge')).toHaveText(label)
    await expect(page.getByText('Reads your books. Never changes them.')).toBeVisible()
    await expect(page.getByText(`Figures computed by ${SHORT_NAME}, not by the model · 3 checked`)).toBeVisible()
    await expect(page.getByText('It can’t give financial advice.', { exact: false })).toBeVisible()
    const badge = await page.locator('.path-badge').boundingBox()
    expect(badge!.x + badge!.width, 'the badge stays on screen').toBeLessThanOrEqual(page.viewportSize()!.width)
    await fitsAt375(page, info.project.name === 'phone')
  })
}

test('import: the two sign buttons with their examples fit', async ({ page }, info) => {
  await mockApi(page, {
    '/api/accounts/1/imports': withStatus(422, fixtures.importMappingRequired),
    '/api/accounts/1/imports/preview': fixtures.importPreviewCard,
  })
  await page.goto('/import')
  await importFile(page)
  await expect(page.getByRole('button', { name: /Purchases are negative in this file/ })).toBeVisible()
  await expect(page.getByRole('button', { name: /Purchases are positive in this file/ })).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

test('transactions: Categorize now and its summary fit', async ({ page }, info) => {
  const run = {
    ...fixtures.categorizationRunOff,
    ai: { ...fixtures.categorizationRunOff.ai, status: 'DONE' },
    summary: { categorized: 97, toReview: 34, heldBack: 1, modelCalls: 4, merchantsIndexed: 126 },
  }
  await mockApi(page, {
    '/api/transactions/uncategorized-merchants': merchantGroupsFixture([{ merchant: 'TRADER JOE S', count: 34 }]),
    '/api/review-queue': fixtures.reviewQueue,
    '/api/categorization/run': run,
  })
  await page.goto('/transactions?view=review')
  await page.getByRole('button', { name: 'Categorize now' }).click()
  await expect(page.getByText('126 merchants indexed for search')).toBeVisible()
  await page.getByRole('button', { name: '1 held back for privacy' }).click()
  await expect(page.getByText(/privacy check refused it/)).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

// ---- the vault (Phase 8 step 3, docs/plans/phase-8.md §6): every vault screen at 375 px, both themes ----

/** Controls that stick out of their card on the right (no page scroll shows it: the card is inside the page). */
async function outsideTheirCard(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const out: string[] = []
    for (const control of document.querySelectorAll<HTMLElement>('.card input, .card button, .card select')) {
      const card = control.closest('.card')!.getBoundingClientRect()
      const box = control.getBoundingClientRect()
      if (box.width > 0 && box.right > card.right + 0.5) {
        out.push(`${control.tagName.toLowerCase()} ${(control.getAttribute('aria-label') ?? control.textContent ?? '').trim().slice(0, 30)}`)
      }
    }
    return out
  })
}

function vaultStatus(state: string, extra: Record<string, unknown> = {}) {
  return {
    ...fixtures.statusOff,
    vault: { ...fixtures.statusOff.vault, storage: 'VAULT', setUp: state !== 'NOT_SET_UP', state, ...extra },
  }
}

const KEY = 'ABCD-EFGH-JKMN-PQRS-TVWX-YZ01-2345-6789-ABCD-EFGH-JKMN-PQRS-TV0G'
const LONG_REASON =
  `${SHORT_NAME} needs pgvector 0.8.6; the installed one is 0.8.7. See the README’s setup section, which explains how ` +
  'to install the pinned version of Postgres.app and turn off its automatic updates.'

/** Each vault screen, with what it takes to reach it and its widest state. */
const VAULT_SCREENS: {
  name: string
  overrides: Record<string, unknown>
  reach?: (page: Page) => Promise<void>
  ready: string
}[] = [
  { name: 'setup', overrides: { '/api/status': vaultStatus('NOT_SET_UP') }, ready: 'Set up your vault' },
  {
    name: 'recovery key',
    overrides: {
      '/api/status': vaultStatus('NOT_SET_UP'),
      '/api/vault/setup': withStatus(201, { recoveryKey: KEY }),
    },
    reach: async (page) => {
      await page.getByLabel('Password', { exact: true }).fill('river stone lamp orbit')
      await page.getByLabel('Password again').fill('river stone lamp orbit')
      await page.getByRole('button', { name: 'Create the vault' }).click()
    },
    ready: 'Your recovery key',
  },
  { name: 'unlock', overrides: { '/api/status': vaultStatus('LOCKED') }, ready: `${SHORT_NAME} is locked` },
  {
    name: 'unlock, too many attempts',
    overrides: {
      '/api/status': vaultStatus('LOCKED'),
      '/api/vault/unlock': withStatus(429, {
        type: 'urn:finalysis:problem:too-many-attempts',
        detail: 'Too many wrong attempts. Wait 15 minutes and try again.',
      }),
    },
    reach: async (page) => {
      await page.getByLabel('Password').fill('a wrong password')
      await page.getByRole('button', { name: 'Unlock' }).click()
      await expect(page.getByRole('alert')).toBeVisible()
    },
    ready: `${SHORT_NAME} is locked`,
  },
  {
    name: 'recovery',
    overrides: { '/api/status': vaultStatus('LOCKED') },
    reach: async (page) => {
      await page.getByRole('button', { name: 'Forgot your password? Use your recovery key' }).click()
    },
    ready: 'Unlock with your recovery key',
  },
  {
    name: 'not ready',
    overrides: { '/api/status': vaultStatus('NOT_READY', { setUp: true, reason: 'pgvector-wrong-version', message: LONG_REASON }) },
    ready: `${SHORT_NAME} is locked`,
  },
  {
    name: 'broken',
    overrides: {
      '/api/status': vaultStatus('BROKEN', {
        reason: 'image-missing',
        message: 'The vault’s key file is there but its disk image is missing. Restore the image from a backup.',
      }),
    },
    ready: 'The vault needs attention',
  },
  {
    name: 'phone login',
    overrides: { '/api/status': withStatus(401, { type: 'urn:finalysis:problem:login-required', status: 401 }) },
    ready: `Log in to ${SHORT_NAME}`,
  },
  {
    name: 'lock failed',
    overrides: { '/api/status': vaultStatus('LOCK_FAILED', { reason: 'unmount', message: 'Locking did not finish (unmount).' }) },
    ready: 'Locking didn’t finish',
  },
]

for (const theme of ['dark', 'light'] as const) {
  for (const screen of VAULT_SCREENS) {
    test(`vault: ${screen.name} fits (${theme})`, async ({ page }, info) => {
      await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
      await mockApi(page, screen.overrides)
      await page.goto('/overview')
      await screen.reach?.(page)
      await expect(page.getByRole('heading', { level: 1, name: screen.ready })).toBeVisible()
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      // Nothing of the app behind a vault screen.
      await expect(page.getByRole('banner')).toHaveCount(0)

      const { scrollWidth, innerWidth } = await page.evaluate(() => ({
        scrollWidth: document.documentElement.scrollWidth,
        innerWidth: window.innerWidth,
      }))
      expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)
      expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
      if (info.project.name === 'phone') {
        expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
      }
    })
  }

  test(`vault: the top bar with the Lock button and Settings → Vault fit (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page, { '/api/status': vaultStatus('UNLOCKED') })
    await page.goto('/settings')
    const bar = page.getByRole('banner')
    const lock = bar.getByRole('button', { name: 'Lock' })
    await expect(lock).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Vault' })).toBeVisible()
    await expect(page.getByRole('button', { name: 'Lock now' })).toBeVisible()

    const box = (await lock.boundingBox())!
    expect(box.x + box.width, 'the Lock button stays on screen').toBeLessThanOrEqual(page.viewportSize()!.width)
    const { scrollWidth, innerWidth } = await page.evaluate(() => ({
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
    }))
    expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)
    expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
    if (info.project.name === 'phone') {
      expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
    }
  })
}

for (const theme of ['dark', 'light'] as const) {
  test(`phone access: the open card with its address, certificate and steps fits (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page, {
      '/api/status': vaultStatus('UNLOCKED'),
      '/api/access/session': { authenticated: true, lan: false },
      '/api/access': {
        enabled: true,
        address: '192.168.100.157',
        port: 18443,
        open: true,
        reason: null,
        url: 'https://192.168.100.157:18443',
        caFingerprint: Array.from({ length: 32 }, () => 'AB').join(':'),
        availableAddresses: ['192.168.100.157', '10.250.250.250'],
        sessions: 1,
      },
    })
    await page.goto('/settings')
    await expect(page.getByRole('link', { name: 'Save the certificate' })).toBeVisible()
    await noHorizontalScroll(page)
    expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
    if (info.project.name === 'phone') {
      expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
    }
  })
}

// ---------------------------------------------------------------------------- Phase 9 step 9b-2: Corgi's paths

const MODELS = { categorization: 'haiku-4.5', embedding: 'amazon.titan-embed-text-v2:0', main: 'us.anthropic.claude-sonnet-4-6' }
const OLLAMA = { categorization: 'ministral-3:14b', embedding: 'nomic-embed-text', main: 'ministral-3:14b' }
const AI = {
  available: ['CLOUD', 'SELF_HOSTED', 'LOCAL'],
  reachable: true,
  pathModels: { CLOUD: MODELS, SELF_HOSTED: OLLAMA, LOCAL: OLLAMA },
}
const PATH_STATUS = {
  cloud: { ...fixtures.statusOff, ai: { ...AI, path: 'CLOUD', provider: 'bedrock', models: MODELS } },
  'self-hosted': {
    ...fixtures.statusOff,
    ai: { ...AI, path: 'SELF_HOSTED', provider: 'ollama', models: OLLAMA, server: 'finalysis-selfhost.tail1234.ts.net' },
  },
  local: { ...fixtures.statusOff, ai: { ...AI, path: 'LOCAL', provider: 'ollama', models: OLLAMA } },
  off: {
    ...fixtures.statusOff,
    ai: { ...AI, path: 'LOCAL', provider: 'ollama', models: OLLAMA, reachable: false, reason: 'model ministral-3:14b not pulled' },
  },
} as const

/** WCAG contrast of each element's text colour on the background behind it (its own, or the nearest set one's). */
async function lowContrast(page: Page, selector: string, minimum: number): Promise<string[]> {
  return page.evaluate(
    ([sel, min]) => {
      const canvas = document.createElement('canvas').getContext('2d')!
      const rgb = (css: string): [number, number, number, number] => {
        canvas.clearRect(0, 0, 1, 1)
        canvas.fillStyle = '#000'
        canvas.fillStyle = css
        canvas.fillRect(0, 0, 1, 1)
        const [r, g, b, a] = canvas.getImageData(0, 0, 1, 1).data
        return [r, g, b, a]
      }
      const lum = ([r, g, b]: number[]) => {
        const [lr, lg, lb] = [r, g, b].map((v) => {
          const s = v / 255
          return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4
        })
        return 0.2126 * lr + 0.7152 * lg + 0.0722 * lb
      }
      const background = (el: Element | null): string => {
        for (let e = el; e; e = e.parentElement) {
          const bg = getComputedStyle(e).backgroundColor
          if (rgb(bg)[3] === 255) {
            return bg
          }
        }
        return getComputedStyle(document.body).backgroundColor
      }
      const out: string[] = []
      for (const el of document.querySelectorAll(sel as string)) {
        const fg = lum(rgb(getComputedStyle(el).color))
        const bg = lum(rgb(background(el)))
        const ratio = (Math.max(fg, bg) + 0.05) / (Math.min(fg, bg) + 0.05)
        if (ratio < (min as number)) {
          out.push(`${(el.textContent ?? '').trim().slice(0, 40)}: ${ratio.toFixed(2)}`)
        }
      }
      return out
    },
    [selector, minimum] as const,
  )
}

for (const theme of ['dark', 'light'] as const) {
  for (const [path, status] of Object.entries(PATH_STATUS)) {
    test(`corgi: the ${path} banner and badge fit and read at 4.5:1 (${theme})`, async ({ page }, info) => {
      await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
      await mockApi(page, { '/api/status': status })
      await page.goto('/chat/7')
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await expect(page.locator('.path-badge')).toBeVisible()
      if (path !== 'off') {
        await expect(page.locator(`.corgi-banner-${path}`)).toBeVisible()
      } else {
        await expect(page.locator('.corgi-head-off')).toBeVisible()
      }

      expect(await lowContrast(page, '.path-badge, .corgi-banner, .corgi-off', 4.5), 'text contrast').toEqual([])
      await fitsAt375(page, info.project.name === 'phone')
    })

    test(`corgi: Settings → Corgi with ${path} selected fits, its cards inside the card (${theme})`, async ({ page }, info) => {
      await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
      await mockApi(page, { '/api/status': status })
      await page.goto('/settings')
      const corgi = page.getByRole('region', { name: 'Corgi' })
      await expect(corgi.getByRole('radio', { name: /^Self-hosted/ })).toBeVisible()
      await expect(corgi.locator('.path-card')).toHaveCount(3)

      expect(await lowContrast(page, '.path-card .path-badge, .path-card-reason, .corgi-off', 4.5), 'text contrast')
        .toEqual([])
      expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
      await fitsAt375(page, info.project.name === 'phone')
    })
  }

  test(`corgi: Cloud unavailable and the switch question fit (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    const local = PATH_STATUS.local
    await mockApi(page, {
      '/api/status': { ...local, ai: { ...local.ai, available: ['SELF_HOSTED', 'LOCAL'], pathModels: { SELF_HOSTED: OLLAMA, LOCAL: OLLAMA } } },
    })
    await page.goto('/settings')
    await expect(page.getByText('Needs the aws profile.')).toBeVisible()
    // The radio changes only once the switch is confirmed, so it is clicked, not checked
    await page.getByRole('radio', { name: /^Off/ }).click()
    await expect(page.getByRole('group', { name: 'Switch Corgi to Off?' })).toBeVisible()

    expect(await lowContrast(page, '.path-card-reason', 4.5), 'text contrast').toEqual([])
    expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
    await fitsAt375(page, info.project.name === 'phone')
  })
}


// ---------------------------------------------------------------------------- step 9c-3: the Self-hosted controls

const SERVER = {
  controls: true,
  reason: null,
  instanceType: 'g6.xlarge',
  hourlyRate: '0.8048',
  storageNote: 'While stopped, its 80 GB disk is still billed (gp3, per GB-month).',
}
const SERVER_STATES = {
  starting: { ...SERVER, state: 'STARTING', progress: 'waiting for Ollama on finalysis-selfhost: timed out', minutesRunning: 3, estimatedCost: '0.04',
    line: 'running 3 min · ~$0.04', note: null },
  running: { ...SERVER, state: 'RUNNING', progress: null, minutesRunning: 42, estimatedCost: '0.56',
    line: 'running 42 min · ~$0.56',
    note: 'The model didn’t load: Timed out: the server may be stopped or still starting.' },
  'no aws profile': { controls: false, reason: 'Start and Stop need the aws profile (Cloud credentials).', state: null,
    progress: null, instanceType: null, minutesRunning: null, hourlyRate: null, estimatedCost: null, line: null,
    storageNote: null, note: null },
} as const

for (const theme of ['dark', 'light'] as const) {
  for (const [name, server] of Object.entries(SERVER_STATES)) {
    test(`corgi: the Self-hosted controls ${name} fit inside their card and read at 4.5:1 (${theme})`, async ({ page }, info) => {
      await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
      await mockApi(page, {
        '/api/status': PATH_STATUS['self-hosted'],
        '/api/selfhost': server,
        '/api/chat/usage': { ...usageFixture, selfHosted: { state: server.state, minutesRunning: server.minutesRunning,
          hourlyRate: server.hourlyRate, estimatedCost: server.estimatedCost, line: server.line, reason: server.reason } },
      })
      await page.goto('/settings')
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      const controls = page.getByRole('group', { name: 'Server controls' })
      await expect(controls).toBeVisible()
      for (const button of ['Test', 'Start', 'Stop']) {
        await expect(controls.getByRole('button', { name: button })).toBeVisible()
      }
      if (server.state) {
        await expect(page.getByLabel('Server status')).toBeVisible()
        await expect(page.locator('.selfhost-facts').getByText(server.line!)).toBeVisible()
        await expect(page.getByText(SERVER.storageNote)).toBeVisible()
      } else {
        await expect(page.locator('.selfhost-reason')).toBeVisible()
      }
      // each button meets the touch target and sits inside the card
      for (const box of await controls.getByRole('button').evaluateAll((els) =>
        els.map((el) => el.getBoundingClientRect().height))) {
        expect(box, 'touch target').toBeGreaterThanOrEqual(44)
      }

      expect(await lowContrast(page, '.selfhost-controls p, .selfhost-facts dd, .selfhost-facts dt, .selfhost-facts .muted, .path-card-selected .muted', 4.5), 'text contrast')
        .toEqual([])
      expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
      await fitsAt375(page, info.project.name === 'phone')
    })
  }
}

// ---------------------------------------------------------------------------- step 9b-3: Corgi's face

for (const theme of ['dark', 'light'] as const) {
  test(`corgi: the face in the chat header and on an answer fits, beside the name (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page, { '/api/status': PATH_STATUS.cloud })
    await page.goto('/chat/7')
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect(page.getByText('You spent $477.94', { exact: false })).toBeVisible()

    const head = page.locator('.corgi-head')
    const headFace = head.getByRole('img', { name: 'Corgi' })
    await expect(headFace).toBeVisible()
    const answer = page.locator('.chat-answer-row').first()
    const answerFace = answer.getByRole('img', { name: 'Corgi' })
    await expect(answerFace).toBeVisible()
    await expect(answer.locator('.chat-speaker')).toHaveText('Corgi')
    await expect(head.locator('.corgi-name')).toHaveText('Corgi')

    for (const [face, size, name] of [
      [headFace, 40, head.locator('.corgi-name')],
      [answerFace, 32, answer.locator('.chat-speaker')],
    ] as const) {
      const box = (await face.boundingBox())!
      expect(Math.round(box.width), 'its size').toBe(size)
      expect(Math.round(box.height)).toBe(size)
      expect(box.x, 'on screen').toBeGreaterThanOrEqual(0)
      expect(box.x + box.width).toBeLessThanOrEqual(page.viewportSize()!.width)
      const label = (await name.boundingBox())!
      expect(label.x, 'the name is beside the face, after it').toBeGreaterThanOrEqual(box.x + box.width - 1)
      expect(label.y, 'on the same line').toBeLessThan(box.y + box.height)
    }
    // the drawing's background follows the theme; the fur doesn't
    const fills = await headFace.evaluate((svg) => ({
      bg: getComputedStyle(svg.querySelector('.corgi-bg')!).fill,
      fur: getComputedStyle(svg.querySelector('.corgi-fur')!).fill,
    }))
    expect(fills.fur).toBe('rgb(217, 130, 43)')
    expect(fills.bg).toBe(theme === 'dark' ? 'rgb(27, 30, 42)' : 'rgb(240, 240, 247)')
    await fitsAt375(page, info.project.name === 'phone')
  })
}

// ---- the product's name (Phase 10 step 10-7): the brand in the top bar and on a vault screen, both themes ----

/** The weight and size of the brand's two words, and whether each takes room on screen. */
async function brandWords(page: Page, within: string) {
  return page.evaluate((scope) => {
    const name = document.querySelector(`${scope} .brand-name`) as HTMLElement
    const rest = name.querySelector('.brand-name-rest') as HTMLElement
    const words = (el: HTMLElement) => {
      const style = getComputedStyle(el)
      const box = el.getBoundingClientRect()
      return { weight: style.fontWeight, size: style.fontSize, width: box.width, height: box.height, right: box.right }
    }
    return { name: words(name), rest: words(rest), lineHeight: parseFloat(getComputedStyle(name).fontSize) * 2 }
  }, within)
}

async function fitsTheWidth(page: Page) {
  const { scrollWidth, innerWidth } = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }))
  expect(scrollWidth, 'no horizontal scroll').toBeLessThanOrEqual(innerWidth)
}

for (const theme of ['dark', 'light'] as const) {
  test(`brand: the top bar says the name in full on desktop, the logo alone on a phone (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page)
    await page.goto('/overview?month=2026-09')
    await expect(page.getByText('Where it went')).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect(page).toHaveTitle(PRODUCT_NAME)
    const bar = page.getByRole('banner')
    // The words are in the page at every width, for a screen reader.
    await expect(bar.locator('.brand-name')).toHaveText(PRODUCT_NAME)
    await expect(bar.locator('.logo-mark')).toBeVisible()

    let words = await brandWords(page, '.top-bar')
    expect(words.name.weight, `${SHORT_NAME} in bold`).toBe('800')
    expect(words.rest.weight, `${NAME_REST} at regular weight`).toBe('400')
    expect(words.rest.size, 'the same size').toBe(words.name.size)
    if (info.project.name === 'phone') {
      // 375 px: the logo alone, as before the rename, so the tab's name fits.
      expect(words.name.width).toBeLessThanOrEqual(1)
      // A wide phone, still under the month picker's breakpoint: the logo and the short name.
      await page.setViewportSize({ width: 600, height: 812 })
      words = await brandWords(page, '.top-bar')
      expect(words.name.width, `${SHORT_NAME} shows`).toBeGreaterThan(40)
      expect(words.rest.width, `${NAME_REST} doesn't`).toBeLessThanOrEqual(1)
    } else {
      expect(words.rest.width, `${NAME_REST} shows`).toBeGreaterThan(20)
      expect(words.name.height, 'on one line').toBeLessThan(words.lineHeight)
      // The narrowest width that still has the name in full: the month picker's breakpoint.
      await page.setViewportSize({ width: 768, height: 900 })
      words = await brandWords(page, '.top-bar')
      expect(words.rest.width, `${NAME_REST} shows at 768 px`).toBeGreaterThan(20)
      expect(words.name.height, 'on one line at 768 px').toBeLessThan(words.lineHeight)
      const picker = (await bar.getByRole('combobox', { name: 'Month' }).boundingBox())!
      const lone = (await bar.locator('.brand').boundingBox())!
      expect(picker.y, 'the month picker stays in the bar’s first row').toBeLessThan(lone.y + lone.height)
    }
    await fitsTheWidth(page)
  })

  test(`brand: the menu and the unlock screen say the name in full (${theme})`, async ({ page }) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page)
    await page.goto('/overview?month=2026-09')
    // The page has settled before the menu opens: a click while it still loads can land before a navigation that
    // closes the menu again (seen once under load, 10-8 notes).
    await expect(page.getByText('Where it went')).toBeVisible()
    await page.getByRole('button', { name: 'Open menu' }).click()
    const menu = page.getByRole('dialog', { name: 'Menu' })
    await expect(menu.locator('.brand-name')).toHaveText(PRODUCT_NAME)
    let words = await brandWords(page, '.sidebar')
    expect(words.rest.width, 'in the menu').toBeGreaterThan(20)
    expect(words.name.height, 'on one line in the menu').toBeLessThan(words.lineHeight)
    const close = (await menu.getByRole('button', { name: 'Close menu' }).boundingBox())!
    expect(words.name.right, 'clear of the close button').toBeLessThanOrEqual(close.x)

    await mockApi(page, { '/api/status': vaultStatus('LOCKED') })
    await page.goto('/overview')
    await expect(page.getByRole('heading', { name: `${SHORT_NAME} is locked` })).toBeVisible()
    await expect(page.locator('.vault-brand .brand-name')).toHaveText(PRODUCT_NAME)
    words = await brandWords(page, '.vault-brand')
    expect(words.rest.width, 'on the unlock screen').toBeGreaterThan(20)
    expect(words.rest.weight).toBe('400')
    expect(words.name.height, 'on one line on the unlock screen').toBeLessThan(words.lineHeight)
    expect(words.name.right).toBeLessThanOrEqual(page.viewportSize()!.width)
    await fitsTheWidth(page)
  })
}

// ---------------------------------------------------------------------------- step 10-11: the UI for ten years

/** October 2016 to October 2026, as edition 2 has it; March 2019 has no statements. */
const TEN_YEARS = {
  latestMonth: '2026-10',
  latestCompleteMonth: '2026-09',
  months: Array.from({ length: 121 }, (_, i) => {
    const index = 2016 * 12 + 9 + i
    const month = `${Math.floor(index / 12)}-${String((index % 12) + 1).padStart(2, '0')}`
    return { month, coverage: month === '2019-03' ? 'NONE' : month === '2026-10' ? 'PARTIAL' : 'COMPLETE' }
  }),
}

test('the month picker with ten years fits: a year list and that year’s months, reachable back to 2016', async ({ page }, info) => {
  await mockApi(page, { '/api/analytics/coverage/months': TEN_YEARS })
  await page.goto('/overview?month=2026-09')
  const year = page.getByRole('combobox', { name: 'Year' })
  const month = page.getByRole('combobox', { name: 'Month' })
  await expect(year).toHaveValue('2026')
  await expect(year.getByRole('option')).toHaveCount(11)
  await expect(month.getByRole('option')).toHaveCount(12)
  await fitsAt375(page, info.project.name === 'phone')

  // The longest labels: a year whose month has no statements, then the first month of all.
  await year.selectOption('2019')
  await expect(month).toHaveValue('2019-09')
  await expect(month.getByRole('option', { name: 'March (no statements)' })).toHaveJSProperty('disabled', true)
  await year.selectOption('2016')
  await month.selectOption('2016-10')
  await expect(page).toHaveURL(/month=2016-10/)
  await expect(page.getByRole('button', { name: 'Previous month' })).toBeDisabled()
  await fitsAt375(page, info.project.name === 'phone')
})

test('to review: the merchant groups, one open with its transactions, and the result of an assignment fit', async ({ page }, info) => {
  const kiosk = [
    { ...fixtures.transactionDetail, id: 9001, category: null, categorySource: null, aiReviewReason: 'LOW_CONFIDENCE' },
    { ...fixtures.transactionDetail, id: 9002, category: null, categorySource: null, transferExcluded: true },
  ]
  await mockApi(page, {
    '/api/transactions/uncategorized-merchants': merchantGroupsFixture([
      { merchant: 'PAYPAL', count: 256, firstDate: '2016-11-03', lastDate: '2026-09-28' },
      {
        merchant: 'A VERY LONG MERCHANT NAME THAT WRAPS ON A PHONE AND STILL FITS ITS ROW',
        count: 1204,
        firstDate: '2016-10-01',
        lastDate: '2026-10-14',
      },
      { merchant: null, count: 3, firstDate: '2021-07-09', lastDate: '2024-01-15' },
    ]),
    '/api/transactions': { items: kiosk, page: 0, size: 50, total: 2 },
    '/api/review-queue': fixtures.reviewQueue,
    '/api/transactions/merchant-category': { merchant: 'PAYPAL', categoryId: 2, categorized: 255, left: 1 },
  })
  await page.goto('/transactions?view=review')
  await expect(page.getByText('1,463 transactions from 3 merchants, every month')).toBeVisible()
  await page.getByRole('button', { name: 'Show the transactions of PAYPAL' }).click()
  await expect(page.getByText('Sep 30, 2026').first()).toBeVisible()
  await page.getByRole('combobox', { name: 'Category for PAYPAL' }).selectOption({ label: 'Groceries' })
  await page.getByRole('button', { name: 'Assign to all 256' }).click()
  await expect(page.getByText('255 transactions of PAYPAL saved as Groceries')).toBeVisible()
  await fitsAt375(page, info.project.name === 'phone')
})

test('overview: the notice that transactions wait for Corgi fits', async ({ page }, info) => {
  await mockApi(page, {
    '/api/status': CLOUD_STATUS,
    '/api/categorization/pending': { uncategorized: 2385, waitingForAi: 2385 },
  })
  await page.goto('/overview?month=2026-09')
  await expect(page.getByText('2,385 transactions are waiting for Corgi')).toBeVisible()
  await expect(page.getByRole('link', { name: 'go to Categorize now' })).toHaveAttribute(
    'href',
    '/transactions?month=2026-09&view=review',
  )
  await fitsAt375(page, info.project.name === 'phone')
})

test('import: an account’s closing date, set and shown, fits', async ({ page }, info) => {
  await mockApi(page)
  await page.goto('/import')
  const closed = page.getByRole('region', { name: /Northfield Checking \(imported twice\)/ })
  await expect(closed.getByText('Closed on Apr 30, 2026.')).toBeVisible()
  const checking = page.getByRole('region', { name: 'Northfield Bank Checking ···1001' })
  await checking.getByRole('button', { name: /Mark .* as closed/ }).click()
  await expect(checking.getByLabel('Last day it was open')).toHaveValue('2026-09-30')
  await fitsAt375(page, info.project.name === 'phone')
})

// ---------------------------------------------------------------------------- Phase 10 step 10-18: outside AI clients

/**
 * With `isMobile`, Chromium widens the layout viewport to the content, so `scrollWidth <= innerWidth` holds even for
 * a page wider than the phone (found in this step: a select as wide as a 100-character client name). This compares
 * every element's right edge with the device's own width instead; what scrolls inside a `.table-scroll` or a `pre` is
 * meant to.
 */
async function nothingWiderThanTheScreen(page: Page) {
  const wide = await page.evaluate(() => {
    const width = document.documentElement.clientWidth
    return [...document.querySelectorAll<HTMLElement>('body *')]
      .filter((el) => !el.closest('.table-scroll > *, pre > *') && el.getBoundingClientRect().right > width + 1)
      .map((el) => `${el.tagName.toLowerCase()}.${el.className} ends at ${Math.round(el.getBoundingClientRect().right)} of ${width}`)
      .slice(0, 5)
  })
  expect(wide, 'nothing wider than the screen').toEqual([])
}

for (const screen of ['/settings/outside-clients', '/settings/outside-clients?view=refused']) {
  test(`outside AI clients: nothing on ${screen} is wider than the screen`, async ({ page }) => {
    await mockApi(page, MCP_LOG)
    await page.goto(screen)
    await expect(page.getByRole('table')).toBeVisible()
    await nothingWiderThanTheScreen(page)
  })
}

for (const theme of ['dark', 'light'] as const) {
  test(`outside AI clients: on, with a new token shown and the client setup open, fits (${theme})`, async ({ page }, info) => {
    await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
    await mockApi(page, {
      ...MCP_LOG,
      '/api/mcp/enable': { ...mcpOnFixture, token: 'synthetic-token-AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA' },
    })
    await page.goto('/settings')
    const section = page.getByRole('region', { name: 'Outside AI clients (MCP)' })
    await section.getByRole('button', { name: 'New token' }).click()
    await section.getByRole('button', { name: 'Make a new token' }).click()
    await expect(section.getByLabel('Token', { exact: true })).toHaveValue(/^synthetic-token-/)
    await section.getByText('Connect a client').click()
    await expect(section.getByLabel('Gemini CLI settings')).toBeVisible()
    await noHorizontalScroll(page)
    await nothingWiderThanTheScreen(page)
    expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
    if (info.project.name === 'phone') {
      expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
    }
  })
}

test('outside AI clients: the question before Clear log fits', async ({ page }, info) => {
  await mockApi(page, MCP_LOG)
  await page.goto('/settings/outside-clients')
  await page.getByRole('button', { name: 'Clear log' }).click()
  await expect(page.getByRole('alertdialog', { name: 'Clear log?' })).toBeVisible()
  await noHorizontalScroll(page)
  await nothingWiderThanTheScreen(page)
  if (info.project.name === 'phone') {
    expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
  }
})

// ------------------------------------------------- Phase 10 step 10-22: Transactions, Export menu and More filters

const MARKED_2026 = '/api/transactions?from=2026-01-01&to=2026-12-31&taxDeductible=true&page=0&size=1'

async function transactionsFit(page: Page, phone: boolean) {
  await noHorizontalScroll(page)
  await nothingWiderThanTheScreen(page)
  expect(await outsideTheirCard(page), 'controls inside their card').toEqual([])
  if (phone) {
    expect(await smallTargets(page), 'touch targets at least 44 px').toEqual([])
  }
}

/** From the top of the page to the first transaction row. */
async function firstRowTop(page: Page): Promise<number> {
  return page.evaluate(() => Math.round(document.querySelector('.txn-row')!.getBoundingClientRect().top + window.scrollY))
}

test('transactions: with More filters closed the list starts on the first screen, and the filters are one row on desktop', async ({ page }, info) => {
  const phone = info.project.name === 'phone'
  await mockApi(page)
  await page.goto('/transactions?month=2026-09')
  await expect(page.getByText('transactions in September 2026')).toBeVisible()
  await expect(page.getByRole('button', { name: 'More filters' })).toHaveAttribute('aria-expanded', 'false')
  await transactionsFit(page, phone)

  // Before this step the first row was at 1041 px on the phone and 675 px on desktop.
  expect(await firstRowTop(page), 'the first transaction row').toBeLessThan(page.viewportSize()!.height)

  // The heading and its Export button share a row at both widths.
  const heading = (await page.getByRole('heading', { level: 1, name: 'Transactions' }).boundingBox())!
  const exportButton = (await page.getByRole('button', { name: 'Export' }).boundingBox())!
  expect(exportButton.y, 'Export beside the heading').toBeLessThan(heading.y + heading.height)
  expect(exportButton.x).toBeGreaterThan(heading.x + heading.width - 1)

  if (!phone) {
    const boxes = await Promise.all(
      [
        page.getByRole('combobox', { name: 'Category' }),
        page.getByRole('combobox', { name: 'Account' }),
        page.getByRole('combobox', { name: 'Period' }),
        page.getByRole('button', { name: 'More filters' }),
      ].map(async (control) => (await control.boundingBox())!),
    )
    const bottoms = boxes.map((box) => Math.round(box.y + box.height))
    expect(new Set(bottoms).size, `one row: ${bottoms.join(', ')}`).toBe(1)
    // Side by side, none under its neighbour (a select as wide as its longest option once reached under the next).
    for (let i = 1; i < boxes.length; i++) {
      expect(boxes[i].x, 'starts after the control before it').toBeGreaterThanOrEqual(boxes[i - 1].x + boxes[i - 1].width)
    }
  }
})

test('transactions: More filters open, empty and then with two filters set, fits', async ({ page }, info) => {
  const phone = info.project.name === 'phone'
  await mockApi(page, RECEIPT_SEARCH)
  await page.goto('/transactions?month=2026-09')
  await expect(page.getByText('transactions in September 2026')).toBeVisible()
  await page.getByRole('button', { name: 'More filters' }).click()
  const panel = page.getByRole('group', { name: 'More filters' })
  await expect(panel.getByRole('searchbox', { name: 'Receipt words' })).toBeVisible()
  await transactionsFit(page, phone)

  await page.goto('/transactions?month=2026-09&receipt=dishwsr&tax=marked&span=year')
  await expect(page.getByText('On its receipt:').first()).toBeVisible()
  await expect(page.getByRole('button', { name: 'More filters · 2' })).toHaveAttribute('aria-expanded', 'true')
  await expect(panel.getByRole('button', { name: 'Clear words' })).toBeVisible()
  await transactionsFit(page, phone)
  // Everything of the panel is inside its box.
  const box = (await panel.boundingBox())!
  for (const control of await panel.locator('select, input, button, p').all()) {
    const inner = (await control.boundingBox())!
    expect(inner.x, 'inside the panel').toBeGreaterThanOrEqual(box.x)
    expect(inner.x + inner.width, 'inside the panel').toBeLessThanOrEqual(box.x + box.width + 1)
  }
})

for (const marked of [3, 0]) {
  test(`transactions: the Export menu open, ${marked === 0 ? 'with nothing marked for the year' : 'with marked transactions'}, fits`, async ({ page }, info) => {
    const phone = info.project.name === 'phone'
    await mockApi(page, { [MARKED_2026]: { items: [], page: 0, size: 1, total: marked } })
    await page.goto('/transactions?month=2026-09')
    await expect(page.getByText('transactions in September 2026')).toBeVisible()
    const button = page.getByRole('button', { name: 'Export' })
    await button.click()
    const menu = page.getByRole('menu', { name: 'Export' })
    const items = menu.getByRole('menuitem')
    await expect(items).toHaveCount(2)
    if (marked === 0) {
      await expect(menu.getByText('No transactions marked for 2026')).toHaveCount(2)
    } else {
      await expect(items.first()).toHaveAttribute('href', '/api/tax/export?year=2026')
    }
    await expect(items.first()).toBeFocused()
    await expect(page.getByText('This is not tax software.')).toBeVisible()
    await transactionsFit(page, phone)

    // The menu's box, its sentence included, is on the screen and under its button.
    const width = page.viewportSize()!.width
    const pop = (await page.locator('.export-menu-pop').boundingBox())!
    const anchor = (await button.boundingBox())!
    expect(pop.x, 'the menu starts on the screen').toBeGreaterThanOrEqual(0)
    expect(pop.x + pop.width, 'the menu ends on the screen').toBeLessThanOrEqual(width)
    expect(pop.y).toBeGreaterThanOrEqual(anchor.y + anchor.height)
    for (const item of await items.all()) {
      expect((await item.boundingBox())!.height, 'a menu item is a 44 px target').toBeGreaterThanOrEqual(MIN_TARGET)
    }

    await page.keyboard.press('ArrowDown')
    await expect(items.nth(1)).toBeFocused()
    await page.keyboard.press('Escape')
    await expect(menu).toHaveCount(0)
    await expect(button).toBeFocused()
  })
}

// ---- step 10-24: "← Back to conversation" on a page a chat citation opened ----

/** Each citation target, with the state that makes its title longest. */
const CITED = [
  {
    name: 'a total’s transactions',
    path: `/drill?month=2026-09&bucket=EXPENSE&categoryId=${GROCERIES}&label=${encodeURIComponent('Groceries spending · September 2026, with a label long enough to wrap twice')}&expect=-477.94&chat=7-1`,
    ready: 'add up to',
  },
  { name: 'an alert', path: '/alerts?month=2026-09&chat=7-1', ready: 'Why this alert' },
  { name: 'a series', path: '/recurring?series=3%3ASPOTIFY+USA&chat=7-1', ready: 'See its charges' },
]

for (const theme of ['dark', 'light'] as const) {
  for (const cited of CITED) {
    test(`back to conversation: above the title of ${cited.name}, the title still on the first screen (${theme})`, async ({ page }, info) => {
      await page.addInitScript((t) => localStorage.setItem('finalysis.theme', t), theme)
      await mockApi(page)
      await page.goto(cited.path)
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await expect(page.getByText(cited.ready, { exact: false }).first()).toBeVisible()

      const back = page.getByRole('link', { name: 'Back to conversation' })
      await expect(back).toBeVisible()
      await expect(back).toHaveAttribute('href', '/chat/7#answer-7-1')
      const link = (await back.boundingBox())!
      const title = (await page.getByRole('heading', { level: 1 }).boundingBox())!
      const bar = (await page.locator('.top-bar').boundingBox())!
      const view = page.viewportSize()!
      expect(link.y, 'under the top bar').toBeGreaterThanOrEqual(bar.y + bar.height)
      expect(link.y + link.height, 'above the title').toBeLessThanOrEqual(title.y + 1)
      expect(title.y + title.height, 'the title is on the first screen').toBeLessThanOrEqual(view.height)
      expect(link.x).toBeGreaterThanOrEqual(0)
      expect(link.x + link.width).toBeLessThanOrEqual(view.width)
      expect(link.height, 'a 44 px target').toBeGreaterThanOrEqual(MIN_TARGET - 0.5)
      expect(await lowContrast(page, '.back-to-conversation a', 4.5), 'text contrast').toEqual([])
      await fitsAt375(page, info.project.name === 'phone')

      // By keyboard: Tab reaches it after the top bar's controls, and the focus ring shows.
      for (let i = 0; i < 12 && !(await back.evaluate((a) => a === document.activeElement)); i++) {
        await page.keyboard.press('Tab')
      }
      await expect(back).toBeFocused()
      const ring = await back.evaluate((a) => {
        const style = getComputedStyle(a)
        return { style: style.outlineStyle, width: parseFloat(style.outlineWidth) }
      })
      expect(ring.style, 'a visible focus ring').toBe('solid')
      expect(ring.width).toBeGreaterThanOrEqual(2)
    })
  }
}

test('back to conversation: the link returns to the answer, shown under the top bar, and the page has none without ?chat=', async ({ page }) => {
  // Six answers, so the fifth is below the first screen until the page scrolls to it.
  const long = {
    ...conversation,
    turns: [1, 2, 3, 4, 5, 6].map((turn) => ({ ...conversation.turns[0], turn })),
  }
  await mockApi(page, { '/api/chat/conversations/7': long })
  await page.goto('/recurring')
  await expect(page.getByText('See its charges').first()).toBeVisible()
  await expect(page.getByRole('link', { name: 'Back to conversation' })).toHaveCount(0)

  await page.goto('/recurring?series=3%3ASPOTIFY+USA&chat=7-5')
  await page.getByRole('link', { name: 'Back to conversation' }).click()
  await expect(page).toHaveURL(/\/chat\/7#answer-7-5$/)
  const answer = page.locator('#answer-7-5')
  await expect(answer).toBeFocused()
  await expect(answer).toBeInViewport()
  await expect.poll(() => page.evaluate(() => window.scrollY), 'the page scrolled down to it').toBeGreaterThan(200)
  const bar = (await page.locator('.top-bar').boundingBox())!
  const box = (await answer.boundingBox())!
  expect(box.y, 'clear of the top bar').toBeGreaterThanOrEqual(bar.y + bar.height)
  expect(box.y, 'in the upper half of the screen').toBeLessThan(page.viewportSize()!.height / 2)
  await expect(page.getByRole('link', { name: 'Back to conversation' })).toHaveCount(0)
  await noHorizontalScroll(page)

  // The browser's back button is the browser's: it returns to the page the link was on.
  await page.goBack()
  await expect(page).toHaveURL(/\/recurring\?series=3%3ASPOTIFY\+USA&chat=7-5$/)
  await expect(page.getByRole('link', { name: 'Back to conversation' })).toBeVisible()
})
