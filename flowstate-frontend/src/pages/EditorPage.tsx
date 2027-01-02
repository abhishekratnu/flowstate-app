import { ReactFlowProvider, useNodesState, useReactFlow, type Connection, type EdgeChangeset, type Edge as FlowEdge } from '@xyflow/react'
import { ArrowLeft, Download, History, Play, Save } from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useBlocker, useParams } from 'react-router'
import { Notice, Status, Switch } from '../components/bits'
import { Canvas, StepIcon, edgeId, toFlowEdges, toFlowNode, TRIGGER, triggerNode, type CanvasNode } from '../components/Canvas'
import { StepPanel } from '../components/StepPanel'
import { TriggerPanel } from '../components/TriggerPanel'
import { api, ApiError } from '../lib/api'
import { time } from '../lib/format'
import { exampleEvent, receivesEvents } from '../lib/triggers'
import {
  ancestors, canConnect, edgeFrom, exitsOf, followExits, freeSpot, heal, layout, loopOf, newId, renameStep, ROW,
} from '../lib/graph'
import type { Catalog, Config, Draft, Edge, Problem, Run, Sample, Step, Summary, TestResult, Version, Workflow } from '../lib/types'
import { useLoad, usePoll } from '../lib/useLoad'
import { isOver } from './RunPage'

export function EditorPage() {
  const id = Number(useParams().id)
  const { data, error } = useLoad(
    async () => {
      const [workflow, catalog, sample, all] = await Promise.all(
        [api.workflow(id), api.catalog(), api.sample(id), api.workflows()])
      return { workflow, catalog, sample, others: all.filter((w) => w.id !== id) }
    }, [id])
  if (!data) {
    return <main className="page">{error ? <Notice>{error}. <Link to="/">All workflows</Link></Notice> : <p className="muted">Loading…</p>}</main>
  }
  return (
    <ReactFlowProvider key={data.workflow.id}>
      <Editor initial={data.workflow} catalog={data.catalog} initialSample={data.sample} others={data.others} />
    </ReactFlowProvider>
  )
}

const flowNodes = (draft: Draft): CanvasNode[] => {
  const steps = layout(draft.nodes, draft.edges)
  return [triggerNode(steps), ...steps.map(toFlowNode)]
}

const toSteps = (nodes: CanvasNode[]): Step[] =>
  nodes.flatMap((n) => (n.type === 'step'
    ? [{ id: n.id, type: n.data.type, config: n.data.config, position: { x: Math.round(n.position.x), y: Math.round(n.position.y) } }]
    : []))

const DRAG_TYPE = 'application/x-flowstate-step'

