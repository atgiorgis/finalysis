/**
 * API fixtures captured from the sample data with AI off (`npm run capture-fixtures`, docs/plans/phase-7.md §6.1),
 * typed against api.ts. `typed` checks each file's structure at compile time (`npm test` runs `tsc` first): a field
 * the type requires but the JSON lacks, or a field of the wrong type, fails the build. JSON imports give enum values
 * as plain strings, so string unions are compared as strings.
 */
import type {
  Account,
  AlertListResponse,
  Category,
  CategoryTotalsResponse,
  CoverageMonthsResponse,
  CoverageResponse,
  DashboardDetails,
  DashboardResponse,
  DrillDownResponse,
  Receipt,
  ReceiptStorage,
  ReceiptText,
  McpCallsPage,
  McpRefusalsPage,
  McpStatus,
  McpSummary,
  MerchantTotalsResponse,
  MonthlyTotalsResponse,
  RecurringChargesResponse,
  CategorizationRun,
  ImportPreview,
  ImportSummary,
  ReviewQueueResponse,
  StatementDeleteResult,
  StatementDetail,
  StatementListItem,
  StatusResponse,
  Transaction,
  TransactionPage,
  TrendsResponse,
  UncategorizedMerchantsPage,
  UnparsedUpload,
} from '../api'
import accounts from './fixtures/accounts.json' with { type: 'json' }
import accountCreated from './fixtures/account-created.json' with { type: 'json' }
import importAlreadyImported from './fixtures/import-already-imported.json' with { type: 'json' }
import importMappingMismatch from './fixtures/import-mapping-mismatch.json' with { type: 'json' }
import importMappingRequired from './fixtures/import-mapping-required.json' with { type: 'json' }
import importNeedsReview from './fixtures/import-needs-review.json' with { type: 'json' }
import importParseError from './fixtures/import-parse-error.json' with { type: 'json' }
import importPreviewCard from './fixtures/import-preview-card.json' with { type: 'json' }
import categorizationRunOff from './fixtures/categorization-run-off.json' with { type: 'json' }
import importPreviewCsv from './fixtures/import-preview-csv.json' with { type: 'json' }
import importSummary from './fixtures/import-summary.json' with { type: 'json' }
import importUnparsed from './fixtures/import-unparsed.json' with { type: 'json' }
import importUnparsedScan from './fixtures/import-unparsed-scan.json' with { type: 'json' }
import reviewQueueCandidates from './fixtures/review-queue-candidates.json' with { type: 'json' }
import reviewQueueCompeting from './fixtures/review-queue-competing.json' with { type: 'json' }
import reviewQueuePossibleMatch from './fixtures/review-queue-possible-match.json' with { type: 'json' }
import statementDeleted from './fixtures/statement-deleted.json' with { type: 'json' }
import statementDetail from './fixtures/statement-detail.json' with { type: 'json' }
import statementsAccount1 from './fixtures/statements-account-1.json' with { type: 'json' }
import statementsAccount2 from './fixtures/statements-account-2.json' with { type: 'json' }
import statementsAccount3 from './fixtures/statements-account-3.json' with { type: 'json' }
import statementsAccount4 from './fixtures/statements-account-4.json' with { type: 'json' }
import statementsAccount5 from './fixtures/statements-account-5.json' with { type: 'json' }
import statementsFixtureChecking from './fixtures/statements-fixture-checking.json' with { type: 'json' }
import transactionsStatement from './fixtures/transactions-statement.json' with { type: 'json' }
import alertsAll from './fixtures/alerts-all.json' with { type: 'json' }
import categoriesAll from './fixtures/analytics-categories.json' with { type: 'json' }
import categoriesCompleteMonth from './fixtures/analytics-categories-complete-month.json' with { type: 'json' }
import drillDownTopCategory from './fixtures/analytics-drilldown-top-category.json' with { type: 'json' }
import merchantsCompleteMonth from './fixtures/analytics-merchants-complete-month.json' with { type: 'json' }
import months from './fixtures/analytics-months.json' with { type: 'json' }
import recurringAll from './fixtures/analytics-recurring-all.json' with { type: 'json' }
import trendsCompleteMonth from './fixtures/analytics-trends-complete-month.json' with { type: 'json' }
import trendsTopCategory from './fixtures/analytics-trends-top-category.json' with { type: 'json' }
import categories from './fixtures/categories.json' with { type: 'json' }
import chatConversations from './fixtures/chat-conversations.json' with { type: 'json' }
import coverage from './fixtures/coverage.json' with { type: 'json' }
import coverageMonths from './fixtures/coverage-months.json' with { type: 'json' }
import dashboardCompleteMonth from './fixtures/dashboard-complete-month.json' with { type: 'json' }
import dashboardLatest from './fixtures/dashboard-latest.json' with { type: 'json' }
import detailsCategory from './fixtures/details-category.json' with { type: 'json' }
import detailsIncome from './fixtures/details-income.json' with { type: 'json' }
import detailsOtherMember from './fixtures/details-other-member.json' with { type: 'json' }
import drillDownCategory from './fixtures/drilldown-category.json' with { type: 'json' }
import drillDownIncome from './fixtures/drilldown-income.json' with { type: 'json' }
import drillDownOtherMember from './fixtures/drilldown-other-member.json' with { type: 'json' }
import reviewQueue from './fixtures/review-queue.json' with { type: 'json' }
import statusOff from './fixtures/status-off.json' with { type: 'json' }
import transactionDetail from './fixtures/transaction-detail.json' with { type: 'json' }
import transactionsPage from './fixtures/transactions-page.json' with { type: 'json' }
import transactionsUncategorized from './fixtures/transactions-uncategorized.json' with { type: 'json' }

