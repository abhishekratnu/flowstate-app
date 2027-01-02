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
  /** for an app: the kinds of event that start it; absent for all of them */
  events?: string[] | null
}

export type TriggerType = 'webhook' | 'schedule' | 'manual' | 'app'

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

export type FieldKind = 'TEXT' | 'LONG_TEXT' | 'CHOICE' | 'PAIRS' | 'VALUE' | 'LIST' | 'CONNECTION' | 'ADDRESS' | 'WEBHOOK_SECRET' | 'UNDO'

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
  /** names of the connections a step can use */
  connections?: string[]
  appTriggers?: AppTrigger[]
}

/** An app whose events can start a workflow. */
export interface AppTrigger {
  app: string
  label: string
  events: { id: string; label: string }[]
  /** the accounts connected */
  accounts: string[]
}

/** An app that is installed on the user's account there. */
export interface InstallableApp {
  id: string
  label: string
  /** variables the server still needs */
  /** Connecting an account is what installs it, as with Slack. */
  connects?: boolean
  missing: string[]
  /** the addresses to register with the app */
  callback: string
  eventsUrl: string
  installations: { id: number; account: string; suspended: boolean; createdAt: string }[]
}

export interface Sample {
  body: string | null
  receivedAt: string | null
  listeningUntil: string | null
  /** what kind of event, for an app that says */
  event?: string | null
}

export interface TestResult {
  output: unknown
  stops: boolean
  waitFor: string | null
  port?: string | null
  error: string | null
}

export type RunStatus = 'queued' | 'running' | 'waiting' | 'retrying' | 'paused' | 'succeeded' | 'parked'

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
  status: 'running' | 'waiting' | 'paused' | 'succeeded' | 'failed'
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
  /** whose events it is written for, or null for any */
  connector: string | null
  blanks: Blank[]
}

/** An app that can be connected. */
export interface ConnectableApp {
  id: string
  label: string
  kind: 'oauth2' | 'api_key'
  /** empty if the owner says where a key may be sent */
  hosts: string[]
  /** variables the server still needs */
  missing: string[]
  /** the address to register with the app */
  callback: string | null
}

export interface Connection {
  id: number
  app: string
  name: string
  status: 'connected' | 'reconnect_needed'
  hosts: string[]
  /** the header a key is sent in; null for an app one signs in to */
  header: string | null
  createdAt: string
  /** names of workflows */
  usedBy: string[]
}

export interface Connections {
  /** whether the server has a key to encrypt with */
  ready: boolean
  apps: ConnectableApp[]
  connections: Connection[]
}

export interface NewKey {
  app: string
  name: string
  key: string
  hosts?: string[]
  header?: string
  prefix?: string
}

export interface UndoItem {
  id: number | null
  node: string
  item: number
  state: 'cant' | 'pending' | 'sending' | 'done' | 'failed' | 'unknown'
  method: string | null
  url: string | null
  body: string | null
  note: string | null
}

export interface Undo {
  available: boolean
  status: 'queued' | 'running' | 'stopped' | 'done' | null
  items: UndoItem[]
  record: { at: string; who: string; what: string }[]
}
