import type {
  InstallableApp, Catalog, Connection, Connections, Draft, NewKey, Problem, Run, Undo, RunSummary, Sample, Step, Edge, Summary, Template, TestResult, Version, Workflow,
} from './types'

export class ApiError extends Error {
  readonly status: number
  readonly problems: Problem[]

  constructor(status: number, problems: Problem[]) {
    super(problems.map((p) => (p.node ? `${p.node}: ${p.message}` : p.message)).join('. '))
    this.status = status
    this.problems = problems
  }
}

interface Csrf {
  headerName: string
  token: string
}

let csrf: Csrf | null = null

async function fail(response: Response): Promise<never> {
  if (response.status === 401) {
    throw new ApiError(401, [{ node: null, message: 'You are signed out' }])
  }
  const body: unknown = await response.json().catch(() => null)
  const errors = (body as { errors?: Problem[] } | null)?.errors
  throw new ApiError(
    response.status,
    errors ?? [{ node: null, message: response.status === 404 ? 'Not found' : `The server answered ${response.status}` }],
  )
}

async function send(method: string, path: string, body?: string, type = 'application/json'): Promise<Response> {
  if (method === 'GET') {
    const response = await fetch(path)
    return response.ok ? response : fail(response)
  }
  for (let attempt = 0; ; attempt++) {
    if (!csrf) {
      const answer = await fetch('/api/csrf')
      csrf = answer.ok ? ((await answer.json()) as Csrf) : await fail(answer)
    }
    const response = await fetch(path, {
      method,
      body,
      headers: { [csrf.headerName]: csrf.token, ...(body === undefined ? {} : { 'Content-Type': type }) },
    })
    if (response.ok) {
      return response
    }
    // signing in again changes the token
    csrf = response.status === 403 || response.status === 401 ? null : csrf
    if (response.status !== 403 || attempt > 0) {
      return fail(response)
    }
  }
}

async function json<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await send(method, path, body === undefined ? undefined : JSON.stringify(body))
  return (await response.json()) as T
}

export const api = {
  catalog: () => json<Catalog>('GET', '/api/catalog'),

  workflows: () => json<Summary[]>('GET', '/api/workflows'),
  workflow: (id: number) => json<Workflow>('GET', `/api/workflows/${id}`),
  create: (draft: Draft) => json<Workflow>('POST', '/api/workflows', draft),
  save: (id: number, version: number, draft: Draft) => json<Workflow>('PUT', `/api/workflows/${id}`, { version, ...draft }),
  setEnabled: (id: number, on: boolean) => json<Workflow>('POST', `/api/workflows/${id}/${on ? 'enable' : 'disable'}`),
  remove: async (id: number) => void (await send('DELETE', `/api/workflows/${id}`)),
  versions: (id: number) => json<Version[]>('GET', `/api/workflows/${id}/versions`),
  version: (id: number, version: number) => json<Workflow>('GET', `/api/workflows/${id}/versions/${version}`),
  importYaml: async (yaml: string) =>
    (await (await send('POST', '/api/workflows/import', yaml, 'application/yaml')).json()) as Summary[],

  sample: (id: number) => json<Sample>('GET', `/api/workflows/${id}/sample`),
  saveSample: async (id: number, body: string, event?: string | null) =>
    (await (await send('PUT', `/api/workflows/${id}/sample${event ? `?event=${encodeURIComponent(event)}` : ''}`, body,
      'text/plain;charset=UTF-8')).json()) as Sample,
  listen: (id: number) => json<Sample>('POST', `/api/workflows/${id}/listen`),
  stopListening: (id: number) => json<Sample>('DELETE', `/api/workflows/${id}/listen`),

  testStep: (test: { nodes: Step[]; edges: Edge[]; name: string; node: string; body: string; outputs: Record<string, unknown>; waitSample?: string; event?: string | null }) =>
    json<TestResult>('POST', '/api/test-step', test),
  testRun: (id: number) => json<{ runId: number }>('POST', `/api/workflows/${id}/test-run`),

  runNow: (id: number) => json<{ runId: number }>('POST', `/api/workflows/${id}/run`),

  templates: () => json<Template[]>('GET', '/api/templates'),
  useTemplate: (id: string, filled: { name: string; connector: string | null; secretEnv: string | null; values: Record<string, string> }) =>
    json<Workflow>('POST', `/api/templates/${id}`, filled),

  connections: () => json<Connections>('GET', '/api/connections'),
  addKey: (key: NewKey) => json<Connection>('POST', '/api/connections', key),
  replaceKey: (id: number, key: string) => json<Connection>('PUT', `/api/connections/${id}/key`, { key }),
  /** Gives the address of the app's page to send the browser to. */
  authorize: (what: { app: string; name: string } | { id: number }) =>
    json<{ url: string }>('POST', '/api/connections/authorize', what),
  removeConnection: async (id: number) => void (await send('DELETE', `/api/connections/${id}`)),

  secrets: () => json<string[]>('GET', '/api/secrets'),
  saveSecret: async (name: string, value: string) =>
    void (await send('PUT', `/api/secrets/${encodeURIComponent(name)}`, JSON.stringify({ value }))),
  removeSecret: async (name: string) => void (await send('DELETE', `/api/secrets/${encodeURIComponent(name)}`)),

  installations: () => json<{ apps: InstallableApp[] }>('GET', '/api/installations'),
  /** Gives the address of the app's page to send the browser to. */
  install: (app: string) => json<{ url: string }>('POST', '/api/installations', { app }),
  disconnect: async (id: number) => void (await send('DELETE', `/api/installations/${id}`)),

  runs: (workflowId?: number) => json<RunSummary[]>('GET', `/api/runs${workflowId === undefined ? '' : `?workflowId=${workflowId}`}`),
  run: (id: number) => json<Run>('GET', `/api/runs/${id}`),
  replay: (id: number) => json<Run>('POST', `/api/runs/${id}/replay`),
  undo: (id: number) => json<Undo>('GET', `/api/runs/${id}/undo`),
  startUndo: (id: number) => json<Undo>('POST', `/api/runs/${id}/undo`),
  decideUndo: (id: number, action: number, decision: 'send-again' | 'done') =>
    json<Undo>('POST', `/api/runs/${id}/undo/actions/${action}`, { decision }),

  signOut: async () => void (await send('POST', '/logout')),
}