/** `T` with every string literal widened to `string`, as a JSON import types it. */
type Widen<T> = T extends string
  ? string
  : T extends number
    ? number
    : T extends boolean
      ? boolean
      : T extends null | undefined
        ? T
        : T extends readonly (infer U)[]
          ? Widen<U>[]
          : T extends object
            ? { [K in keyof T]: Widen<T[K]> }
            : T

function typed<T>(json: Widen<T>): T {
  return json as unknown as T
}

/** An RFC 9457 problem as the API returns it, with the members import problems add. */
export interface ProblemBody {
  type: string
  title: string
  status: number
  detail: string
  instance: string
  statementId?: number
  line?: number
  preview?: ImportPreview
}

export const fixtures = {
  statusOff: typed<StatusResponse>(statusOff),
  coverage: typed<CoverageResponse>(coverage),
  /** The month picker's read: April 2026 (partial: the travel card starts on the 4th) to October 2026 (partial). */
  coverageMonths: typed<CoverageMonthsResponse>(coverageMonths),
  accounts: typed<Account[]>(accounts),
  categories: typed<Category[]>(categories),
  months: typed<MonthlyTotalsResponse>(months),
  categoriesAll: typed<CategoryTotalsResponse>(categoriesAll),
  categoriesCompleteMonth: typed<CategoryTotalsResponse>(categoriesCompleteMonth),
  merchantsCompleteMonth: typed<MerchantTotalsResponse>(merchantsCompleteMonth),
  trendsCompleteMonth: typed<TrendsResponse>(trendsCompleteMonth),
  trendsTopCategory: typed<TrendsResponse>(trendsTopCategory),
  drillDownTopCategory: typed<DrillDownResponse>(drillDownTopCategory),
  recurringAll: typed<RecurringChargesResponse>(recurringAll),
  alertsAll: typed<AlertListResponse>(alertsAll),
  transactionsPage: typed<TransactionPage>(transactionsPage),
  transactionsUncategorized: typed<TransactionPage>(transactionsUncategorized),
  transactionDetail: typed<Transaction>(transactionDetail),
  reviewQueue: typed<ReviewQueueResponse>(reviewQueue),
  chatConversations: chatConversations,
  /** September 2026, complete: seven slices with Other (Health, Subscriptions), alerts, recurring. */
  dashboardCompleteMonth: typed<DashboardResponse>(dashboardCompleteMonth),
  /** October 2026, partial with no txns yet: no slices, three partial-coverage flags. */
  dashboardLatest: typed<DashboardResponse>(dashboardLatest),
  /** September's Groceries panel (the second slice) and the first page of its rows: 8, below the average. */
  detailsCategory: typed<DashboardDetails>(detailsCategory),
  drillDownCategory: typed<DrillDownResponse>(drillDownCategory),
  /** September's Health panel, one of Other's members: 1 row, above the average. */
  detailsOtherMember: typed<DashboardDetails>(detailsOtherMember),
  drillDownOtherMember: typed<DrillDownResponse>(drillDownOtherMember),
  /** September's income panel: 2 rows, no merchants, no share. */
  detailsIncome: typed<DashboardDetails>(detailsIncome),
  drillDownIncome: typed<DrillDownResponse>(drillDownIncome),

  // The Import page (step 7d): the sample accounts' statements, then an import pass on new "Fixture Bank" accounts.
  /** Each sample account's statements, by account id, as `GET /api/accounts/{id}/statements` returns them. */
  statementsByAccount: {
    1: typed<StatementListItem[]>(statementsAccount1),
    2: typed<StatementListItem[]>(statementsAccount2),
    3: typed<StatementListItem[]>(statementsAccount3),
    4: typed<StatementListItem[]>(statementsAccount4),
    5: typed<StatementListItem[]>(statementsAccount5),
  } as Record<number, StatementListItem[]>,
  accountCreated: typed<Account>(accountCreated),
  /** 422: the account has no CSV mapping (no preview in the problem). */
  importMappingRequired: typed<ProblemBody>(importMappingRequired),
  /** The preview the page then reads: headers, first rows and the suggested mapping. */
  importPreviewCsv: typed<ImportPreview>(importPreviewCsv),
  /** A card CSV whose sign the suggester guessed (INVERTED): it comes with one row read both ways (step 7e). */
  importPreviewCard: typed<ImportPreview>(importPreviewCard),
  /** `POST /api/categorization/run` with AI off, after the import pass: rules only (step 7e). */
  categorizationRunOff: typed<CategorizationRun>(categorizationRunOff),
  /** 201: a CSV with balances that check out, no warnings. */
  importSummary: typed<ImportSummary>(importSummary),
  /** 201: NEEDS_REVIEW with "reconciliation failed" warnings. */
  importNeedsReview: typed<ImportSummary>(importNeedsReview),
  /** 409: the same file again. */
  importAlreadyImported: typed<ProblemBody>(importAlreadyImported),
  /** 422: another layout than the account's mapping; the preview without rows. */
  importMappingMismatch: typed<ProblemBody>(importMappingMismatch),
  /** 422: a PDF layout recognized but not read yet. */
  importParseError: typed<ProblemBody>(importParseError),
  /** 202: an unrecognized PDF, and a scan. */
  importUnparsed: typed<UnparsedUpload>(importUnparsed),
  importUnparsedScan: typed<UnparsedUpload>(importUnparsedScan),
  /** The queue with a candidate group, then with a competing candidate, then with a possible match. */
  reviewQueueCandidates: typed<ReviewQueueResponse>(reviewQueueCandidates),
  reviewQueueCompeting: typed<ReviewQueueResponse>(reviewQueueCompeting),
  reviewQueuePossibleMatch: typed<ReviewQueueResponse>(reviewQueuePossibleMatch),
  statementDeleted: typed<StatementDeleteResult>(statementDeleted),
  statementsFixtureChecking: typed<StatementListItem[]>(statementsFixtureChecking),
  statementDetail: typed<StatementDetail>(statementDetail),
  /** `GET /api/transactions?statementId=` for the fixture checking statement. */
  transactionsStatement: typed<TransactionPage>(transactionsStatement),
}

