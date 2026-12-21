import '@testing-library/jest-dom/vitest'
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { Receipt, Transaction } from '../api'
import { fixtures, receiptListFixture, receiptTextFixture } from '../test/fixtures'
import { renderApp, type Write } from '../test/renderApp'
import { attachedText, TEXT_POLL_MS, textStateText } from './Receipts'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const TXN = fixtures.transactionDetail
const SEPTEMBER = '/api/transactions?from=2026-09-01&to=2026-09-30&page=0&size=50'
const LIST = `/api/transactions/${TXN.id}/receipts`

const [read, reading, blank, failed, pdf, heic] = receiptListFixture.map((r) => ({ ...r, txnId: TXN.id }))
const photo: Receipt = read
const invoice: Receipt = { ...pdf, id: 42 }

const routes = (txn: Transaction, list?: Receipt[]): Record<string, unknown> => ({
  [SEPTEMBER]: fixtures.transactionsPage,
  [`/api/transactions/${TXN.id}`]: txn,
  ...(list ? { [LIST]: list } : {}),
})

async function section() {
  const dialog = await screen.findByRole('dialog', { name: 'TRADER JOE S' })
  return within(within(dialog).getByRole('region', { name: 'Receipts' }))
}

/** A generated file: a few bytes, never a real document. */
const file = (name: string, type: string) => new File([new Uint8Array([1, 2, 3])], name, { type })

test('a transaction without receipts is one line: the count and Attach, which opens files and the camera', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN))
  const s = await section()

  expect(s.getByText('Receipts · none')).toBeInTheDocument()
  expect(requests).not.toContain(LIST)
  const more = s.getByRole('region', { name: 'Receipt details' })
  expect(more).toBeEmptyDOMElement()
  expect(more).toHaveAttribute('aria-live', 'polite')
  const attach = s.getByRole('button', { name: 'Attach' })
  expect(attach).toHaveAttribute('aria-expanded', 'false')
  expect(attach).toHaveAttribute('aria-controls', more.id)
  expect(s.queryByLabelText('Attach files')).not.toBeInTheDocument()

  await user.click(attach)
  expect(s.getByRole('button', { name: 'Close' })).toHaveAttribute('aria-expanded', 'true')
  const files = s.getByLabelText('Attach files')
  expect(files).toHaveAttribute('type', 'file')
  expect(files).toHaveAttribute('multiple')
  expect(files.getAttribute('accept')).toContain('application/pdf')
  const camera = s.getByLabelText('Take a photo')
  expect(camera).toHaveAttribute('capture', 'environment')
  expect(camera).toHaveAttribute('accept', 'image/*')
  expect(
    s.getByText(
      'Receipts are kept in the vault on this computer and are never sent anywhere. Up to 10 per transaction, 10 MB each: JPEG, PNG, HEIC or PDF. The text of an image is read on this computer, by macOS.',
    ),
  ).toBeInTheDocument()
})

test('a transaction with receipts shows the count and the list; an image opens in the viewer, a PDF is only a download', async () => {
  const user = userEvent.setup()
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes({ ...TXN, receiptCount: 2 }, [photo, invoice]))
  const s = await section()

  expect(s.getByText('Receipts · 2')).toBeInTheDocument()
  const items = await s.findAllByRole('listitem')
  expect(s.queryByLabelText('Attach files')).not.toBeInTheDocument()
  expect(items.map((li) => li.querySelector('.receipt-name')?.textContent)).toEqual([
    'IMG_4471.jpgJPEG image · 1.2 MB · added Oct 2, 2026',
    'invoice.pdfPDF · 88.4 KB · added Oct 2, 2026',
  ])
  expect(s.queryByRole('img')).not.toBeInTheDocument()
  await user.click(s.getByRole('button', { name: 'View IMG_4471.jpg' }))
  expect(s.getByRole('img', { name: 'Receipt: IMG_4471.jpg' })).toHaveAttribute('src', `${LIST}/41/file`)
  await user.click(s.getByRole('button', { name: 'Hide IMG_4471.jpg' }))
  expect(s.queryByRole('img')).not.toBeInTheDocument()

  expect(s.queryByRole('button', { name: 'View invoice.pdf' })).not.toBeInTheDocument()
  const download = s.getByRole('link', { name: 'Download invoice.pdf' })
  expect(download).toHaveAttribute('href', `${LIST}/42/file`)
  expect(download).toHaveAttribute('download')
})

