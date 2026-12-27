import { Plus, Trash2 } from 'lucide-react'
import { useId, useState } from 'react'
import { fromText, kindOf, toText } from '../lib/expressions'
import type { Config, Field } from '../lib/types'

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b)

/** Text that is stored as JSON when it is JSON. Keeps what was typed until the value changes elsewhere. */
export function ValueInput({ value, onChange, label, placeholder, rows = 1 }: {
  value: unknown; onChange: (value: unknown) => void; label: string; placeholder?: string; rows?: number
}) {
  const [text, setText] = useState(() => toText(value))
  const shown = same(fromText(text), value ?? '') ? text : toText(value)
  const kind = kindOf(fromText(shown))
  const marked = shown !== '' && kind !== 'text'
  return (
    <div className="value-input">
      <textarea aria-label={label} className={`code ${marked ? 'typed' : ''}`} rows={Math.max(rows, Math.min(12, shown.split('\n').length))}
        value={shown} placeholder={placeholder} spellCheck={false}
        onChange={(e) => {
          setText(e.target.value)
          onChange(fromText(e.target.value))
        }} />
      {marked && <span className="kind">{kind}</span>}
    </div>
  )
}

interface Row { name: string; value: unknown }

const toRows = (pairs: Config): Row[] => Object.entries(pairs).map(([name, value]) => ({ name, value }))
const toPairs = (rows: Row[]): Config =>
  Object.fromEntries(rows.filter((row) => row.name !== '').map((row) => [row.name, row.value]))

/** Names and values. A row without a name yet stays on screen but is not part of the result. */
export function PairsInput({ value, onChange, label }: {
  value: Config; onChange: (value: Config) => void; label: string
}) {
  const [rows, setRows] = useState(() => toRows(value))
  const shown = same(toPairs(rows), value) ? rows : toRows(value)
  const change = (next: Row[]) => {
    setRows(next)
    onChange(toPairs(next))
  }
  const names = shown.map((row) => row.name)
  return (
    <div className="pairs" role="group" aria-label={label}>
      {shown.map((row, i) => (
        <div className="pair" key={i}>
          <input className="code" aria-label="Name" placeholder="name" value={row.name} spellCheck={false}
            aria-invalid={row.name !== '' && names.indexOf(row.name) !== i}
            onChange={(e) => change(shown.map((r, j) => (j === i ? { ...r, name: e.target.value } : r)))} />
          <button type="button" className="icon" aria-label={`Remove ${row.name || 'row'}`}
            onClick={() => change(shown.filter((_, j) => j !== i))}><Trash2 size={15} /></button>
          <ValueInput label={`Value of ${row.name || 'row'}`} placeholder="value" value={row.value}
            onChange={(v) => change(shown.map((r, j) => (j === i ? { ...r, value: v } : r)))} />
        </div>
      ))}
      <button type="button" className="quiet" onClick={() => change([...shown, { name: '', value: '' }])}>
        <Plus size={15} /> Add
      </button>
    </div>
  )
}

const toList = (text: string) => text.split('\n').map((line) => line.trim()).filter(Boolean)

/** One text per line. Keeps what was typed until the value changes elsewhere. */
function ListInput({ id, value, onChange, placeholder }: {
  id: string; value: unknown; onChange: (value: unknown) => void; placeholder: string
}) {
  const list = Array.isArray(value) ? value.map(String) : []
  const [text, setText] = useState(() => list.join('\n'))
  const shown = same(toList(text), list) ? text : list.join('\n')
  return (
    <textarea id={id} className="code" rows={Math.max(3, shown.split('\n').length)} value={shown} placeholder={placeholder}
      spellCheck={false} onChange={(e) => {
        setText(e.target.value)
        const next = toList(e.target.value)
        onChange(next.length === 0 ? undefined : next)
      }} />
  )
}

const METHODS = ['DELETE', 'POST', 'PUT', 'PATCH', 'GET']

