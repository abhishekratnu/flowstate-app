import {
  Background, BackgroundVariant, Controls, Handle, MarkerType, Position, ReactFlow, useUpdateNodeInternals,
  type Edge as FlowEdge, type Node as FlowNode, type NodeProps, type ReactFlowProps,
} from '@xyflow/react'
import {
  CalendarClock, Clock, Filter, GitBranch, GitMerge, Hourglass, Globe, Mail, MousePointerClick, Play, Puzzle, Repeat, ScrollText,
  Split, TextCursorInput, TriangleAlert, Webhook, type LucideIcon, Plug } from 'lucide-react'
import { createContext, Fragment, memo, useContext, useEffect } from 'react'
import { toText } from '../lib/expressions'
import { exitsOf, roots, ROW } from '../lib/graph'
import { TRIGGERS } from '../lib/triggers'
import type { Catalog, Config, Edge, Problem, RunStatus, RunStep, Step, TriggerType } from '../lib/types'
import { Status } from './bits'

/** Not a legal step id, so it cannot clash with one. */
export const TRIGGER = '@trigger'

export type StepFlowNode = FlowNode<{ type: string; config: Config }, 'step'>
export type TriggerFlowNode = FlowNode<Record<string, never>, 'trigger'>
export type CanvasNode = StepFlowNode | TriggerFlowNode

/** What the nodes show besides their own settings. */
export interface CanvasInfo {
  catalog: Catalog
  problems: Problem[]
  run: { status: RunStatus; steps: RunStep[] } | null
  /** absent where it is not known, as for a past run */
  trigger?: TriggerType
}

export const CanvasContext = createContext<CanvasInfo | null>(null)

const ICONS: Record<string, LucideIcon> = {
  set: TextCursorInput, filter: Filter, http: Globe, email: Mail, delay: Clock, log: ScrollText,
  if: GitBranch, switch: Split, loop: Repeat, merge: GitMerge, wait: Hourglass,
}

export function StepIcon({ type }: { type: string }) {
  const Icon = ICONS[type] ?? Puzzle
  return <span className={`tile ${ICONS[type] ? type : ''}`}><Icon size={17} aria-hidden /></span>
}

function summary(catalog: Catalog, type: string, config: Config): string {
  const info = catalog.steps.find((s) => s.type === type)?.info
  if (info?.freeForm) {
    return Object.keys(config).join(', ')
  }
  if (type === 'wait') {
    return config.match && config.equals ? `${toText(config.match)} = ${toText(config.equals)}` : ''
  }
  const first = info?.fields.find((f) => f.required && config[f.name] !== undefined)
    ?? info?.fields.find((f) => config[f.name] !== undefined)
  if (first) {
    return toText(config[first.name])
  }
  return info && !info.fields.some((f) => f.required) ? info.description : ''
}

/** A step in a loop has a result per item; the node shows the one that matters most. */
export function statusOf(steps: RunStep[]): RunStep['status'] | null {
  return (['failed', 'paused', 'waiting', 'running', 'succeeded'] as const).find((s) => steps.some((step) => step.status === s)) ?? null
}

const StepNode = memo(function StepNode({ id, data, selected }: NodeProps<StepFlowNode>) {
  const info = useContext(CanvasContext)!
  const problem = info.problems.find((p) => p.node === id)
  const done = info.run && ['succeeded', 'parked'].includes(info.run.status)
  const status = info.run ? (statusOf(info.run.steps.filter((s) => s.nodeId === id)) ?? (done ? 'skipped' : null)) : null
  const type = info.catalog.steps.find((s) => s.type === data.type)?.info
  const label = type?.label ?? data.type
  const exits = exitsOf(type, data.config)
  // React Flow has to be told when handles come and go
  const remeasure = useUpdateNodeInternals()
  const shape = JSON.stringify(exits)
  useEffect(() => remeasure(id), [id, shape, remeasure])
  return (
    <div className={`node ${selected ? 'selected' : ''} ${problem ? 'wrong' : ''} ${status ?? ''}`}>
      <Handle type="target" position={Position.Top} />
      <StepIcon type={data.type} />
      <div className="node-text">
        <div className="node-title"><strong>{label}</strong><code>{id}</code></div>
        <div className="node-summary">{summary(info.catalog, data.type, data.config) || 'Not set up yet'}</div>
      </div>
      {problem && <TriangleAlert className="node-alert" size={16} aria-label={problem.message} />}
      {status && <Status status={status} />}
      {exits.map((port, i) => {
        const left = `${((i + 1) * 100) / (exits.length + 1)}%`
        return (
          <Fragment key={port ?? ''}>
            <Handle type="source" position={Position.Bottom} id={port ?? undefined} style={{ left }} />
            {port && <span className="exit" style={{ left }}>{port}</span>}
          </Fragment>
        )
      })}
      <Handle type="source" position={Position.Right} id="error" className="error-exit" title="If this step fails" />
    </div>
  )
})