test('attaching sends each file by itself; what was stored is listed and a refusal is said in the API’s words', async () => {
  const user = userEvent.setup()
  const { writes, requests } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes(TXN), (w: Write) => {
    const sent = (w.body as FormData).get('file') as File
    return sent.name === 'page.jpg'
      ? Response.json(
          { type: 'urn:finalysis:problem:unsupported-receipt', detail: 'Receipts are JPEG, PNG or HEIC images, or PDFs. This file is none of those.' },
          { status: 415 },
        )
      : Response.json({ ...photo, name: sent.name }, { status: 201 })
  })
  const s = await section()
  const listReads = () => requests.filter((r) => r === SEPTEMBER).length
  const before = listReads()

  await user.click(s.getByRole('button', { name: 'Attach' }))
  await user.upload(s.getByLabelText('Attach files'), [file('IMG_4471.jpg', 'image/jpeg'), file('page.jpg', 'image/jpeg')])

  expect(await s.findByRole('status')).toHaveTextContent('1 receipt attached.')
  expect(s.getByRole('alert')).toHaveTextContent(
    'page.jpg was not attached: Receipts are JPEG, PNG or HEIC images, or PDFs. This file is none of those.',
  )
  expect(writes.map((w) => `${w.method} ${w.url}`)).toEqual([`POST ${LIST}`, `POST ${LIST}`])
  expect(writes.map((w) => ((w.body as FormData).get('file') as File).name)).toEqual(['IMG_4471.jpg', 'page.jpg'])
  expect(s.getAllByRole('listitem')).toHaveLength(1)
  expect(s.getByText('Receipts · 1')).toBeInTheDocument()
  await vi.waitFor(() => expect(listReads()).toBeGreaterThan(before))
})

test('deleting a receipt asks first, then deletes it and says its file went too', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(
    `/transactions?month=2026-09&txn=${TXN.id}`,
    routes({ ...TXN, receiptCount: 1 }, [photo]),
    (w: Write) => (w.method === 'DELETE' ? new Response(null, { status: 204 }) : undefined),
  )
  const s = await section()

  await user.click(await s.findByRole('button', { name: 'Delete IMG_4471.jpg' }))
  const confirm = within(s.getByRole('alertdialog', { name: 'Delete IMG_4471.jpg?' }))
  expect(confirm.getByText('Delete this receipt? Its file is deleted from the vault and can’t be brought back.')).toBeInTheDocument()
  await user.click(confirm.getByRole('button', { name: 'Cancel' }))
  expect(writes).toEqual([])

  await user.click(s.getByRole('button', { name: 'Delete IMG_4471.jpg' }))
  await user.click(within(s.getByRole('alertdialog')).getByRole('button', { name: 'Delete receipt' }))

  expect(writes).toEqual([{ method: 'DELETE', url: `${LIST}/41`, body: undefined }])
  expect(await s.findByRole('status')).toHaveTextContent('IMG_4471.jpg was deleted, and its file with it.')
  expect(s.getByText('Receipts · none')).toBeInTheDocument()
  expect(s.queryByRole('listitem')).not.toBeInTheDocument()
})

test('the sentence for what was attached', () => {
  expect(attachedText(['a.jpg', 'b.pdf'], [])).toBe('2 receipts attached.')
  expect(attachedText([], ['x was not attached: too large'])).toBe('x was not attached: too large')
})

// ------------------------------------------------------------------ the text of a receipt (step 10-19)