export function Editor({ initial, catalog, initialSample, others }: {
  initial: Workflow; catalog: Catalog; initialSample: Sample; others?: Summary[]
}) {
  /** as last saved, apart from what is being edited */
  const [saved, setSaved] = useState(initial)
  const [name, setName] = useState(initial.name)
  const [trigger, setTrigger] = useState({
    connector: initial.connector, secretEnv: initial.secretEnv, onFailure: initial.onFailure ?? null,
    trigger: initial.trigger ?? { type: 'webhook' as const },
  })
  const [nodes, setNodes, onNodesChange] = useNodesState<CanvasNode>(useMemo(() => flowNodes(initial), [initial]))
  const [edges, setEdges] = useState<Edge[]>(initial.edges)
  const [selectedEdges, setSelectedEdges] = useState<string[]>([])

  const [problems, setProblems] = useState<Problem[]>(initial.problems)
  const [message, setMessage] = useState<{ text: string; status?: number } | null>(null)
  const [busy, setBusy] = useState(false)
  const [sample, setSample] = useState(initialSample)
  const [results, setResults] = useState<Record<string, TestResult>>({})
  const [outputs, setOutputs] = useState<Record<string, unknown>>({})
  const [testing, setTesting] = useState<string | null>(null)
  const [run, setRun] = useState<Run | null>(null)
  const { screenToFlowPosition, setCenter, getZoom } = useReactFlow()

  const steps = useMemo(() => toSteps(nodes), [nodes])
  const draft = useMemo<Draft>(() => ({ name, ...trigger, nodes: steps, edges }), [name, trigger, steps, edges])
  const receives = receivesEvents(trigger.trigger.type)
  // when nobody sends an event there is nothing to capture: the event only says when it ran
  const body = useMemo(() => (receives ? sample.body : exampleEvent(trigger.trigger)), [receives, sample.body, trigger.trigger])
  const draftText = JSON.stringify(draft)
  const [savedText, setSavedText] = useState(draftText)
  const dirty = draftText !== savedText

  const selected = nodes.filter((n) => n.selected)
  const step = selected.length === 1 && selected[0]!.type === 'step' ? steps.find((s) => s.id === selected[0]!.id) : undefined

  const fail = useCallback((e: unknown) => {
    if (e instanceof ApiError) {
      setMessage({ text: e.message, status: e.status })
      if (e.status === 400) setProblems(e.problems)
    } else {
      setMessage({ text: 'The server could not be reached. Your changes are still here.' })
    }
  }, [])

  const attempt = async <T,>(action: () => Promise<T>): Promise<T | undefined> => {
    setBusy(true)
    setMessage(null)
    try {
      return await action()
    } catch (e) {
      fail(e)
      return undefined
    } finally {
      setBusy(false)
    }
  }

  /** Saves if there is anything to save. Whatever is typed meanwhile stays unsaved. */
  const saveIfDirty = async () => {
    if (!dirty) return
    const answer = await api.save(saved.id, saved.version, draft)
    setSaved(answer)
    // the server gives each wait step its address: take those over without marking the draft as changed
    const given = new Map(answer.nodes.filter((n) => n.type === 'wait').map((n) => [n.id, n.config.address]))
    const addressed = <T extends Config>(id: string, config: T) =>
      (given.has(id) ? { ...config, address: given.get(id) } : config)
    setSavedText(JSON.stringify({ ...draft, nodes: draft.nodes.map((n) => ({ ...n, config: addressed(n.id, n.config) })) }))
    setNodes((all) => all.map((n) => (n.type === 'step'
      ? { ...n, data: { ...n.data, config: addressed(n.id, n.data.config) } } : n)))
    setProblems(answer.problems)
  }

  const save = () => attempt(saveIfDirty)

  const switchTo = (on: boolean) => attempt(async () => {
    await saveIfDirty()
    setSaved(await api.setEnabled(saved.id, on))
  })

  const testRun = () => attempt(async () => {
    await saveIfDirty()
    const { runId } = await (receives ? api.testRun(saved.id) : api.runNow(saved.id))
    setRun(await api.run(runId))
  })

  // leaving with unsaved changes
  const blocker = useBlocker(dirty)
  useEffect(() => {
    if (blocker.state === 'blocked') {
      if (window.confirm('Leave without saving your changes?')) blocker.proceed()
      else blocker.reset()
    }
  }, [blocker])
  useEffect(() => {
    if (!dirty) return
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])

  const latestSave = useRef(save)
  useEffect(() => {
    latestSave.current = save
  })
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key === 's') {
        e.preventDefault()
        void latestSave.current()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  // a test run, and what its steps gave
  const runId = run?.run.id
  usePoll(run !== null && !isOver(run), 700, useCallback(async () => {
    if (runId !== undefined) setRun(await api.run(runId))
  }, [runId]))
  useEffect(() => {
    if (!run) return
    const fresh = run.steps.filter((s) => s.status === 'succeeded' && s.output !== null)
    if (fresh.length > 0) {
      setOutputs((old) => ({ ...old, ...Object.fromEntries(fresh.map((s) => [s.nodeId, JSON.parse(s.output!)])) }))
    }
  }, [run])

  // an event while listening
  const listening = receives && sample.listeningUntil !== null
  usePoll(listening, 1500, useCallback(async () => setSample(await api.sample(saved.id)), [saved.id]))

  const infoOf = (type: string) => catalog.steps.find((s) => s.type === type)?.info

  const place = (type: string, position?: { x: number; y: number }) => {
    const ids = steps.map((s) => s.id)
    const id = newId(type, ids)
    // a click continues from the selected step, or else from the only loose end
    const ends = ids.filter((other) => !edges.some((e) => e.from === other))
    const after = position ? undefined : (step ?? (ends.length === 1 ? steps.find((s) => s.id === ends[0]) : undefined))
    let at = position
    if (!at) {
      const base = after?.position ?? nodes.find((n) => n.id === TRIGGER)!.position
      at = freeSpot({ x: base.x, y: base.y + ROW }, steps.map((s) => s.position!))
    }
    setProblems((all) => all.filter((p) => p.node !== null))
    if (after) {
      // from the first exit that leads nowhere yet
      const exits = exitsOf(infoOf(after.type), after.config)
      const port = exits.find((p) => !edges.some((e) => e.from === after.id && (e.port ?? null) === p)) ?? exits[0]
      setEdges([...edges, edgeFrom(after.id, id, port)])
    }
    setNodes([
      ...nodes.map((n) => (n.selected ? { ...n, selected: false } : n)),
      { ...toFlowNode({ id, type, config: {}, position: at }), selected: true },
    ])
    if (!position) void setCenter(at.x + 120, at.y + 30, { zoom: getZoom(), duration: 250 })
  }

  const setConfig = (id: string, config: Config) => {
    const changed = steps.find((s) => s.id === id)!
    setEdges((all) => followExits(all, id, exitsOf(infoOf(changed.type), changed.config), exitsOf(infoOf(changed.type), config)))
    setNodes((all) => all.map((n) => (n.type === 'step' && n.id === id ? { ...n, data: { ...n.data, config } } : n)))
    // what was wrong may be right now; the next save tells
    setProblems((all) => all.filter((p) => p.node !== id))
  }

  const rename = (from: string, to: string) => {
    const renamed = renameStep(steps, edges, from, to)
    const configs = new Map(renamed.nodes.map((s) => [s.id, s.config]))
    setNodes((all) => all.map((n) => {
      if (n.type !== 'step') return n
      const id = n.id === from ? to : n.id
      return { ...n, id, data: { ...n.data, config: configs.get(id)! } }
    }))
    setEdges(renamed.edges)
    const move = <T,>(old: Record<string, T>) =>
      Object.fromEntries(Object.entries(old).map(([key, value]) => [key === from ? to : key, value]))
    setResults(move)
    setOutputs(move)
    setProblems((all) => all.map((p) => (p.node === from ? { ...p, node: to } : p)))
    setRun(null)
  }

  const removeSteps = (ids: string[], removed: Edge[]) => {
    setNodes((all) => all.filter((n) => !ids.includes(n.id)))
    setEdges((all) => heal(all, ids, removed))
    setProblems((all) => all.filter((p) => p.node === null || !ids.includes(p.node)))
  }

  const testStep = async (id: string, waitSample?: string) => {
    setTesting(id)
    setMessage(null)
    try {
      const { nodes: draftNodes, edges: draftEdges } = draft
      const result = await api.testStep({ name, nodes: draftNodes, edges: draftEdges, node: id, body: body ?? '', outputs, waitSample, ...(receives && sample.event ? { event: sample.event } : {}) })
      setResults((old) => ({ ...old, [id]: result }))
      if (result.error === null) setOutputs((old) => ({ ...old, [id]: result.output }))
    } catch (e) {
      if (e instanceof ApiError && e.status === 400) {
        setProblems((all) => [...all.filter((p) => p.node !== id), ...e.problems])
      } else {
        fail(e)
      }
    } finally {
      setTesting(null)
    }
  }

  const loadVersion = async (version: number) => {
    const old = await attempt(() => api.version(saved.id, version))
    if (!old) return
    setName(old.name)
    setTrigger({
      connector: old.connector, secretEnv: old.secretEnv, onFailure: old.onFailure ?? null,
      trigger: old.trigger ?? { type: 'webhook' },
    })
    setNodes(flowNodes(old))
    setEdges(old.edges)
    setProblems(old.problems)
    setRun(null)
  }

  const flowEdges = useMemo(() => toFlowEdges(steps.map((s) => s.id), edges, selectedEdges), [steps, edges, selectedEdges])
  const onEdgesChange = (changes: EdgeChangeset<FlowEdge>) => {
    for (const change of changes) {
      if (change.type === 'select') {
        setSelectedEdges((all) => [...all.filter((id) => id !== change.id), ...(change.selected ? [change.id] : [])])
      } else if (change.type === 'remove') {
        setEdges((all) => all.filter((e) => edgeId(e) !== change.id))
      }
    }
  }
  const connectable = ({ source, target, sourceHandle }: Connection | FlowEdge) =>
    source !== TRIGGER && target !== TRIGGER && canConnect(source, target, edges, sourceHandle ?? null)

  const info = useMemo(() => ({
    catalog, problems, run: run ? { status: run.run.status, steps: run.steps } : null, trigger: trigger.trigger.type,
  }), [catalog, problems, run, trigger.trigger.type])
  // an empty canvas says itself that it needs a step
  const general = steps.length > 0 ? problems.filter((p) => p.node === null) : []

  return (
    <div className="editor">
      <header className="topbar">
        <Link className="icon" to="/" aria-label="Back to workflows"><ArrowLeft size={18} /></Link>
        <input className="name" aria-label="Workflow name" value={name} maxLength={100} onChange={(e) => setName(e.target.value)} />
        <span className="muted" role="status">{dirty ? 'Unsaved changes' : `Saved, version ${saved.version}`}</span>
        <div className="row end">
          <Versions id={saved.id} current={saved.version} disabled={busy} onChoose={(v) => void loadVersion(v)} />
          <a className="button quiet" href={`/api/workflows/${saved.id}/export`} download={`${saved.name}.yaml`} title="Download the saved version as YAML">
            <Download size={15} /> <span className="wide">Export</span>
          </a>
          <button disabled={busy || steps.length === 0} onClick={() => void testRun()} 
            title={receives ? 'Runs every step for real, on the sample event' : 'Saves, then runs every step for real'}>
            <Play size={15} /> {receives ? 'Test run' : 'Run now'}
          </button>
          <button className="primary" disabled={busy || !dirty} onClick={() => void save()}><Save size={15} /> Save</button>
          <span className="on-off">
            <Switch on={saved.enabled} label="Workflow is on" disabled={busy} onChange={(on) => void switchTo(on)} />
            {saved.enabled ? 'On' : 'Off'}
          </span>
        </div>
      </header>

      {message && (
        <Notice onClose={() => setMessage(null)}>
          {message.text}{' '}
          {message.status === 401 && <><a href="/login" target="_blank" rel="noreferrer">Sign in in a new tab</a>, then try again. Your changes are still here.</>}
          {message.status === 409 && message.text.includes('changed since') && (
            <button className="link" onClick={() => window.confirm('Drop your changes and load the latest version?') && window.location.reload()}>Load the latest version</button>
          )}
        </Notice>
      )}

      <div className="editor-body">
        <nav className="palette" aria-label="Add a step">
          <h2>Add a step</h2>
          {catalog.steps.map((type) => (
            <button key={type.type} draggable title={type.info.description} onClick={() => place(type.type)}
              onDragStart={(e) => {
                e.dataTransfer.setData(DRAG_TYPE, type.type)
                e.dataTransfer.effectAllowed = 'move'
              }}>
              <StepIcon type={type.type} /> {type.info.label}
            </button>
          ))}
          <p className="help">Click to continue from the selected step, or drag onto the canvas.</p>
        </nav>

        <div className="canvas"
          onDragOver={(e) => e.dataTransfer.types.includes(DRAG_TYPE) && e.preventDefault()}
          onDrop={(e) => {
            const type = e.dataTransfer.getData(DRAG_TYPE)
            if (type) {
              e.preventDefault()
              const { x, y } = screenToFlowPosition({ x: e.clientX, y: e.clientY })
              place(type, { x: x - 120, y: y - 30 })
            }
          }}>
          <Canvas info={info} nodes={nodes} edges={flowEdges} onNodesChange={onNodesChange} onEdgesChange={onEdgesChange}
            isValidConnection={connectable}
            onConnect={(c) => connectable(c) && setEdges((all) => [...all, edgeFrom(c.source, c.target, c.sourceHandle)])}
            onDelete={({ nodes: gone, edges: lost }) => gone.length > 0 && removeSteps(gone.map((n) => n.id),
              lost.filter((e) => e.source !== TRIGGER).map((e) => edgeFrom(e.source, e.target, e.sourceHandle)))}
            deleteKeyCode={['Backspace', 'Delete']} />
          {run && (
            <div className="run-bar" role="status">
              <Link to={`/runs/${run.run.id}`}>{receives ? 'Test run' : 'Run'} {run.run.id}</Link> <Status status={run.run.status} />
              <button className="quiet" onClick={() => setRun(null)}>Clear</button>
            </div>
          )}
        </div>

        {step ? (
          <StepPanel key={step.id} step={step} loop={loopOf(step.id, steps, edges)} taken={steps.filter((s) => s !== step).map((s) => s.id)}
            earlier={steps.map((s) => s.id).filter((id) => ancestors(step.id, edges).has(id))}
            catalog={catalog} problems={problems.filter((p) => p.node === step.id)}
            sample={body} outputs={outputs} result={results[step.id] ?? null} testing={testing !== null}
            onChange={(config) => setConfig(step.id, config)} onRename={(id) => rename(step.id, id)}
            webhookSecrets={catalog.webhookSecrets[trigger.connector ?? 'generic'] ?? catalog.webhookSecrets.generic ?? []}
            onTest={(waitSample) => void testStep(step.id, waitSample)}
            onDelete={() => removeSteps([step.id], edges.filter((e) => e.from === step.id || e.to === step.id))} />
        ) : (
          <TriggerPanel hookPath={saved.hookPath} others={others} {...trigger} catalog={catalog} problems={general} sample={sample}
            onChange={(change) => {
              setTrigger({ ...trigger, ...change })
              // the example event differs between kinds of trigger, so old results may not hold
              if (change.trigger && change.trigger.type !== trigger.trigger.type) setRun(null)
              setProblems((all) => all.filter((p) => p.node !== null))
            }}
            onListen={(on) => void attempt(async () => {
              if (on) await saveIfDirty() // events are checked with the saved secret
              setSample(await (on ? api.listen(saved.id) : api.stopListening(saved.id)))
            })}
            onSaveSample={async (body, event) => {
              try {
                setSample(await (event ? api.saveSample(saved.id, body, event) : api.saveSample(saved.id, body)))
              } catch (e) {
                fail(e)
                throw e
              }
            }} />
        )}
      </div>
    </div>
  )
}

/** Earlier versions. Choosing one puts it in the editor; saving then makes it the newest. */
function Versions({ id, current, disabled, onChoose }: {
  id: number; current: number; disabled: boolean; onChoose: (version: number) => void
}) {
  const [versions, setVersions] = useState<Version[] | null>(null)
  const box = useRef<HTMLDetailsElement>(null)
  return (
    <details className="menu" ref={box} onToggle={(e) => {
      if (e.currentTarget.open) api.versions(id).then(setVersions, () => setVersions([]))
    }}>
      <summary className="button quiet"><History size={15} /> <span className="wide">History</span></summary>
      <div className="menu-items">
        {versions?.map((v) => (
          <button key={v.version} disabled={disabled} onClick={() => {
            box.current!.open = false
            onChoose(v.version)
          }}>
            Version {v.version}{v.version === current && ' (current)'}<span className="muted">{time(v.savedAt)}</span>
          </button>
        ))}
        <p className="help">Opens it here. It replaces the current version only when you save.</p>
      </div>
    </details>
  )
}
