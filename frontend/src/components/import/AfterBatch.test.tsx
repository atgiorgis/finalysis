import '@testing-library/jest-dom/vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { AfterImport as Setting, VaultStatus } from '../../api'
import { fixtures } from '../../test/fixtures'
import { VaultContext } from '../../vault/VaultContext'
import AfterBatch from './AfterBatch'
import type { OriginalFile, PickedFile } from './fileHandles'

/**
 * The one question after a batch about every imported file's original (docs/plans/phase-10.md §22.3): the single
 * import's choices (docs/plans/phase-8.md §7), asked once for all the files.
 */

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

function vaultStatus(storage: 'VAULT' | 'PLAIN'): VaultStatus {
  return { ...fixtures.statusOff.vault, storage, state: 'UNLOCKED', setUp: storage === 'VAULT' }
}

/** A synthetic file with a handle like Chromium's, whose removal is recorded. */
function withHandle(name: string, removed: string[]): PickedFile {
  const file = new File(['OFXHEADER:100'], name)
  const handle: OriginalFile = {
    name,
    getFile: async () => file,
    requestPermission: async () => 'granted',
    remove: async () => {
      removed.push(name)
    },
  }
  return { file, handle }
}

function setup(setting: Setting, files: PickedFile[], storage: 'VAULT' | 'PLAIN' = 'VAULT', keep?: (url: string) => Response) {
  const writes: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/imports/settings') {
        return Response.json({ afterImport: setting })
      }
      writes.push(`${init?.method} ${url}`)
      return keep ? keep(url) : Response.json({ statementId: 0, fileKept: true })
    }),
  )
  render(
    <VaultContext.Provider value={{ status: vaultStatus(storage), lock: async () => {}, refresh: async () => {} }}>
      <AfterBatch files={files.map((picked, i) => ({ statementId: 31 + i, picked }))} />
    </VaultContext.Provider>,
  )
  return writes
}

test('asked once for all the files: keeping copies sends each file to its own statement', async () => {
  const user = userEvent.setup()
  const removed: string[] = []
  const writes = setup('ASK', [withHandle('a.ofx', removed), withHandle('b.ofx', removed), withHandle('c.ofx', removed)])

  expect(await screen.findByRole('heading', { name: 'The 3 imported files' })).toBeInTheDocument()
  await user.click(screen.getByRole('button', { name: 'Keep copies in the vault' }))

  expect(await screen.findByText('3 copies are kept in the vault, encrypted with your data.')).toBeInTheDocument()
  expect(writes).toEqual(['PUT /api/statements/31/file', 'PUT /api/statements/32/file', 'PUT /api/statements/33/file'])
  expect(removed).toEqual([])
  expect(screen.queryByRole('button', { name: 'Leave them' })).not.toBeInTheDocument()
})

test('deleting the originals asks once, names the files, and says which ones the browser can’t delete', async () => {
  const user = userEvent.setup()
  const removed: string[] = []
  const plain: PickedFile = { file: new File(['x'], 'no-handle.csv'), handle: null }
  setup('ASK', [withHandle('a.ofx', removed), plain, withHandle('c.ofx', removed)])

  await user.click(await screen.findByRole('button', { name: 'Delete the originals' }))
  const confirm = screen.getByRole('group', { name: 'Delete the originals' })
  expect(confirm).toHaveTextContent('This deletes 2 files from your disk permanently')
  expect(confirm).toHaveTextContent('(a.ofx, c.ofx)')
  expect(screen.getByText(/can’t delete 1 of the files/)).toHaveTextContent('Delete it yourself (and empty the Trash): no-handle.csv')
  expect(removed).toEqual([])

  await user.click(screen.getByRole('button', { name: 'Delete them permanently' }))
  expect(await screen.findByText('Deleted 2 files from your disk.')).toBeInTheDocument()
  expect(removed).toEqual(['a.ofx', 'c.ofx'])
})

test('a KEEP default is applied once without asking; a copy that fails is named, the others are kept', async () => {
  const removed: string[] = []
  const writes = setup('KEEP', [withHandle('a.ofx', removed), withHandle('b.ofx', removed)], 'VAULT', (url) =>
    url === '/api/statements/32/file'
      ? Response.json({ status: 507, detail: 'The vault is full' }, { status: 507 })
      : Response.json({ statementId: 31, fileKept: true }),
  )

  expect(await screen.findByText('1 copy is kept in the vault, encrypted with your data.')).toBeInTheDocument()
  expect(screen.getByRole('alert')).toHaveTextContent('1 copy wasn’t kept:b.ofx: The vault is full')
  await waitFor(() => expect(writes).toHaveLength(2))
  expect(screen.queryByRole('button', { name: 'Keep copies in the vault' })).not.toBeInTheDocument()
})

test('with the vault off there is nowhere to keep copies; leaving them is one click', async () => {
  const user = userEvent.setup()
  const writes = setup('ASK', [{ file: new File(['x'], 'a.csv'), handle: null }], 'PLAIN')

  expect(await screen.findByRole('heading', { name: 'The 1 imported file' })).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Keep copies in the vault' })).not.toBeInTheDocument()
  expect(screen.getByText('Keeping copies needs the encrypted vault, which is off here.')).toBeInTheDocument()
  await user.click(screen.getByRole('button', { name: 'Leave them' }))
  expect(screen.getByText('The files are left where they are.')).toBeInTheDocument()
  expect(writes).toEqual([])
})