/** `GET /api/categorization/pending` with nothing waiting (hand-written: the sample data is all categorized). */
export const pendingFixture = { uncategorized: 0, waitingForAi: 0 }

/** `GET /api/transactions/uncategorized-merchants` with nothing to review, as the sample data has it. */
export const noMerchantGroupsFixture = { items: [], page: 0, size: 50, total: 0, transactions: 0 }

/** `GET /api/transactions/uncategorized-merchants` for these groups, most transactions first as the API orders them. */
export function merchantGroupsFixture(
  groups: { merchant: string | null; count: number; firstDate?: string; lastDate?: string }[],
): UncategorizedMerchantsPage {
  return {
    items: groups.map((g) => ({
      merchant: g.merchant,
      count: g.count,
      firstDate: g.firstDate ?? '2026-09-30',
      lastDate: g.lastDate ?? g.firstDate ?? '2026-09-30',
    })),
    page: 0,
    size: 50,
    total: groups.length,
    transactions: groups.map((g) => g.count).reduce((a, b) => a + b, 0),
  }
}

/** `GET /api/chat/usage` with nothing spent and the default caps (hand-written: the capture runs with AI off). */
export const usageFixture = {
  day: '2026-10-23',
  spentToday: '0.000000',
  maxTurnCost: '0.15',
  maxDailyCost: '1.00',
  resetsAt: '2026-10-24T00:00:00-04:00',
  month: '2026-10',
  spentThisMonth: '0.000000',
  questionsThisMonth: 0,
  selfHosted: {
    state: null,
    minutesRunning: null,
    hourlyRate: null,
    estimatedCost: null,
    line: null,
    reason: 'Start and Stop need the aws profile (Cloud credentials).',
  },
}

