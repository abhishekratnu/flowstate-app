import { time } from '../lib/format'
import type { Undo, UndoItem } from '../lib/types'

const WORDS: Record<UndoItem['state'], string> = {
  cant: 'can’t undo', pending: 'to do', sending: 'sending', done: 'undone', failed: 'failed', unknown: 'outcome unknown',
}

/** What undoing a run will do, or how far it has got. */
export function UndoPanel({ undo, busy, onConfirm, onCancel, onDecide }: {
  undo: Undo
  busy: boolean
  onConfirm: () => void
  onCancel: () => void
  onDecide: (action: number, decision: 'send-again' | 'done') => void
}) {
  const requests = undo.items.filter((i) => i.state === 'pending').length
  return (
    <section aria-label="Undo">
      <h2>Undo</h2>
      <p className="help">
        {undo.status === null ? 'These are sent from the top down. Nothing is sent until you confirm.'
          : undo.status === 'done' ? 'Everything that could be undone has been.'
            : undo.status === 'stopped' ? 'Stopped. The requests after this one have not been sent.' : 'Working…'}
      </p>
      <ol className="undo-list">
        {undo.items.map((item) => (
          <li key={`${item.node}:${item.item}`}>
            <p>
              <code>{item.node}</code>{item.item >= 0 && ` (item ${item.item + 1})`}
              {' '}<span className={`undo-state ${item.state}`}>{WORDS[item.state]}</span>
            </p>
            {item.method && <code className="address">{item.method} {item.url}</code>}
            {item.body !== null && <code className="address">{item.body}</code>}
            {item.note && <p className={item.state === 'failed' || item.state === 'unknown' ? 'wrong-text' : 'muted'}>{item.note}</p>}
            {undo.status === 'stopped' && item.id !== null && (item.state === 'failed' || item.state === 'unknown') && (
              <p className="undo-choices">
                {item.state === 'unknown' && <span className="help">Look in the other system, then say which it was.</span>}
                <button disabled={busy} onClick={() => onDecide(item.id!, 'done')}>
                  {item.state === 'unknown' ? 'It happened' : 'Mark as done by hand'}
                </button>
                <button disabled={busy} onClick={() => onDecide(item.id!, 'send-again')}>
                  {item.state === 'unknown' ? 'Send again' : 'Try again'}
                </button>
              </p>
            )}
          </li>
        ))}
      </ol>
      {undo.status === null && (
        <p className="undo-choices">
          <button className="primary" disabled={busy || requests === 0} onClick={onConfirm}>
            Undo {requests} {requests === 1 ? 'request' : 'requests'}
          </button>
          <button onClick={onCancel}>Cancel</button>
        </p>
      )}
      {undo.record.length > 0 && (
        <>
          <h3>Record</h3>
          {undo.record.map((line, i) => (
            <p key={i} className="muted">{time(line.at)}, {line.who}: {line.what}</p>
          ))}
        </>
      )}
    </section>
  )
}
