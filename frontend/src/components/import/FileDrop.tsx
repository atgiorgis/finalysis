import { useEffect, useId, useRef, useState } from 'react'
import { formatBytes } from '../../format'
import {
  canPickWithHandle,
  handleFromDrop,
  handlesFromDrop,
  pickManyWithHandle,
  type PickedFile,
} from './fileHandles'
import { ACCEPTED, ACCEPTED_TEXT, MAX_BATCH, PRIVACY_LINE } from './importText'

/**
 * Statement files, dropped anywhere on the Import page or chosen. One file is the single import: its name and size
 * are shown before the import, as before. Several at once, or any file while a batch is listed (`many`), go to
 * `onFiles` for the batch import (docs/plans/phase-10.md §22.2). The format is judged by the API, so a file it can't
 * read gets its own answer. Where the browser offers it (Chromium), a file comes with a handle to the original, so the
 * app can delete it after the import if the user asks (docs/plans/phase-8.md §7); elsewhere the plain file input is
 * used.
 */
export default function FileDrop({
  file,
  onFile,
  onFiles,
  many = false,
  disabled = false,
}: {
  file: PickedFile | null
  onFile: (picked: PickedFile | null) => void
  /** Several files, or one while a batch is listed. */
  onFiles: (picked: PickedFile[]) => void
  /** A batch is listed: every file joins it, a single one too. */
  many?: boolean
  /** While a batch runs, nothing more is taken. */
  disabled?: boolean
}) {
  const inputId = useId()
  const [over, setOver] = useState(false)
  const [pickError, setPickError] = useState<string | null>(null)
  /** Counts the choices, so a handle that arrives late attaches only to the file it belongs to. */
  const choice = useRef(0)

  /** One file, shown at once; a dropped file's handle, when there is one, joins it a moment later. */
  function takeOne(chosen: File, handle?: Promise<PickedFile['handle']>) {
    const mine = ++choice.current
    onFile({ file: chosen, handle: null })
    void handle?.then((found) => {
      if (found && choice.current === mine) {
        onFile({ file: chosen, handle: found })
      }
    })
  }

  function takeDrop(transfer: DataTransfer) {
    const files = Array.from(transfer.files ?? [])
    if (files.length === 0) {
      return
    }
    if (files.length === 1 && !many) {
      // Asked for during the drop event itself, as the API requires.
      takeOne(files[0], handleFromDrop(transfer.items))
      return
    }
    choice.current++
    const handles = handlesFromDrop(transfer.items, files.length)
    void handles.then((found) => onFiles(files.map((dropped, i) => ({ file: dropped, handle: found[i] }))))
  }

  function takeInput(files: FileList | null) {
    const chosen = Array.from(files ?? [])
    if (chosen.length === 1 && !many) {
      takeOne(chosen[0])
    } else if (chosen.length > 0) {
      choice.current++
      onFiles(chosen.map((picked) => ({ file: picked, handle: null })))
    }
  }

  // The whole page is the drop target while this control is on it. The latest handlers are read through a ref, so
  // the listeners are attached once.
  const drop = useRef(takeDrop)
  drop.current = takeDrop
  const off = useRef(disabled)
  off.current = disabled
  useEffect(() => {
    const carriesFiles = (event: DragEvent) =>
      !!event.dataTransfer && (Array.from(event.dataTransfer.types ?? []).includes('Files') || event.dataTransfer.files?.length > 0)
    const onDragOver = (event: DragEvent) => {
      if (carriesFiles(event)) {
        event.preventDefault() // otherwise the browser opens the file instead of dropping it here
        setOver(!off.current)
      }
    }
    const onDragLeave = (event: DragEvent) => {
      if (event.relatedTarget === null) {
        setOver(false)
      }
    }
    const onDrop = (event: DragEvent) => {
      if (!carriesFiles(event)) {
        return
      }
      event.preventDefault()
      setOver(false)
      if (!off.current && event.dataTransfer) {
        drop.current(event.dataTransfer)
      }
    }
    window.addEventListener('dragover', onDragOver)
    window.addEventListener('dragleave', onDragLeave)
    window.addEventListener('drop', onDrop)
    return () => {
      window.removeEventListener('dragover', onDragOver)
      window.removeEventListener('dragleave', onDragLeave)
      window.removeEventListener('drop', onDrop)
    }
  }, [])

  async function choose() {
    setPickError(null)
    try {
      const picked = await pickManyWithHandle(ACCEPTED.split(','))
      if (picked.length === 1 && !many) {
        choice.current++
        onFile(picked[0])
      } else if (picked.length > 0) {
        choice.current++
        onFiles(picked)
      }
    } catch (e) {
      setPickError((e as Error).message)
    }
  }

  return (
    <div className="import-file">
      <div className={over ? 'drop-zone drop-zone-over' : 'drop-zone'} data-testid="drop-zone">
        <p>Drop statement files anywhere on this page, or</p>
        {canPickWithHandle() ? (
          <button
            type="button"
            className="button-secondary file-button"
            disabled={disabled}
            onClick={() => void choose()}
          >
            Choose files
          </button>
        ) : (
          <>
            <label htmlFor={inputId} className="button-secondary file-button">
              Choose files
            </label>
            <input
              id={inputId}
              type="file"
              accept={ACCEPTED}
              multiple
              disabled={disabled}
              className="visually-hidden"
              onChange={(e) => {
                takeInput(e.target.files)
                e.target.value = ''
              }}
            />
          </>
        )}
        <p className="muted">{ACCEPTED_TEXT}</p>
        <p className="muted">One file is imported on its own; several at once are listed first, up to {MAX_BATCH}.</p>
      </div>
      <p className="import-privacy" data-testid="privacy-line">
        {PRIVACY_LINE}
      </p>
      {pickError && (
        <p role="alert" className="error">
          {pickError}
        </p>
      )}
      {file && (
        <p className="import-chosen" aria-live="polite">
          <span className="import-file-name">{file.file.name}</span>
          <span className="muted"> · {formatBytes(file.file.size)}</span>
        </p>
      )}
    </div>
  )
}