/** `GET /api/selfhost` without the aws profile (the backend's own wording). */
export const selfHostFixture = {
  controls: false,
  reason: 'Start and Stop need the aws profile (Cloud credentials).',
  state: null,
  progress: null,
  instanceType: null,
  minutesRunning: null,
  hourlyRate: null,
  estimatedCost: null,
  line: null,
  storageNote: null,
  note: null,
}

/**
 * A `fetch` stub that answers GETs from `routes` by path (query ignored unless a key includes one); anything else
 * is a 404 problem, so a test notices a read it didn't expect.
 */
export function fetchFrom(routes: Record<string, unknown>) {
  return async (input: string | URL | Request): Promise<Response> => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url
    const path = url.split('?')[0]
    const body = routes[url] ?? routes[path]
    if (body === undefined) {
      return Response.json({ type: 'not-found', detail: `no fixture for ${url}` }, { status: 404 })
    }
    // A function answers each request itself: a status that changes during a test, a 423, a 429 with Retry-After.
    if (typeof body === 'function') {
      return (body as (url: string) => Response | Promise<Response>)(url)
    }
    return Response.json(body)
  }
}

/** `GET /api/mcp/status` as it is by default: allowed, off, nothing called or refused (hand-written). */
export const mcpOffFixture: McpStatus = {
  allowed: true,
  enabled: false,
  enabledAt: null,
  endpoint: '/mcp',
  address: 'http://127.0.0.1:8080/mcp',
  lastCallAt: null,
  refusedSinceSeen: 0,
}

/** The server on, with a call made and three requests refused since the list was last opened. */
export const mcpOnFixture: McpStatus = {
  ...mcpOffFixture,
  enabled: true,
  enabledAt: '2026-10-20T09:15:00-04:00',
  lastCallAt: '2026-10-23T14:05:31.25-04:00',
  refusedSinceSeen: 3,
}

/** `GET /api/mcp/calls`: made-up calls of two made-up clients, one without a name, one with long arguments. */
export const mcpCallsFixture: McpCallsPage = {
  clientNameIs: 'SELF_REPORTED',
  page: 1,
  pages: 3,
  size: 50,
  total: 124,
  previousPage: null,
  nextPage: 2,
  calls: [
    {
      id: 41,
      calledAt: '2026-10-23T14:05:31.25-04:00',
      clientName: 'example-coding-assistant/2.1 (darwin; arm64) a-long-client-name-that-has-to-wrap-on-a-phone',
      tool: 'search_transactions',
      arguments: `{"query":"${'coffee and groceries near the office '.repeat(12)}","from":"2026-08","to":"2026-10"}`,
      argumentsCut: true,
      status: 'OK',
      resultBytes: 7412,
      embeddingRequest: true,
    },
    {
      id: 40,
      calledAt: '2026-10-23T14:05:02-04:00',
      clientName: null,
      tool: 'get_month_totals',
      arguments: '{"nope":1}',
      argumentsCut: false,
      status: 'INVALID_ARGUMENTS',
      resultBytes: 1,
      embeddingRequest: false,
    },
    {
      id: 39,
      calledAt: '2026-10-22T08:00:00-04:00',
      clientName: 'example-cli/0.9',
      tool: 'get_data_coverage',
      arguments: '{}',
      argumentsCut: false,
      status: 'OK',
      resultBytes: 512,
      embeddingRequest: false,
    },
  ],
}

export const mcpSummaryFixture: McpSummary = {
  clientNameIs: 'SELF_REPORTED',
  day: '2026-10-23',
  callsToday: 2,
  callsLast30Days: 124,
  clients: [
    {
      clientName: 'example-coding-assistant/2.1 (darwin; arm64) a-long-client-name-that-has-to-wrap-on-a-phone',
      callsToday: 1,
      callsLast30Days: 1100,
    },
    { clientName: 'example-cli/0.9', callsToday: 0, callsLast30Days: 23 },
    { clientName: null, callsToday: 1, callsLast30Days: 1 },
  ],
  tools: ['get_data_coverage', 'get_month_totals', 'search_transactions'],
  lastCallAt: '2026-10-23T14:05:31.25-04:00',
}

