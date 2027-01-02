import { Check, Copy, Radio } from 'lucide-react'
import { useState } from 'react'
import { parseBody } from '../lib/expressions'
import { time } from '../lib/format'
import { browserZone, exampleEvent, receivesEvents, timeZones, TRIGGERS } from '../lib/triggers'
import type { Catalog, Problem, Sample, Summary, Trigger, TriggerType } from '../lib/types'
import { TriggerIcon } from './Canvas'
import { DataTree } from './DataTree'

/** What starts the workflow, and the sample event the rest of the editor works with. */
export function TriggerPanel({ trigger = { type: 'webhook' }, hookPath, connector, secretEnv, catalog, problems, sample, onFailure, others = [], onChange, onListen, onSaveSample }: {
  trigger?: Trigger
  hookPath: string
  connector: string | null
  secretEnv: string | null
  catalog: Catalog
  problems: Problem[]
  sample: Sample
  onFailure?: number | null
  /** the other workflows */
  others?: Summary[]
  onChange: (change: { connector?: string; secretEnv?: string | null; onFailure?: number | null; trigger?: Trigger }) => void
  onListen: (on: boolean) => void
  onSaveSample: (body: string, event?: string) => Promise<void>
}) {
  const [copied, setCopied] = useState(false)
  const [typed, setTyped] = useState<string | null>(null)
  const address = window.location.origin + hookPath
  const connectors = Object.keys(catalog.webhookSecrets)
  const secrets = catalog.webhookSecrets[connector ?? ''] ?? []
  const listening = sample.listeningUntil !== null
  const apps = catalog.appTriggers ?? []
  const app = apps.find((a) => a.app === connector) ?? apps[0]
  const [typedEvent, setTypedEvent] = useState('')
  const eventOfTyped = trigger.type === 'app' ? (typedEvent || sample.event || trigger.events?.[0] || app?.events[0]?.id) : undefined

  const choose = (type: TriggerType) => onChange({
    trigger: type === 'schedule'
      ? { type, cron: trigger.cron ?? '0 9 * * *', timeZone: trigger.timeZone ?? browserZone() }
      : { type },
    ...(type === 'app' ? { connector: app?.app, secretEnv: null } : {}),
  })

  const toggle = (event: string, on: boolean) => {
    const events = on ? [...(trigger.events ?? []), event] : (trigger.events ?? []).filter((e) => e !== event)
    onChange({ trigger: { type: 'app', events } })
  }

  const copy = async () => {
    await navigator.clipboard.writeText(address)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <aside className="panel" aria-label="Trigger settings">
      <header className="panel-head">
        <span className="tile"><TriggerIcon type={trigger.type} /></span>
        <div>
          <h2>{TRIGGERS[trigger.type].label}</h2>
          <p className="muted">{trigger.type === 'webhook'
            ? 'Another system sends an event here and the steps run.'
            : `${TRIGGERS[trigger.type].summary}.`}</p>
        </div>
      </header>

      {problems.map((p) => <p key={p.message} className="wrong-text" role="alert">{p.message}</p>)}

      <div className="field">
        <label htmlFor="starts">Starts</label>
        <select id="starts" value={trigger.type} onChange={(e) => choose(e.target.value as TriggerType)}>
          {Object.entries(TRIGGERS).filter(([type]) => type !== 'app' || apps.length > 0 || trigger.type === 'app')
            .map(([type, { label }]) => <option key={type} value={type}>{label}</option>)}
        </select>
      </div>

      {trigger.type === 'schedule' && (
        <>
          <div className="field">
            <label htmlFor="cron">When</label>
            <input id="cron" className="code" value={trigger.cron ?? ''} spellCheck={false}
              onChange={(e) => onChange({ trigger: { ...trigger, cron: e.target.value } })} />
            <p className="help">
              Minute, hour, day of month, month, day of week. <code>0 9 * * *</code> is daily at 09:00,{' '}
              <code>*/15 * * * *</code> every 15 minutes, <code>0 9 * * MON-FRI</code> on weekdays.
            </p>
          </div>
          <div className="field">
            <label htmlFor="zone">Time zone</label>
            <input id="zone" list="zones" value={trigger.timeZone ?? ''} spellCheck={false}
              onChange={(e) => onChange({ trigger: { ...trigger, timeZone: e.target.value } })} />
            <datalist id="zones">{timeZones().map((zone) => <option key={zone} value={zone} />)}</datalist>
            <p className="help">It runs only while the workflow is on. Times missed while the server was down give one run.</p>
          </div>
        </>
      )}

      {trigger.type === 'app' && app && (
        <>
          <div className="field">
            <label htmlFor="app">App</label>
            <select id="app" value={app.app} onChange={(e) => onChange({ connector: e.target.value, trigger: { type: 'app' } })}>
              {apps.map((a) => <option key={a.app} value={a.app}>{a.label}</option>)}
            </select>
            <p className="help">
              {app.accounts.length > 0
                ? `Events from ${app.accounts.join(', ')}.`
                : <>Nothing is connected yet. Connect {app.label} under <a href="/connections" target="_blank" rel="noreferrer">Connections</a>.</>}
            </p>
          </div>
          <fieldset className="field events">
            <legend className="label">Events</legend>
            <label className="check">
              <input type="checkbox" checked={!trigger.events?.length}
                onChange={(e) => onChange({ trigger: { type: 'app', events: e.target.checked ? null : [app.events[0]!.id] } })} />
              All events
            </label>
            {!!trigger.events?.length && app.events.map((event) => (
              <label className="check" key={event.id}>
                <input type="checkbox" checked={trigger.events!.includes(event.id)}
                  onChange={(e) => toggle(event.id, e.target.checked)} />
                {event.label}
              </label>
            ))}
            <p className="help">
              It runs only for events that happen while the workflow is on. Steps read which one as{' '}
              <code>{'{{trigger.event}}'}</code>.
            </p>
          </fieldset>
        </>
      )}

      {trigger.type === 'webhook' && (
        <>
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
        </>
      )}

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

      {!receivesEvents(trigger.type) ? (
        <section>
          <h3>What steps receive</h3>
          <p className="help">Each run gets the time it started. Run now runs every step for real.</p>
          <DataTree name="event" value={parseBody(exampleEvent(trigger))} path={['trigger', 'body']} open />
        </section>
      ) : (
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
              <p className="muted">{sample.event && <><code>{sample.event}</code> </>}From {time(sample.receivedAt)}</p>
              <DataTree name="event" value={parseBody(sample.body)} path={['trigger', 'body']} open />
            </>
          )}
          {typed === null ? (
            <button className="quiet" onClick={() => setTyped(sample.body ?? '{\n  "email": "ada@example.com"\n}')}>
              {sample.body === null ? 'Type one in' : 'Edit'}
            </button>
          ) : (
            <>
              {trigger.type === 'app' && app && (
                <select aria-label="Kind of event" value={eventOfTyped} onChange={(e) => setTypedEvent(e.target.value)}>
                  {app.events.map((event) => <option key={event.id} value={event.id}>{event.label}</option>)}
                </select>
              )}
              <textarea className="code" aria-label="Sample event" rows={8} value={typed} spellCheck={false}
                onChange={(e) => setTyped(e.target.value)} />
              {typeof parseBody(typed) === 'string' && typed !== '' && (
                <p className="help">This is not JSON, so steps will see it as one piece of text.</p>
              )}
              <div className="row">
                <button onClick={() => void (eventOfTyped ? onSaveSample(typed, eventOfTyped) : onSaveSample(typed)).then(() => setTyped(null), () => undefined)}>Use this sample</button>
                <button className="quiet" onClick={() => setTyped(null)}>Cancel</button>
              </div>
            </>
          )}
        </section>
      )}
    </aside>
  )
}