const item = (s: Awaited<ReturnType<typeof section>>, name: string) =>
  within(s.getAllByRole('listitem').find((li) => li.querySelector('.receipt-name')?.textContent?.startsWith(name)) as HTMLElement)

test('under each receipt: reading, read, no text found, failed with its reason, and a PDF that says it is not read', async () => {
  const { requests } = renderApp(
    `/transactions?month=2026-09&txn=${TXN.id}`,
    routes({ ...TXN, receiptCount: 5 }, [read, { ...reading, textState: 'NO_TEXT' }, blank, failed, pdf]),
  )
  const s = await section()
  await s.findAllByRole('listitem')

  expect(item(s, 'IMG_4471.jpg').getByText('Text read')).toBeInTheDocument()
  expect(item(s, 'blank-back').getByText('No text found')).toBeInTheDocument()
  expect(item(s, 'IMG_4473.jpg').getByText('Couldn’t read its text. Reading took too long and was stopped.')).toBeInTheDocument()
  expect(item(s, 'invoice.pdf').getByText('PDF receipts aren\'t read yet; only images are.')).toBeInTheDocument()

  // Only a read receipt has text to show, and only a failed one can be tried again.
  expect(s.getAllByRole('button', { name: /^Show the text of/ })).toHaveLength(1)
  expect(s.getAllByRole('button', { name: /^Try reading/ })).toHaveLength(1)
  expect(item(s, 'invoice.pdf').queryByRole('button', { name: /Try reading/ })).not.toBeInTheDocument()
  // The text is not asked for until its block is opened, and nothing here is about search.
  expect(requests.filter((r) => r.endsWith('/text'))).toEqual([])
  expect(s.queryByText(/search/i)).not.toBeInTheDocument()
})

test('the text stays closed until asked for; opened, it is fetched once, shown as read, and can be copied', async () => {
  const user = userEvent.setup()
  const { requests } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, {
    ...routes({ ...TXN, receiptCount: 1 }, [read]),
    [`${LIST}/41/text`]: receiptTextFixture,
  })
  const s = await section()
  const show = await s.findByRole('button', { name: 'Show the text of IMG_4471.jpg' })

  expect(show).toHaveAttribute('aria-expanded', 'false')
  expect(s.queryByText(/CORNER MARKET/)).not.toBeInTheDocument()
  expect(document.body.textContent).not.toContain('OAT MILK')

  await user.click(show)
  const block = within(await s.findByRole('region', { name: 'Text of IMG_4471.jpg' }))
  const text = await block.findByText(/CORNER MARKET 0412/)
  expect(text.tagName).toBe('PRE')
  expect(text.textContent).toBe(receiptTextFixture.text)
  expect(s.getByRole('button', { name: 'Hide the text of IMG_4471.jpg' })).toHaveAttribute('aria-expanded', 'true')
  expect(
    block.getByText(
      'Read on this computer on Oct 2, 2026, 15:04 by macOS Vision, revision 3 (macOS 14.8.7). It may contain mistakes, and it is never sent anywhere.',
    ),
  ).toBeInTheDocument()

  await user.click(block.getByRole('button', { name: 'Copy the text of IMG_4471.jpg' }))
  expect(await navigator.clipboard.readText()).toBe(receiptTextFixture.text)
  expect(block.getByRole('status')).toHaveTextContent('Copied.')

  await user.click(s.getByRole('button', { name: 'Hide the text of IMG_4471.jpg' }))
  expect(s.queryByText(/CORNER MARKET/)).not.toBeInTheDocument()
  await user.click(s.getByRole('button', { name: 'Show the text of IMG_4471.jpg' }))
  expect(await s.findByText(/CORNER MARKET 0412/)).toBeInTheDocument()
  expect(requests.filter((r) => r === `${LIST}/41/text`)).toHaveLength(1)
  // Kept in the component only.
  expect(JSON.stringify({ ...localStorage }) + JSON.stringify({ ...sessionStorage })).not.toContain('CORNER')
})