/** `GET /api/mcp/refusals`: one of each reason. */
export const mcpRefusalsFixture: McpRefusalsPage = {
  clientNameIs: 'SELF_REPORTED',
  page: 1,
  pages: 2,
  size: 50,
  total: 56,
  previousPage: null,
  nextPage: 2,
  kept: 1000,
  refusals: [
    { id: 6, refusedAt: '2026-10-23T13:00:05-04:00', reason: 'WRONG_TOKEN', clientName: 'example-cli/0.9' },
    { id: 5, refusedAt: '2026-10-23T12:00:04-04:00', reason: 'LOCKED', clientName: 'example-cli/0.9' },
    { id: 4, refusedAt: '2026-10-23T11:00:03-04:00', reason: 'ORIGIN', clientName: 'Mozilla/5.0 (a browser)' },
    { id: 3, refusedAt: '2026-10-23T10:00:02-04:00', reason: 'NOT_LOCAL', clientName: null },
    { id: 2, refusedAt: '2026-10-23T09:00:01-04:00', reason: 'OFF', clientName: 'example-cli/0.9' },
    { id: 1, refusedAt: '2026-10-22T09:00:00-04:00', reason: 'HOST', clientName: 'Mozilla/5.0 (a browser)' },
  ],
}

/**
 * `GET /api/transactions/{id}/receipts` with every text state (step 10-19; hand-written, a made-up shop): being
 * read, read, nothing found, failed, a PDF that is not read, and a HEIC with its preview.
 */
const receiptBase: Receipt = {
  id: 41,
  txnId: 0,
  name: 'IMG_4471.jpg',
  kind: 'JPEG',
  sizeBytes: 1258291,
  size: '1.2 MB',
  shownInline: true,
  createdAt: '2026-10-02T15:04:05Z',
  hasPreview: false,
  textState: 'READ',
  textNote: null,
  textRetryable: false,
  textReadAt: '2026-10-02T15:04:09Z',
  textReader: 'macOS Vision, revision 3 (macOS 14.8.7)',
}
export const receiptListFixture: Receipt[] = [
  receiptBase,
  { ...receiptBase, id: 42, name: 'IMG_4472.jpg', textState: 'PENDING', textReadAt: null, textReader: null },
  { ...receiptBase, id: 43, name: 'blank-back-of-the-receipt.png', kind: 'PNG', size: '310.0 KB', textState: 'NO_TEXT' },
  {
    ...receiptBase,
    id: 44,
    name: 'IMG_4473.jpg',
    textState: 'FAILED',
    textNote: 'Reading took too long and was stopped.',
    textRetryable: true,
    textReadAt: null,
    textReader: null,
  },
  {
    ...receiptBase,
    id: 45,
    name: 'invoice.pdf',
    kind: 'PDF',
    size: '88.4 KB',
    shownInline: false,
    textState: 'NOT_READ',
    textNote: 'PDF receipts aren\'t read yet; only images are.',
    textReadAt: null,
    textReader: null,
  },
  { ...receiptBase, id: 46, name: 'IMG_0001.HEIC', kind: 'HEIC', size: '640.2 KB', hasPreview: true },
]

/** `GET .../receipts/41/text`: what was read from the first one. */
export const receiptTextFixture: ReceiptText = {
  receiptId: 41,
  state: 'READ',
  text: 'CORNER MARKET 0412\n2025-03-14 10:42\nOAT MILK 1L\n4.29\nSOURDOUGH LOAF\n6.50\nTOTAL\n10.79\nTHANK YOU',
  readAt: '2026-10-02T15:04:09Z',
  reader: 'macOS Vision, revision 3 (macOS 14.8.7)',
}

/** `GET /api/receipts/storage` with the vault on: a made-up volume. */
export const receiptStorageFixture: ReceiptStorage = {
  vault: true,
  totalBytes: 5368709120,
  total: '5.0 GB',
  usedBytes: 1288490188,
  used: '1.2 GB',
  freeBytes: 4080218932,
  free: '3.8 GB',
  receiptCount: 12,
  receiptsBytes: 8493465,
  receipts: '8.1 MB',
}