const TRIGGER_ICONS: Record<TriggerType, LucideIcon> = { webhook: Webhook, schedule: CalendarClock, manual: MousePointerClick , app: Plug}

export function TriggerIcon({ type }: { type?: TriggerType }) {
  const Icon = type ? TRIGGER_ICONS[type] : Play
  return <Icon size={17} aria-hidden />
}

const TriggerNode = memo(function TriggerNode({ selected }: NodeProps<TriggerFlowNode>) {
  const type = useContext(CanvasContext)!.trigger
  return (
    <div className={`node trigger ${selected ? 'selected' : ''}`}>
      <span className="tile"><TriggerIcon type={type} /></span>
      <div className="node-text">
        <strong>{type ? TRIGGERS[type].label : 'Trigger'}</strong>
        <div className="node-summary">{type ? TRIGGERS[type].summary : 'What started the run'}</div>
      </div>
      <Handle type="source" position={Position.Bottom} isConnectable={false} />
    </div>
  )
})

const FIT = { maxZoom: 1, padding: 0.25 }

const nodeTypes = { step: StepNode, trigger: TriggerNode }

export const toFlowNode = (step: Step & { position: { x: number; y: number } }): StepFlowNode => ({
  id: step.id, type: 'step', position: step.position, data: { type: step.type, config: step.config },
})

/** Above the first step. Its place is not saved. */
export function triggerNode(steps: { position: { x: number; y: number } }[]): TriggerFlowNode {
  const top = steps.reduce<{ x: number; y: number } | null>(
    (best, s) => (best === null || s.position.y < best.y ? s.position : best), null) ?? { x: 0, y: ROW }
  return { id: TRIGGER, type: 'trigger', position: { x: top.x, y: top.y - ROW }, data: {}, deletable: false }
}

export const edgeId = (edge: Edge) => `${edge.from}->${edge.to}${edge.port ? `:${edge.port}` : ''}`

/** The saved edges, and one from the trigger to each step that nothing else leads to. */
export function toFlowEdges(ids: string[], edges: Edge[], selected: string[] = []): FlowEdge[] {
  const arrow = { type: MarkerType.ArrowClosed, width: 16, height: 16 }
  return [
    ...edges.map((e) => ({
      id: edgeId(e), source: e.from, sourceHandle: e.port ?? null, target: e.to, markerEnd: arrow,
      selected: selected.includes(edgeId(e)), className: e.port === 'error' ? 'error-path' : undefined,
    })),
    ...roots(ids, edges).map((id) => ({
      id: `${TRIGGER}->${id}`, source: TRIGGER, target: id, markerEnd: arrow, deletable: false, selectable: false,
      focusable: false,
    })),
  ]
}

export function Canvas({ info, children, ...props }: { info: CanvasInfo } & ReactFlowProps<CanvasNode, FlowEdge>) {
  return (
    <CanvasContext.Provider value={info}>
      <ReactFlow<CanvasNode, FlowEdge> nodeTypes={nodeTypes} fitView
        fitViewOptions={FIT} minZoom={0.2} {...props}>
        <Background variant={BackgroundVariant.Dots} gap={20} size={1.2} />
        <Controls showInteractive={false} fitViewOptions={FIT} />
        {children}
      </ReactFlow>
    </CanvasContext.Provider>
  )
}