/** The request that reverses a step. Absent until added; the method is always written out. */
function UndoInput({ value, onChange, connections }: {
  value: Config | undefined; onChange: (value: unknown) => void; connections: string[]
}) {
  const id = useId()
  if (!value) {
    return (
      <button type="button" className="quiet" onClick={() => onChange({ method: 'DELETE' })}>
        <Plus size={15} /> Add an undo request
      </button>
    )
  }
  const change = (name: string, next: unknown) => {
    const request = { ...value, [name]: next }
    if (next === undefined || next === '') delete request[name]
    onChange(request)
  }
  const text = (name: string) => (typeof value[name] === 'string' ? (value[name] as string) : '')
  return (
    <div className="undo-request" role="group" aria-label="Undo request">
      <label htmlFor={`${id}m`}>Method</label>
      <select id={`${id}m`} value={text('method')} onChange={(e) => change('method', e.target.value)}>
        {[...new Set([...METHODS, ...(text('method') ? [text('method')] : [])])].map((m) => <option key={m}>{m}</option>)}
      </select>
      <label htmlFor={`${id}u`}>URL</label>
      <input id={`${id}u`} className="code" value={text('url')} spellCheck={false}
        placeholder="https://api.example.com/invoices/{{output.body.id}}" onChange={(e) => change('url', e.target.value)} />
      <label htmlFor={`${id}c`}>Connection <span className="muted">optional</span></label>
      <select id={`${id}c`} value={text('connection')} onChange={(e) => change('connection', e.target.value)}>
        <option value="">None</option>
        {[...new Set([...connections, ...(text('connection') ? [text('connection')] : [])])].map((c) => <option key={c}>{c}</option>)}
      </select>
      <span>Headers <span className="muted">optional</span></span>
      <PairsInput label="Undo headers" value={(value.headers ?? {}) as Config}
        onChange={(v) => change('headers', Object.keys(v).length === 0 ? undefined : v)} />
      <span>Body <span className="muted">optional</span></span>
      <ValueInput label="Undo body" rows={3} value={value.body} onChange={(v) => change('body', v)} />
      <button type="button" className="quiet" onClick={() => onChange(undefined)}>
        <Trash2 size={15} /> Remove the undo request
      </button>
    </div>
  )
}

/** One setting of a step. An emptied setting is taken out altogether. */
export function FieldInput({ field, value, onChange }: {
  field: Field; value: unknown; onChange: (value: unknown) => void
}) {
  const id = useId()
  const text = typeof value === 'string' ? value : toText(value)
  const set = (next: string) => onChange(next === '' ? undefined : next)
  return (
    <div className="field">
      <label htmlFor={id}>{field.label}{!field.required && <span className="muted"> optional</span>}</label>
      {field.kind === 'LIST' ? (
        <ListInput id={id} value={value} onChange={onChange} placeholder={field.placeholder} />
      ) : field.kind === 'CHOICE' || field.kind === 'CONNECTION' || field.kind === 'WEBHOOK_SECRET' ? (
        <select id={id} value={text} onChange={(e) => set(e.target.value)}>
          <option value="">{field.kind === 'CONNECTION' ? 'None' : field.kind === 'WEBHOOK_SECRET' ? 'Choose one' : 'Automatic'}</option>
          {/* one set by hand in a file may not be on the list */}
          {[...new Set([...field.options, ...(text ? [text] : [])])].map((o) => <option key={o}>{o}</option>)}
        </select>
      ) : field.kind === 'UNDO' ? (
        <UndoInput value={value as Config | undefined} onChange={onChange} connections={field.options} />
      ) : field.kind === 'PAIRS' ? (
        <PairsInput label={field.label} value={(value ?? {}) as Config}
          onChange={(v) => onChange(Object.keys(v).length === 0 ? undefined : v)} />
      ) : field.kind === 'VALUE' ? (
        <ValueInput label={field.label} rows={4} placeholder={field.placeholder} value={value}
          onChange={(v) => onChange(v === '' ? undefined : v)} />
      ) : field.kind === 'LONG_TEXT' ? (
        <textarea id={id} className="code" rows={4} value={text} placeholder={field.placeholder} spellCheck={false}
          onChange={(e) => set(e.target.value)} />
      ) : (
        <input id={id} className="code" value={text} placeholder={field.placeholder} spellCheck={false}
          onChange={(e) => set(e.target.value)} />
      )}
      {field.help && <p className="help">{field.help}</p>}
    </div>
  )
}
