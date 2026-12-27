/** The shapes the REST API sends and takes. */

export type Config = Record<string, unknown>

export interface Step {
  id: string
  type: string
  config: Config
  position: { x: number; y: number } | null
}

export interface Edge {
  from: string
  to: string
  /** the exit of `from` it leaves by; absent for the ordinary one */
  port?: string | null
}

/** What starts a workflow. A cron and time zone are for schedules. */
export interface Trigger {
  type: TriggerType
  cron?: string | null
  timeZone?: string | null
}

export type TriggerType = 'webhook' | 'schedule' | 'manual'

/** The part of a workflow that is edited and saved. */
export interface Draft {
  name: string
  connector: string | null
  secretEnv: string | null
  nodes: Step[]
  edges: Edge[]
  /** the workflow started when a run of this one is parked */
  onFailure?: number | null
  /** absent means a webhook */
  trigger?: Trigger
}

export interface Problem {
  node: string | null
  message: string
}

export interface Summary {
  id: number
  name: string
  enabled: boolean
  version: number
  hookPath: string
  startedBy: TriggerType
}

export interface Workflow extends Omit<Summary, 'startedBy'>, Draft {
  problems: Problem[]
}

export interface Version {
  version: number
  savedAt: string
}

export type FieldKind = 'TEXT' | 'LONG_TEXT' | 'CHOICE' | 'PAIRS' | 'VALUE' | 'LIST'

export interface Field {
  name: string
  label: string
  kind: FieldKind
  required: boolean
  help: string
  placeholder: string
  options: string[]
}

export interface StepType {
  type: string
  allowsSecrets: boolean
  info: {
    label: string; description: string; fields: Field[]; freeForm: boolean
    ports?: string[]; casesField?: string | null; plainExit?: boolean
  }
}

export interface Catalog {
  steps: StepType[]
  webhookSecrets: Record<string, string[]>
  secrets: string[]
}

export interface Sample {
  body: string | null
  receivedAt: string | null
  listeningUntil: string | null
}

export interface TestResult {
  output: unknown
  stops: boolean
  waitFor: string | null
  port?: string | null
  error: string | null
}

export type RunStatus = 'queued' | 'running' | 'waiting' | 'retrying' | 'succeeded' | 'parked'

export interface RunSummary {
  id: number
  workflowId: number | null
  workflow: string
  status: RunStatus
  createdAt: string
  finishedAt: string | null
}

export interface RunStep {
  nodeId: string
  /** the loop item it worked on, or -1 outside a loop */
  item: number
  type: string
  status: 'running' | 'waiting' | 'succeeded' | 'failed'
  attempts: number
  /** JSON as text */
  output: string | null
  error: string | null
  startedAt: string
  finishedAt: string | null
}

export interface Run {
  run: RunSummary
  nodes: Step[]
  edges: Edge[]
  steps: RunStep[]
  body: string
}

export interface Blank {
  name: string
  label: string
  kind: 'text' | 'timezone'
  initial: string
  help: string
}

export interface Template {
  id: string
  name: string
  description: string
  trigger: TriggerType
  blanks: Blank[]
}
