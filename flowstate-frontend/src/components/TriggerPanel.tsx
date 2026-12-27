import { Check, Copy, Radio, Webhook } from 'lucide-react'
import { useState } from 'react'
import { parseBody } from '../lib/expressions'
import { time } from '../lib/format'
import type { Catalog, Problem, Sample, Summary } from '../lib/types'
import { DataTree } from './DataTree'

/** The webhook's address and secret, and the sample event the rest of the editor works with. */
export function TriggerPanel({ hookPath, connector, secretEnv, catalog, problems, sample, onFailure, others = [], onChange, onListen, onSaveSample }: {
  hookPath: string
  connector: string | null
  secretEnv: string | null
  catalog: Catalog
  problems: Problem[]
  sample: Sample
  onFailure?: number | null
  /** the other workflows */
  others?: Summary[]
  onChange: (change: { connector?: string; secretEnv?: string | null; onFailure?: number | null }) => void
  onListen: (on: boolean) => void
  onSaveSample: (body: string) => Promise<void>
}) {
  const [copied, setCopied] = useState(false)
  const [typed, setTyped] = useState<string | null>(null)
  const address = window.location.origin + hookPath
  const connectors = Object.keys(catalog.webhookSecrets)
  const secrets = catalog.webhookSecrets[connector ?? ''] ?? []
  const listening = sample.listeningUntil !== null

  const copy = async () => {
    await navigator.clipboard.writeText(address)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <aside className="panel" aria-label="Trigger settings">
      <header className="panel-head">
        <span className="tile"><Webhook size={17} aria-hidden /></span>
        <div>
          <h2>Webhook</h2>
          <p className="muted">Another system sends an event here and the steps run.</p>
        </div>
      </header>

      {problems.map((p) => <p key={p.message} className="wrong-text" role="alert">{p.message}</p>)}

      <div className="field">
        <label htmlFor="address">Address</label>
        <div className="joined">
          <input id="address" className="code" readOnly value={address} onFocus={(e) => e.target.select()} />
          <button className="icon" aria-label="Copy address" onClick={() => void copy()}>
            {copied ? <Check size={16} /> : <Copy size={16} />}
          </button>
        </div>
        <p className="help">It answers only while the workflow is on, or while you listen for a test event.</p>
      </div>

      {(connectors.length > 1 || !connectors.includes(connector ?? '')) && (
        <div className="field">
          <label htmlFor="connector">Sender</label>
          <select id="connector" value={connector ?? ''} onChange={(e) => onChange({ connector: e.target.value })}>
            {!connectors.includes(connector ?? '') && <option value={connector ?? ''}>{connector ?? 'Choose…'}</option>}
            {connectors.map((name) => <option key={name}>{name}</option>)}
          </select>
        </div>
      )}

      <div className="field">
        <label htmlFor="secret">Signing secret</label>
        <select id="secret" value={secretEnv ?? ''} onChange={(e) => onChange({ secretEnv: e.target.value || null })}>
          <option value="">Choose…</option>
          {[...new Set([...secrets, ...(secretEnv ? [secretEnv] : [])])].map((name) => <option key={name}>{name}</option>)}
        </select>
        <p className="help">
          {secrets.length > 0
            ? 'The server variable holding the secret you share with the sender. Its value is never shown here.'
            : 'The server has none yet. Add a variable whose name ends in _WEBHOOK_SECRET to .env, as the README describes, and restart.'}
        </p>
      </div>

      <div className="field">
        <label htmlFor="on-failure">If a run fails, start</label>
        <select id="on-failure" value={onFailure ?? ''}
          onChange={(e) => onChange({ onFailure: e.target.value ? Number(e.target.value) : null })}>
          <option value="">Nothing</option>
          {others.map((w) => <option key={w.id} value={w.id}>{w.name}{w.enabled ? '' : ' (off)'}</option>)}
        </select>
        <p className="help">
          It must be switched on. It receives <code>workflow</code>, <code>runId</code> and <code>errors</code> as its event.
        </p>
      </div>

      <section>
        <h3>Sample event</h3>
        <p className="help">Used to pick data and to test. Capture a real one, or type one in.</p>
        {listening ? (
          <div className="listening" role="status">
            <Radio size={16} aria-hidden /> Waiting for an event until {time(sample.listeningUntil)}
            <button className="quiet" onClick={() => onListen(false)}>Stop</button>
          </div>
        ) : (
          <button onClick={() => onListen(true)}><Radio size={15} /> Listen for an event</button>
        )}
        {sample.body !== null && typed === null && (
          <>
            <p className="muted">From {time(sample.receivedAt)}</p>
            <DataTree name="event" value={parseBody(sample.body)} path={['trigger', 'body']} open />
          </>
        )}
        {typed === null ? (
          <button className="quiet" onClick={() => setTyped(sample.body ?? '{\n  "email": "ada@example.com"\n}')}>
            {sample.body === null ? 'Type one in' : 'Edit'}
          </button>
        ) : (
          <>
            <textarea className="code" aria-label="Sample event" rows={8} value={typed} spellCheck={false}
              onChange={(e) => setTyped(e.target.value)} />
            {typeof parseBody(typed) === 'string' && typed !== '' && (
              <p className="help">This is not JSON, so steps will see it as one piece of text.</p>
            )}
            <div className="row">
              <button onClick={() => void onSaveSample(typed).then(() => setTyped(null), () => undefined)}>Use this sample</button>
              <button className="quiet" onClick={() => setTyped(null)}>Cancel</button>
            </div>
          </>
        )}
      </section>
    </aside>
  )
}
