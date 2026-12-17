import { useEffect, useRef, useState } from 'react'
import { imports, type AfterImport as AfterImportSetting } from '../../api'
import { SHORT_NAME } from '../../brand'
import { hasVault, useVault } from '../../vault/VaultContext'
import { canDelete, deleteOriginal, type PickedFile } from './fileHandles'
import { plural } from './importText'

type Choice = 'KEEP' | 'DELETE' | 'BOTH' | 'LEAVE'

interface Failure {
  name: string
  message: string
}

/**
 * After a batch (docs/plans/phase-10.md §22.3): the single import's question about the statement file
 * (docs/plans/phase-8.md §7), asked once for every file the batch imported. The Settings default is applied once;
 * deleting the originals always asks first, once, since it is permanent. A file the browser gave no handle to can't be
 * deleted by the app, and the user is told which.
 */
export default function AfterBatch({ files }: { files: { statementId: number; picked: PickedFile }[] }) {
  const { status } = useVault()
  const vault = hasVault(status)
  const deletable = files.filter((f) => canDelete(f.picked.handle))
  const notDeletable = files.filter((f) => !canDelete(f.picked.handle))
  const [setting, setSetting] = useState<AfterImportSetting | null>(null)
  const [busy, setBusy] = useState(false)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [kept, setKept] = useState<{ done: string[]; failed: Failure[] } | 'no-vault' | null>(null)
  const [deleted, setDeleted] = useState<{ done: string[]; denied: string[]; failed: Failure[] } | null>(null)
  const [left, setLeft] = useState(false)
  const applied = useRef(false)

  useEffect(() => {
    imports
      .settings()
      .then((read) => setSetting(read.afterImport))
      .catch(() => setSetting('ASK'))
  }, [])

  async function keepAll() {
    const done: string[] = []
    const failed: Failure[] = []
    for (const file of files) {
      try {
        await imports.keepFile(file.statementId, file.picked.file)
        done.push(file.picked.file.name)
      } catch (e) {
        failed.push({ name: file.picked.file.name, message: (e as Error).message })
      }
    }
    setKept({ done, failed })
  }

  async function deleteAll() {
    const done: string[] = []
    const denied: string[] = []
    const failed: Failure[] = []
    for (const file of deletable) {
      const name = file.picked.file.name
      try {
        const result = file.picked.handle ? await deleteOriginal(file.picked.handle) : 'unsupported'
        ;(result === 'deleted' ? done : denied).push(name)
      } catch (e) {
        failed.push({ name, message: (e as Error).message })
      }
    }
    setDeleted({ done, denied, failed })
  }

  async function choose(choice: Choice) {
    setBusy(true)
    if (choice === 'KEEP' || choice === 'BOTH') {
      if (vault) {
        await keepAll()
      } else {
        setKept('no-vault')
      }
    }
    if (choice === 'DELETE' || choice === 'BOTH') {
      setConfirmDelete(true)
    }
    if (choice === 'LEAVE') {
      setLeft(true)
    }
    setBusy(false)
  }

  // A default other than ASK is applied once, as soon as it is known; deleting still waits for the confirmation.
  useEffect(() => {
    if (!setting || setting === 'ASK' || applied.current) {
      return
    }
    applied.current = true
    void choose(setting)
  }, [setting])

  const asked = setting === 'ASK' && !confirmDelete && kept === null && deleted === null && !left
  const names = (list: { picked: PickedFile }[]) => list.map((f) => f.picked.file.name).join(', ')
  return (
    <section className="after-import after-batch" aria-labelledby="after-batch-title">
      <h3 id="after-batch-title">The {plural(files.length, 'imported file')}</h3>
      {setting === null && <p className="muted">…</p>}
      {asked && (
        <>
          <p>What should happen to the statement files now that they are imported? One answer for all of them.</p>
          <div className="after-import-choices">
            {vault && (
              <button type="button" className="button-secondary" disabled={busy} onClick={() => void choose('KEEP')}>
                Keep copies in the vault
              </button>
            )}
            <button type="button" className="button-secondary" disabled={busy} onClick={() => void choose('DELETE')}>
              Delete the originals
            </button>
            {vault && (
              <button type="button" className="button-secondary" disabled={busy} onClick={() => void choose('BOTH')}>
                Both
              </button>
            )}
            <button type="button" className="button-secondary" disabled={busy} onClick={() => void choose('LEAVE')}>
              Leave them
            </button>
          </div>
          {!vault && <p className="muted">Keeping copies needs the encrypted vault, which is off here.</p>}
        </>
      )}
      {kept === 'no-vault' && (
        <p role="alert" className="error">
          The copies weren’t kept: keeping a copy needs the encrypted vault, which is off here.
        </p>
      )}
      {kept && kept !== 'no-vault' && kept.done.length > 0 && (
        <p role="status">
          {plural(kept.done.length, 'copy is', 'copies are')} kept in the vault, encrypted with your data.
        </p>
      )}
      {kept && kept !== 'no-vault' && kept.failed.length > 0 && (
        <div role="alert" className="error">
          <p>{plural(kept.failed.length, 'copy wasn’t', 'copies weren’t')} kept:</p>
          <ul>
            {kept.failed.map((f) => (
              <li key={f.name}>
                {f.name}: {f.message}
              </li>
            ))}
          </ul>
        </div>
      )}
      {confirmDelete && !deleted && deletable.length > 0 && (
        <div className="after-import-confirm" role="group" aria-label="Delete the originals">
          <p>
            This deletes {plural(deletable.length, 'file')} from your disk <strong>permanently</strong>: they don’t go
            to the Trash. ({names(deletable)})
          </p>
          <div className="after-import-choices">
            <button
              type="button"
              className="button-danger"
              disabled={busy}
              onClick={() => {
                setBusy(true)
                void deleteAll().finally(() => setBusy(false))
              }}
            >
              Delete them permanently
            </button>
            <button
              type="button"
              className="button-secondary"
              disabled={busy}
              onClick={() => {
                setConfirmDelete(false)
                setLeft(true)
              }}
            >
              Keep the originals
            </button>
          </div>
        </div>
      )}
      {confirmDelete && notDeletable.length > 0 && (
        <p role="status">
          This browser can’t delete {plural(notDeletable.length, 'of the files', 'of the files')} for {SHORT_NAME}.
          Delete {notDeletable.length === 1 ? 'it' : 'them'} yourself (and empty the Trash): {names(notDeletable)}
        </p>
      )}
      {deleted && deleted.done.length > 0 && <p role="status">Deleted {plural(deleted.done.length, 'file')} from your disk.</p>}
      {deleted && deleted.denied.length > 0 && (
        <p role="alert" className="error">
          The browser didn’t allow it; still on your disk: {deleted.denied.join(', ')}. Delete them yourself.
        </p>
      )}
      {deleted && deleted.failed.length > 0 && (
        <div role="alert" className="error">
          <p>Couldn’t be deleted:</p>
          <ul>
            {deleted.failed.map((f) => (
              <li key={f.name}>
                {f.name}: {f.message}
              </li>
            ))}
          </ul>
        </div>
      )}
      {left && kept === null && deleted === null && <p role="status">The files are left where they are.</p>}
    </section>
  )
}
