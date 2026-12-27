import { Play, Trash2 } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { parseBody } from '../lib/expressions'
import { STEP_ID } from '../lib/graph'
import type { Catalog, Config, Problem, Step, TestResult } from '../lib/types'
import { StepIcon } from './Canvas'
import { DataTree } from './DataTree'
import { FieldInput, PairsInput } from './fields'

const FUNCTIONS = [
  ['default(value, fallback)', 'the fallback if the value is missing'],
  ['exists(value)', 'whether it is there'],
  ['equals(a, b)', 'also greaterThan, lessThan, contains'],
  ['and(a, b)', 'also or, not'],
  ['upper(text)', 'also lower, trim, length'],
  ['join(list, separator)', 'a list as one text'],
  ['json(value)', 'data written as JSON'],
] as const

function firstItem(output: unknown): unknown {
  return (output as { items?: unknown[] } | undefined)?.items?.[0]
}

const ACTS = new Set(['http', 'email'])

/** Settings of one step, the data it can use, and a test of it. */
export function StepPanel({ step, loop, taken, earlier, catalog, problems, sample, outputs, result, testing, onChange, onRename, onTest, onDelete }: {
  step: Step
  /** id of the loop this step is inside */
  loop?: string
  /** ids of the other steps */
  taken: string[]
  /** ids of the steps that lead to this one */
  earlier: string[]
  catalog: Catalog
  problems: Problem[]
  sample: string | null
  outputs: Record<string, unknown>
  result: TestResult | null
  testing: boolean
  onChange: (config: Config) => void
  onRename: (id: string) => void
  onTest: () => void
  onDelete: () => void
}) {
  const type = catalog.steps.find((s) => s.type === step.type)
  const [id, setId] = useState(step.id)
  const lastField = useRef<HTMLInputElement | HTMLTextAreaElement | null>(null)
  const [hasField, setHasField] = useState(false)

  const outcome = useRef<HTMLElement>(null)
  useEffect(() => {
    if (result) outcome.current?.scrollIntoView?.({ block: 'nearest' })
  }, [result])

  const idProblem = !STEP_ID.test(id) ? 'Use only letters, digits, - and _.' : taken.includes(id) ? 'Another step has this name.' : null

  const insert = (expression: string) => {
    const field = lastField.current
    if (!field?.isConnected) return
    field.setRangeText(expression, field.selectionStart ?? field.value.length, field.selectionEnd ?? field.value.length, 'end')
    field.dispatchEvent(new Event('input', { bubbles: true })) // so that React sees the change
    field.focus()
  }

  const known = type?.info.fields.map((f) => f.name) ?? []
  const leftovers = type && !type.info.freeForm ? Object.keys(step.config).filter((name) => !known.includes(name)) : []
  const without = (name: string) => Object.fromEntries(Object.entries(step.config).filter(([key]) => key !== name))

  return (
    <aside className="panel" aria-label="Step settings">
      <header className="panel-head">
        <StepIcon type={step.type} />
        <div>
          <h2>{type?.info.label ?? step.type}</h2>
          <p className="muted">{type?.info.description ?? 'This kind of step does not exist on this server.'}</p>
        </div>
        <button className="icon end" aria-label="Delete step" title="Delete step" onClick={onDelete}><Trash2 size={17} /></button>
      </header>

      {problems.map((p) => <p key={p.message} className="wrong-text" role="alert">{p.message}</p>)}

      <div className="field">
        <label htmlFor="step-id">Name</label>
        <input id="step-id" className="code" value={id} aria-invalid={idProblem !== null} spellCheck={false}
          onChange={(e) => setId(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()}
          onBlur={() => (idProblem ? setId(step.id) : id !== step.id && onRename(id))} />
        <p className="help">{idProblem ?? <>Later steps read its result as <code>steps.{step.id}</code>.</>}</p>
      </div>

      <div onFocus={(e) => {
        if (e.target instanceof HTMLTextAreaElement || e.target instanceof HTMLInputElement) {
          lastField.current = e.target
          setHasField(true)
        }
      }}>
        {type?.info.freeForm ? (
          <div className="field">
            <span className="label">Values</span>
            <PairsInput label="Values" value={step.config} onChange={onChange} />
          </div>
        ) : type?.info.fields.map((field) => (
          <FieldInput key={field.name} value={step.config[field.name]}
            field={field.kind === 'CONNECTION' ? { ...field, options: catalog.connections ?? [] } : field}
            onChange={(value) => onChange(value === undefined ? without(field.name) : { ...step.config, [field.name]: value })} />
        ))}
        {leftovers.map((name) => (
          <p key={name} className="wrong-text">
            This step has no setting “{name}”. <button className="link" onClick={() => onChange(without(name))}>Remove it</button>
          </p>
        ))}
      </div>

      <section>
        <h3>Data you can use</h3>
        <p className="help">{hasField ? 'Click a name to insert it at the cursor.' : 'Click into a setting above, then click a name to insert it.'}</p>
        {sample === null
          ? <p className="muted">No sample event yet. Select the Webhook step to capture or paste one.</p>
          : <DataTree name="event" value={parseBody(sample)} path={['trigger', 'body']} onPick={insert} open />}
        {loop && (firstItem(outputs[loop]) === undefined
          ? <p className="muted"><code>loop.item</code>: test <code>{loop}</code> to see the first item here</p>
          : <DataTree name="loop" value={{ item: firstItem(outputs[loop]), index: 0 }} path={['loop']} onPick={insert} open />)}
        {earlier.map((other) => (other in outputs
          ? <DataTree key={other} name={other} value={outputs[other]} path={['steps', other]} onPick={insert} open />
          : <p key={other} className="muted"><code>{other}</code>: test it to see its result here</p>))}
        {type?.allowsSecrets && (catalog.secrets.length > 0
          ? <div className="chips">{catalog.secrets.map((name) => (
              <button key={name} type="button" className="chip" onMouseDown={(e) => e.preventDefault()}
                onClick={() => insert(`{{secret.${name}}}`)}>secret.{name}</button>
            ))}</div>
          : <p className="muted">Secrets: none. Set a variable named <code>FLOWSTATE_SECRET_…</code> on the server to add one.</p>)}
        <details>
          <summary>Functions</summary>
          <dl className="functions">
            {FUNCTIONS.map(([use, does]) => <div key={use}><dt><code>{use}</code></dt><dd>{does}</dd></div>)}
          </dl>
        </details>
      </section>

      <section ref={outcome}>
        <p className="help">To handle a failure, draw an arrow from the dot on the right of the step. It is taken after the last retry.</p>
        <button onClick={onTest} disabled={testing}><Play size={15} /> {testing ? 'Testing…' : 'Test this step'}</button>
        {ACTS.has(step.type) && <p className="help">This is a real test: the {step.type === 'email' ? 'email is sent' : 'request is made'}.</p>}
        {result && (result.error !== null
          ? <p className="wrong-text" role="alert">{result.error}</p>
          : <div className="result">
              <p>
                {result.port ? `Works. This event would leave by “${result.port}”.` : result.waitFor ? 'Works. The wait is left out of a test.' : result.stops ? 'Works. This event would stop here.' : 'Works.'}
              </p>
              <DataTree name="result" value={result.output} path={['steps', step.id]} open />
            </div>)}
      </section>
    </aside>
  )
}