test('Try again asks for another reading of a failed receipt and shows where it stands now', async () => {
  const user = userEvent.setup()
  const { writes } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes({ ...TXN, receiptCount: 1 }, [failed]), (w: Write) =>
    w.method === 'POST' ? Response.json({ ...failed, textState: 'NO_TEXT', textNote: null, textRetryable: false }) : undefined,
  )
  const s = await section()

  await user.click(await s.findByRole('button', { name: 'Try reading IMG_4473.jpg again' }))

  expect(await s.findByText('No text found')).toBeInTheDocument()
  expect(writes).toEqual([{ method: 'POST', url: `${LIST}/44/text/retry`, body: undefined }])
  expect(s.queryByRole('button', { name: /Try reading/ })).not.toBeInTheDocument()
})

test('while a receipt is being read the list is read again, and no more once it is read', async () => {
  let reads = 0
  const { requests } = renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, {
    ...routes({ ...TXN, receiptCount: 1 }),
    [LIST]: () => Response.json([reads++ === 0 ? reading : { ...reading, textState: 'READ' }]),
  })
  const s = await section()

  const status = await s.findByText('Reading its text…')
  expect(status).toHaveAttribute('role', 'status')
  expect(s.queryByRole('button', { name: /Show the text/ })).not.toBeInTheDocument()

  expect(await s.findByText('Text read', undefined, { timeout: TEXT_POLL_MS * 2 })).toBeInTheDocument()
  expect(s.getByRole('button', { name: 'Show the text of IMG_4472.jpg' })).toBeInTheDocument()
  const listReads = () => requests.filter((r) => r === LIST).length
  expect(listReads()).toBe(2)
  await new Promise((done) => setTimeout(done, TEXT_POLL_MS + 300))
  expect(listReads()).toBe(2)
}, 15000)

test('a HEIC with a preview opens in the viewer through its preview and still downloads as the HEIC; one without is only a download', async () => {
  const user = userEvent.setup()
  const bare: Receipt = { ...heic, id: 47, name: 'IMG_0002.HEIC', hasPreview: false, shownInline: false }
  renderApp(`/transactions?month=2026-09&txn=${TXN.id}`, routes({ ...TXN, receiptCount: 2 }, [heic, bare]))
  const s = await section()

  await user.click(await s.findByRole('button', { name: 'View IMG_0001.HEIC' }))
  expect(s.getByRole('img', { name: 'Receipt: IMG_0001.HEIC' })).toHaveAttribute('src', `${LIST}/46/file?preview=true`)
  expect(s.getByRole('link', { name: 'Download IMG_0001.HEIC' })).toHaveAttribute('href', `${LIST}/46/file`)

  expect(s.queryByRole('button', { name: 'View IMG_0002.HEIC' })).not.toBeInTheDocument()
  expect(s.getByRole('link', { name: 'Download IMG_0002.HEIC' })).toHaveAttribute('href', `${LIST}/47/file`)
  await waitFor(() => expect(s.getAllByText('Text read')).toHaveLength(2))
})

test('the words for each text state', () => {
  expect(textStateText({ textState: 'PENDING', textNote: null })).toBe('Reading its text…')
  expect(textStateText({ textState: 'READ', textNote: null })).toBe('Text read')
  expect(textStateText({ textState: 'NO_TEXT', textNote: null })).toBe('No text found')
  expect(textStateText({ textState: 'FAILED', textNote: 'The text reader stopped without an answer.' })).toBe(
    'Couldn’t read its text. The text reader stopped without an answer.',
  )
  expect(textStateText({ textState: 'FAILED', textNote: null })).toBe('Couldn’t read its text.')
  expect(textStateText({ textState: 'NOT_READ', textNote: 'Not read: it needs a Mac.' })).toBe('Not read: it needs a Mac.')
  expect(textStateText({ textState: 'NOT_READ', textNote: null })).toBe('Not read')
})
