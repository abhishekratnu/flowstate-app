import { ArrowLeft, KeyRound, LogIn, Trash2 } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router'
import { Notice, Status } from '../components/bits'
import { api, ApiError } from '../lib/api'
import { leave } from '../lib/leave'
import { freeName } from '../lib/names'
import type { ConnectableApp, Connection } from '../lib/types'
import { describe, useLoad } from '../lib/useLoad'

const FAILURES: Record<string, string> = {
  denied: 'The app did not allow the connection. Nothing was changed.',
  expired: 'That sign-in took too long or was already used. Start again.',
  refused: 'The app did not accept the request. Check its client ID, secret and registered address on the server.',
  name: 'Another connection got that name in the meantime. Choose another.',
  none: 'No account of yours has the app installed. Install it, then connect again. Organisations can only be connected by their admins.',
}

/** Accounts at other apps: connect, reconnect, delete. */
export function ConnectionsPage() {
  const { data, error, setError, reload } = useLoad(api.connections, [])
  const [search, setSearch] = useSearchParams()
  const [chosen, setChosen] = useState<ConnectableApp | null>(null)
  const [replacing, setReplacing] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  const failed = search.get('failed')

  /** @returns whether it worked */
  const act = async (action: () => Promise<unknown>) => {
    setBusy(true)
    setError(null)
    setSearch({}, { replace: true })
    try {
      await action()
      await reload()
      return true
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) window.location.assign('/login')
      setError(describe(e))
      return false
    } finally {
      setBusy(false)
    }
  }
  const signIn = (what: Parameters<typeof api.authorize>[0]) => act(async () => leave((await api.authorize(what)).url))

  const remove = (c: Connection) => {
    const uses = c.usedBy.length > 0 ? ` These workflows use it and will fail: ${c.usedBy.join(', ')}.` : ''
    if (window.confirm(`Delete the connection “${c.name}”?${uses} This cannot be undone.`)) {
      void act(() => api.removeConnection(c.id))
    }
  }

  const appOf = (c: Connection) => data?.apps.find((app) => app.id === c.app)

  return (
    <>
      <div className="page-head">
        <h1>Connections</h1>
        {chosen && <button className="quiet end" onClick={() => setChosen(null)}><ArrowLeft size={15} /> All connections</button>}
      </div>
      {search.has('connected') && <div className="notice good" role="status">Connected. Runs that were waiting for it go on by themselves.</div>}
      {search.has('noevents') && <div className="notice" role="status">Steps can use this connection, but its events can only be taken by an admin of the workspace.</div>}
      {failed !== null && <Notice onClose={() => setSearch({}, { replace: true })}>{FAILURES[failed] ?? 'Connecting did not work. Try again.'}</Notice>}
      {error && <Notice onClose={() => setError(null)}>{error}</Notice>}
      {!chosen && <AppsThatSendEvents taken={data?.connections.map((c) => c.name) ?? []}
        onSignIn={(app, name) => void signIn({ app, name })} />}
      {!chosen && <Secrets />}
      {data && !data.ready && (
        <div className="empty">
          <h2>One setting is missing</h2>
          <p>Set <code>FLOWSTATE_ENCRYPTION_KEY</code> on the server and restart it. Keys and tokens are encrypted with it before they are stored.</p>
        </div>
      )}
      {data && !chosen && data.connections.length > 0 && (
        <ul className="list">
          {data.connections.map((c) => (
            <li key={c.id}>
              <span className="list-main">
                {c.name}
                <span className="muted">{appOf(c)?.label ?? c.app} · {c.hosts.join(', ')}</span>
              </span>
              <Status status={c.status} />
              {replacing === c.id ? (
                <KeyForm label={`New key for ${c.name}`} busy={busy} onCancel={() => setReplacing(null)}
                  onSave={async (key) => { if (await act(() => api.replaceKey(c.id, key))) setReplacing(null) }} />
              ) : appOf(c)?.kind === 'oauth2' ? (
                <button className={c.status === 'reconnect_needed' ? 'primary' : ''} disabled={busy || !data.ready}
                  aria-label={`Reconnect ${c.name}`} onClick={() => void signIn({ id: c.id })}><LogIn size={15} /> Reconnect</button>
              ) : (
                <button disabled={busy || !data.ready} aria-label={`Replace key of ${c.name}`}
                  onClick={() => setReplacing(c.id)}><KeyRound size={15} /> Replace key</button>
              )}
              <button className="icon" aria-label={`Delete ${c.name}`} disabled={busy} onClick={() => remove(c)}><Trash2 size={16} /></button>
            </li>
          ))}
        </ul>
      )}
      {data?.ready && !chosen && (
        <section className="add-connection">
          <h2>Connect an account</h2>
          <ul className="list">
            {data.apps.map((app) => (
              <li key={app.id}>
                <button className="choice" onClick={() => setChosen(app)}>
                  <span className="tile">{app.kind === 'oauth2' ? <LogIn size={17} aria-hidden /> : <KeyRound size={17} aria-hidden />}</span>
                  <span>
                    <strong>{app.label}</strong>
                    <span className="muted">{app.kind === 'oauth2' ? 'You sign in at the app and allow access' : 'You paste a key the app gave you'}</span>
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}
      {data && chosen && (
        <NewConnection key={chosen.id} app={chosen} busy={busy} taken={data.connections.map((c) => c.name)}
          onSignIn={(name) => void signIn({ app: chosen.id, name })}
          onKey={async (key) => { if (await act(() => api.addKey({ app: chosen.id, ...key }))) setChosen(null) }} />
      )}
    </>
  )
}

/** The user's own secrets. Only their names ever come back from the server. */
function Secrets() {
  const { data, error, setError, reload } = useLoad(api.secrets, [])
  const [name, setName] = useState('')
  const [value, setValue] = useState('')
  const [busy, setBusy] = useState(false)

  const act = async (action: () => Promise<unknown>) => {
    setBusy(true)
    setError(null)
    try {
      await action()
      await reload()
      return true
    } catch (e) {
      setError(describe(e))
      return false
    } finally {
      setBusy(false)
    }
  }

  const save = async (e: FormEvent) => {
    e.preventDefault()
    if (await act(() => api.saveSecret(name, value))) {
      setName('')
      setValue('')
    }
  }

  return (
    <section className="events-app" aria-label="Secrets">
      <h2>Secrets</h2>
      <p className="help">
        A webhook’s signing secret has a name ending in <code>_WEBHOOK_SECRET</code>. Any other secret can be used in a
        step as <code>{'{{secret.NAME}}'}</code>.
      </p>
      {error && <Notice onClose={() => setError(null)}>{error}</Notice>}
      {data && data.length > 0 && (
        <ul className="list">
          {data.map((saved) => (
            <li key={saved}>
              <span className="list-main">{saved}</span>
              <button className="icon" aria-label={`Delete secret ${saved}`} disabled={busy}
                onClick={() => window.confirm(`Delete the secret “${saved}”? Workflows using it will fail.`)
                  && void act(() => api.removeSecret(saved))}>
                <Trash2 size={16} />
              </button>
            </li>
          ))}
        </ul>
      )}
      <form className="row" onSubmit={(e) => void save(e)}>
        <input className="code" required aria-label="Secret name" placeholder="NAME" value={name} spellCheck={false}
          pattern="[A-Z][A-Z0-9_]{0,63}" title="Capital letters, digits and _"
          onChange={(e) => setName(e.target.value.toUpperCase())} />
        <input type="password" autoComplete="off" required aria-label="Secret value" placeholder="Value" value={value}
          onChange={(e) => setValue(e.target.value)} />
        <button disabled={busy}>Save secret</button>
      </form>
    </section>
  )
}

/** Apps installed on the user's account there, whose events can start workflows. */
function AppsThatSendEvents({ taken, onSignIn }: { taken: string[]; onSignIn: (app: string, name: string) => void }) {
  const { data, error, setError, reload } = useLoad(api.installations, [])
  const [busy, setBusy] = useState(false)

  const act = async (action: () => Promise<unknown>) => {
    setBusy(true)
    setError(null)
    try {
      await action()
      await reload()
    } catch (e) {
      setError(describe(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      {error && <Notice onClose={() => setError(null)}>{error}</Notice>}
      {data?.apps.map((app) => (
        <section className="events-app" key={app.id} aria-label={`${app.label} events`}>
          <h2>{app.label} events</h2>
          {app.installations.length > 0 && (
            <ul className="list">
              {app.installations.map((i) => (
                <li key={i.id}>
                  <span className="list-main">{i.account}{i.suspended && <span className="muted">Suspended on {app.label}</span>}</span>
                  <button className="icon" aria-label={`Disconnect ${i.account}`} disabled={busy}
                    onClick={() => window.confirm(`Stop taking events from “${i.account}”?`) && void act(() => api.disconnect(i.id))}>
                    <Trash2 size={16} />
                  </button>
                </li>
              ))}
            </ul>
          )}
          {app.missing.length > 0 ? (
            <>
              <p className="wrong-text">Set these on the server first: {app.missing.map((m) => <code key={m}>{m} </code>)}</p>
              <p className="help">Register the app with callback <code>{app.callback}</code> and webhook <code>{app.eventsUrl}</code>.</p>
            </>
          ) : (
            <button className="primary" disabled={busy} onClick={() => app.connects
              ? onSignIn(app.id, freeName(app.label, taken))
              : void act(async () => leave((await api.install(app.id)).url))}>
              <LogIn size={15} /> Connect {app.label}
            </button>
          )}
        </section>
      ))}
    </>
  )
}

function KeyForm({ label, busy, onSave, onCancel }: {
  label: string; busy: boolean; onSave: (key: string) => Promise<void>; onCancel: () => void
}) {
  const [key, setKey] = useState('')
  return (
    <form className="row" onSubmit={(e) => {
      e.preventDefault()
      void onSave(key)
    }}>
      <input type="password" autoComplete="off" required autoFocus aria-label={label} placeholder="New key" value={key}
        onChange={(e) => setKey(e.target.value)} />
      <button className="primary" disabled={busy}>Save key</button>
      <button type="button" className="quiet" onClick={onCancel}>Cancel</button>
    </form>
  )
}

function NewConnection({ app, taken, busy, onSignIn, onKey }: {
  app: ConnectableApp; taken: string[]; busy: boolean
  onSignIn: (name: string) => void
  onKey: (key: { name: string; key: string; hosts?: string[]; header?: string; prefix?: string }) => Promise<void>
}) {
  const [name, setName] = useState(() => freeName(app.kind === 'oauth2' ? app.label : 'My API', taken))
  const [key, setKey] = useState('')
  const [hosts, setHosts] = useState('')
  const [header, setHeader] = useState('Authorization')
  const [prefix, setPrefix] = useState('Bearer ')
  const signsIn = app.kind === 'oauth2'
  const asksHosts = !signsIn && app.hosts.length === 0

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (signsIn) return onSignIn(name)
    void onKey({
      name, key,
      ...(asksHosts ? { hosts: hosts.split('\n').map((h) => h.trim()).filter(Boolean), header, prefix } : {}),
    })
  }

  return (
    <form className="blanks" onSubmit={submit}>
      <h2>{app.label}</h2>
      <div className="field">
        <label htmlFor="name">Name</label>
        <input id="name" required maxLength={64} value={name} onChange={(e) => setName(e.target.value)} />
        <p className="help">Steps refer to the connection by this name. It cannot be changed later.</p>
      </div>
      {!signsIn && (
        <div className="field">
          <label htmlFor="key">Key</label>
          <input id="key" type="password" autoComplete="off" required value={key} onChange={(e) => setKey(e.target.value)} />
          <p className="help">Encrypted before it is stored, and never shown again.</p>
        </div>
      )}
      {asksHosts ? (
        <>
          <div className="field">
            <label htmlFor="hosts">Hosts</label>
            <textarea id="hosts" className="code" rows={2} required placeholder="api.example.com" value={hosts} spellCheck={false}
              onChange={(e) => setHosts(e.target.value)} />
            <p className="help">One per line. The key is never sent anywhere else.</p>
          </div>
          <div className="field">
            <label htmlFor="header">Header</label>
            <input id="header" className="code" required value={header} spellCheck={false} onChange={(e) => setHeader(e.target.value)} />
          </div>
          <div className="field">
            <label htmlFor="prefix">Text before the key</label>
            <input id="prefix" className="code" value={prefix} spellCheck={false} onChange={(e) => setPrefix(e.target.value)} />
            <p className="help">Many APIs want “Bearer ” with a space after it. Leave it empty for just the key.</p>
          </div>
        </>
      ) : <p className="help">Used only with {app.hosts.join(', ')}.</p>}
      {app.callback && <p className="help">The app must know this address: <code>{app.callback}</code></p>}
      {app.missing.length > 0 && (
        <p className="wrong-text">Set these on the server first: {app.missing.map((m) => <code key={m}>{m}</code>)}</p>
      )}
      <div className="row">
        <button className="primary" disabled={busy || app.missing.length > 0}>{signsIn ? `Sign in to ${app.label}` : 'Save key'}</button>
      </div>
    </form>
  )
}
