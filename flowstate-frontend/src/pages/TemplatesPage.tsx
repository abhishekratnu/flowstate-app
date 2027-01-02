import { ArrowLeft } from 'lucide-react'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { TriggerIcon } from '../components/Canvas'
import { Notice } from '../components/bits'
import { api, ApiError } from '../lib/api'
import { freeName } from '../lib/names'
import { browserZone, timeZones } from '../lib/triggers'
import type { Catalog, Template } from '../lib/types'
import { describe, useLoad } from '../lib/useLoad'

/** Pick a ready-made workflow and fill in its blanks. */
export function TemplatesPage() {
  const { data, error } = useLoad(async () => {
    const [templates, catalog, workflows] = await Promise.all([api.templates(), api.catalog(), api.workflows()])
    return { templates, catalog, taken: workflows.map((w) => w.name) }
  }, [])
  const [chosen, setChosen] = useState<Template | null>(null)

  return (
    <>
      <div className="page-head">
        <h1>Templates</h1>
        {chosen && <button className="quiet end" onClick={() => setChosen(null)}><ArrowLeft size={15} /> All templates</button>}
      </div>
      {error && <Notice>{error}</Notice>}
      {data && !chosen && (
        <ul className="list">
          {data.templates.map((template) => (
            <li key={template.id}>
              <button className="choice" onClick={() => setChosen(template)}>
                <span className="tile"><TriggerIcon type={template.trigger} /></span>
                <span>
                  <strong>{template.name}</strong>
                  <span className="muted">{template.description}</span>
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {data && chosen && <Blanks key={chosen.id} template={chosen} catalog={data.catalog} taken={data.taken} />}
    </>
  )
}

function Blanks({ template, catalog, taken }: { template: Template; catalog: Catalog; taken: string[] }) {
  const navigate = useNavigate()
  const connector = template.connector ?? Object.keys(catalog.webhookSecrets)[0] ?? null
  const secrets = (connector && catalog.webhookSecrets[connector]) || []
  const webhook = template.trigger === 'webhook'
  const [name, setName] = useState(() => freeName(template.name, taken))
  const [secretEnv, setSecretEnv] = useState(secrets.length === 1 ? secrets[0]! : '')
  const [values, setValues] = useState<Record<string, string>>(() => Object.fromEntries(
    template.blanks.map((b) => [b.name, b.initial || (b.kind === 'timezone' ? browserZone() : '')])))
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const create = async () => {
    setBusy(true)
    setError(null)
    try {
      const created = await api.useTemplate(template.id, {
        name, connector: webhook ? connector : null, secretEnv: webhook ? secretEnv || null : null, values,
      })
      await navigate(`/workflows/${created.id}`)
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) window.location.assign('/login')
      setError(describe(e))
      setBusy(false)
    }
  }

  return (
    <form className="blanks" onSubmit={(e) => {
      e.preventDefault()
      void create()
    }}>
      <h2>{template.name}</h2>
      <p className="muted">{template.description}</p>
      {error && <Notice onClose={() => setError(null)}>{error}</Notice>}
      <div className="field">
        <label htmlFor="name">Name</label>
        <input id="name" required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
      </div>
      {template.blanks.map((blank) => (
        <div className="field" key={blank.name}>
          <label htmlFor={`blank-${blank.name}`}>{blank.label}</label>
          <input id={`blank-${blank.name}`} required maxLength={2000} spellCheck={false}
            list={blank.kind === 'timezone' ? 'zones' : undefined} value={values[blank.name]}
            onChange={(e) => setValues({ ...values, [blank.name]: e.target.value })} />
          {blank.help && <p className="help">{blank.help}</p>}
        </div>
      ))}
      <datalist id="zones">{timeZones().map((zone) => <option key={zone} value={zone} />)}</datalist>
      {webhook && (
        <div className="field">
          <label htmlFor="secret">Signing secret</label>
          <select id="secret" value={secretEnv} onChange={(e) => setSecretEnv(e.target.value)}>
            <option value="">Choose later</option>
            {secrets.map((secret) => <option key={secret}>{secret}</option>)}
          </select>
          <p className="help">The secret you share with the sender. Save one under Connections.</p>
        </div>
      )}
      <div className="row">
        <button className="primary" disabled={busy}>Create workflow</button>
        <Link className="button quiet" to="/">Cancel</Link>
      </div>
      <p className="help">It opens in the editor, switched off. Check it, try it, then switch it on.</p>
    </form>
  )
}
