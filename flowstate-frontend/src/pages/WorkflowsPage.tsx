import { Download, LayoutTemplate, Play, Plus, Trash2, Upload } from 'lucide-react'
import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { Notice, Switch } from '../components/bits'
import { api, ApiError } from '../lib/api'
import { freeName } from '../lib/names'
import { TRIGGERS } from '../lib/triggers'
import type { Summary, Workflow } from '../lib/types'
import { describe, useLoad } from '../lib/useLoad'

/** Creates an empty workflow under the first free name. */
async function createEmpty(taken: string[]): Promise<Workflow> {
  const { webhookSecrets } = await api.catalog()
  const connector = Object.keys(webhookSecrets)[0] ?? null
  const secrets = (connector && webhookSecrets[connector]) || []
  const secretEnv = secrets.length === 1 ? secrets[0]! : null // with several, the owner has to choose
  const name = freeName('Untitled workflow', taken)
  return api.create({ name, connector, secretEnv, nodes: [], edges: [] })
}

export function WorkflowsPage() {
  const { data: workflows, error, setError, reload } = useLoad(api.workflows, [])
  const [busy, setBusy] = useState(false)
  const file = useRef<HTMLInputElement>(null)
  const navigate = useNavigate()

  const act = async (action: () => Promise<unknown>) => {
    setBusy(true)
    try {
      await action()
      await reload()
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) window.location.assign('/login')
      setError(describe(e))
    } finally {
      setBusy(false)
    }
  }

  const create = () => act(async () => {
    const created = await createEmpty((workflows ?? []).map((w) => w.name))
    await navigate(`/workflows/${created.id}`)
  })

  const remove = (w: Summary) => {
    if (window.confirm(`Delete “${w.name}” and all its versions? This cannot be undone. Its run history stays.`)) {
      void act(() => api.remove(w.id))
    }
  }

  return (
    <>
      <div className="page-head">
        <h1>Workflows</h1>
        <div className="row end">
          <input ref={file} type="file" accept=".yaml,.yml" hidden onChange={(e) => {
            const chosen = e.target.files?.[0]
            e.target.value = '' // so the same file can be chosen again
            if (chosen) void act(async () => api.importYaml(await chosen.text()))
          }} />
          <button className="quiet" disabled={busy} onClick={() => file.current?.click()}><Upload size={15} /> Import</button>
          {!!workflows?.length && (
            <a className="button quiet" href="/api/workflows/export" download="workflows.yaml"><Download size={15} /> Export</a>
          )}
          <Link className="button quiet" to="/templates"><LayoutTemplate size={15} /> Templates</Link>
          <button className="primary" disabled={busy || !workflows} onClick={() => void create()}><Plus size={16} /> New workflow</button>
        </div>
      </div>
      {error && <Notice onClose={() => setError(null)}>{error}</Notice>}
      {workflows?.length === 0 && (
        <div className="empty">
          <h2>Nothing here yet</h2>
          <p>A workflow waits for an event or a time, then runs the steps you connect to it. <Link to="/templates">Start from a template</Link>.</p>
        </div>
      )}
      {!!workflows?.length && (
        <ul className="list">
          {workflows.map((w) => (
            <li key={w.id}>
              <Switch on={w.enabled} label={`${w.name} is on`} disabled={busy}
                onChange={(on) => void act(() => api.setEnabled(w.id, on))} />
              <Link className="list-main" to={`/workflows/${w.id}`}>{w.name}</Link>
              <span className="muted">{TRIGGERS[w.startedBy].label} · {w.enabled ? 'On' : 'Off'} · version {w.version}</span>
              {w.startedBy !== 'webhook' && (
                <button disabled={busy} aria-label={`Run ${w.name} now`} onClick={() => void act(async () => {
                  const { runId } = await api.runNow(w.id)
                  await navigate(`/runs/${runId}`)
                })}><Play size={15} /> Run now</button>
              )}
              <Link to={`/runs?workflow=${w.id}`}>Runs</Link>
              <button className="icon" aria-label={`Delete ${w.name}`} disabled={busy} onClick={() => remove(w)}><Trash2 size={16} /></button>
            </li>
          ))}
        </ul>
      )}
    </>
  )
}
