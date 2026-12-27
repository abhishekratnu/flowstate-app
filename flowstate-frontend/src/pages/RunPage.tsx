import { useNodesState } from '@xyflow/react'
import { ArrowLeft, RotateCcw, Undo2 } from 'lucide-react'
import { Fragment, useCallback, useEffect, useMemo, useState } from 'react'
import { Link, useParams } from 'react-router'
import { Notice, Status } from '../components/bits'
import { Canvas, StepIcon, toFlowEdges, toFlowNode, TRIGGER, triggerNode, type CanvasNode } from '../components/Canvas'
import { DataTree } from '../components/DataTree'
import { UndoPanel } from '../components/UndoPanel'
import { api } from '../lib/api'
import { parseBody } from '../lib/expressions'
import { time, took } from '../lib/format'
import { layout } from '../lib/graph'
import type { Run, Undo } from '../lib/types'
import { describe, useLoad, usePoll } from '../lib/useLoad'

export const isOver = (run: Run) => run.run.status === 'succeeded' || run.run.status === 'parked'

/** What a run is held for, and until when. */
function Waiting({ output }: { output: string }) {
  const { address, match, equals, until } = JSON.parse(output) as Record<string, string>
  return (
    <p role="status" aria-label="Waiting for">
      Waiting for an event where <code>{match}</code> is <code>{equals}</code>, until {time(until!)}.
      Send it to <code className="address">{window.location.origin}{address}</code>
    </p>
  )
}

export function RunPage() {
  const id = Number(useParams().id)
  const catalog = useLoad(api.catalog, [])
  const { data: run, setData: setRun, error, setError, reload } = useLoad(() => api.run(id), [id])
  const [nodes, setNodes, onNodesChange] = useNodesState<CanvasNode>([])
  const [replaying, setReplaying] = useState(false)
  usePoll(run !== null && !isOver(run), 1000, useCallback(() => reload(), [reload]))

  const over = run !== null && isOver(run)
  const undo = useLoad<Undo | null>(() => (over ? api.undo(id) : Promise.resolve(null)), [id, over])
  const [previewing, setPreviewing] = useState(false)
  const [sending, setSending] = useState(false)
  const undoStatus = undo.data?.status ?? null
  usePoll(undoStatus === 'queued' || undoStatus === 'running', 1000, useCallback(() => undo.reload(), [undo.reload]))

  const loaded = run?.run.id
  useEffect(() => {
    if (!run) return
    const steps = layout(run.nodes, run.edges)
    setNodes([triggerNode(steps), ...steps.map(toFlowNode)])
    // the graph of a run never changes, so later polls need not redraw it
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [loaded, setNodes])

  const edges = useMemo(() => (run ? toFlowEdges(run.nodes.map((n) => n.id), run.edges) : []), [run])
  const info = useMemo(() => (run && catalog.data
    ? { catalog: catalog.data, problems: [], run: { status: run.run.status, steps: run.steps } } : null), [run, catalog.data])

  const replay = async () => {
    setReplaying(true)
    try {
      setRun(await api.replay(id))
    } catch (e) {
      setError(describe(e))
    } finally {
      setReplaying(false)
    }
  }

  const act = async (request: () => Promise<Undo>) => {
    setSending(true)
    try {
      undo.setData(await request())
    } catch (e) {
      setError(describe(e))
      undo.reload()
    } finally {
      setSending(false)
    }
  }

  const problem = error ?? catalog.error ?? undo.error
  if (!run || !info) {
    return <main className="page">{problem ? <Notice>{problem}</Notice> : <p className="muted">Loading…</p>}</main>
  }
  const selected = nodes.find((n) => n.selected)?.id
  const chosen = run.steps.filter((s) => s.nodeId === selected)

  return (
    <div className="editor">
      <header className="topbar">
        <Link className="icon" to="/runs" aria-label="Back to runs"><ArrowLeft size={18} /></Link>
        <h1>Run {run.run.id}</h1>
        {run.run.workflowId ? <Link to={`/workflows/${run.run.workflowId}`}>{run.run.workflow}</Link> : <span>{run.run.workflow}</span>}
        <Status status={run.run.status} />
        <span className="muted end">{time(run.run.createdAt)}, took {took(run.run.createdAt, run.run.finishedAt)}</span>
        {undo.data && undoStatus === null && undo.data.items.length > 0 && (
          <button onClick={() => {
            setPreviewing(true)
            setNodes((all) => all.map((n) => ({ ...n, selected: false })))
          }}><Undo2 size={15} /> Undo…</button>
        )}
        {/* not offered until it is known that no undo was asked for */}
        {run.run.status === 'parked' && undo.data && undoStatus === null && (
          <button className="primary" disabled={replaying} onClick={() => void replay()}><RotateCcw size={15} /> Try again from the failed step</button>
        )}
      </header>
      {run.run.status === 'paused' && (
        <Notice>This run goes on by itself once its connection works again. <Link to="/connections">Reconnect</Link></Notice>
      )}
      {problem && <Notice onClose={() => setError(null)}>{problem}</Notice>}
      <div className="editor-body no-palette">
        <div className="canvas">
          <Canvas info={info} nodes={nodes} edges={edges} onNodesChange={onNodesChange} nodesConnectable={false}
            nodesDraggable={false} deleteKeyCode={null} />
        </div>
        <aside className="panel" aria-label="Details">
          {!selected && undo.data && (undoStatus !== null || previewing) ? (
            <UndoPanel undo={undo.data} busy={sending} onCancel={() => setPreviewing(false)}
              onConfirm={() => void act(() => api.startUndo(id))}
              onDecide={(action, decision) => void act(() => api.decideUndo(id, action, decision))} />
          ) : selected === TRIGGER || !selected ? (
            <>
              <h2>Event</h2>
              <DataTree name="event" value={parseBody(run.body)} path={['trigger', 'body']} open />
              {!selected && run.steps.filter((s) => s.type === 'wait' && s.status === 'waiting' && s.output !== null).map((s) => (
                <Waiting key={s.nodeId} output={s.output!} />
              ))}
              {!selected && run.steps.filter((s) => s.error).map((s) => (
                <p key={`${s.nodeId}:${s.item}`} className="wrong-text"><code>{s.nodeId}</code>{s.item >= 0 && ` (item ${s.item + 1})`}: {s.error}</p>
              ))}
              {!selected && <p className="help">Click a step to see what it did.</p>}
            </>
          ) : chosen.length === 0 ? (
            <><h2>{selected}</h2><p className="muted">This step {isOver(run) ? 'did not run' : 'has not run yet'}.</p></>
          ) : (
            chosen.map((step) => (
              <Fragment key={step.item}>
                <header className="panel-head">
                  <StepIcon type={step.type} />
                  <h2>{step.nodeId}{step.item >= 0 && `, item ${step.item + 1}`}</h2>
                  <Status status={step.status} />
                </header>
                <p className="muted">{step.attempts} {step.attempts === 1 ? 'attempt' : 'attempts'}, took {took(step.startedAt, step.finishedAt)}</p>
                {step.error && <p className="wrong-text">{step.error}</p>}
                {step.type === 'wait' && step.status === 'waiting' && step.output !== null && <Waiting output={step.output} />}
                {step.output !== null && <DataTree name="result" value={JSON.parse(step.output)} path={['steps', step.nodeId]} open />}
              </Fragment>
            ))
          )}
        </aside>
      </div>
    </div>
  )
}
