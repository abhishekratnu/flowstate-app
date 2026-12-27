import { ReactFlowProvider } from '@xyflow/react'
import { fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { expect, test, vi } from 'vitest'
import { api } from '../lib/api'
import type { Catalog, Field, Run, Step, Workflow } from '../lib/types'
import { Editor } from './EditorPage'
import { RunPage } from './RunPage'

const field = (name: string, label: string, kind: Field['kind'], required = true): Field =>
  ({ name, label, kind, required, help: '', placeholder: '', options: [] })
const catalog: Catalog = {
  steps: [{
    type: 'wait', allowsSecrets: false,
    info: {
      label: 'Wait for event', description: 'Pause', freeForm: false, ports: ['received', 'timeout'], plainExit: false,
      fields: [field('address', 'Address to send the event to', 'ADDRESS', false), field('secret-env', 'Signing secret', 'WEBHOOK_SECRET'),
        field('match', 'Field in the event', 'TEXT'), field('equals', 'Must equal', 'TEXT'), field('timeout', 'Give up after', 'TEXT')],
    },
  }],
  webhookSecrets: { generic: ['PAY_WEBHOOK_SECRET'] }, secrets: [],
}
const wait = (config: Record<string, unknown> = {}): Step => ({ id: 'payment', type: 'wait', config, position: { x: 0, y: 0 } })
const config = { 'secret-env': 'PAY_WEBHOOK_SECRET', match: 'order_id', equals: '{{trigger.body.order_id}}', timeout: '3d' }
const workflow = (nodes: Step[]): Workflow => ({
  id: 1, name: 'orders', enabled: false, version: 1, hookPath: '/hooks/x', connector: 'generic',
  secretEnv: 'PAY_WEBHOOK_SECRET', nodes, edges: [], problems: [],
})

function show(element: React.ReactNode, path = '/', at = '/') {
  render(<RouterProvider router={createMemoryRouter([{ path, element }], { initialEntries: [at] })} />)
}

async function openStep(initial: Workflow) {
  show(
    <ReactFlowProvider>
      <Editor initial={initial} catalog={catalog} initialSample={{ body: null, receivedAt: null, listeningUntil: null }} />
    </ReactFlowProvider>,
  )
  fireEvent.click(screen.getByText('payment'))
  await screen.findByRole('complementary', { name: 'Step settings' })
}

test('the address appears once the workflow is saved, and nothing is left unsaved', async () => {
  vi.spyOn(api, 'save').mockImplementation(async (_id, version, draft) => ({
    ...workflow(draft.nodes.map((n) => ({ ...n, config: { ...n.config, address: 'abc123' } }))), version: version + 1,
  }))
  await openStep(workflow([wait()]))
  expect(screen.getByText(/Save to get the address/)).toBeInTheDocument()

  await userEvent.selectOptions(screen.getByLabelText('Signing secret'), 'PAY_WEBHOOK_SECRET')
  await userEvent.click(screen.getByRole('button', { name: 'Save' }))

  expect(await screen.findByText(`${window.location.origin}/hooks/abc123`)).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()
})

test('testing a wait tries it on a typed sample instead of waiting', async () => {
  const testStep = vi.spyOn(api, 'testStep').mockResolvedValue({
    output: { match: 'order_id', value: 'A-1', found: true, matches: false, body: { order_id: 'B' } },
    stops: false, waitFor: null, port: null, error: null,
  })
  await openStep(workflow([wait({ ...config, address: 'abc123' })]))

  await userEvent.type(screen.getByLabelText(/Sample event/), '{{"order_id":"B"}')
  await userEvent.click(screen.getByRole('button', { name: 'Test this step' }))

  expect(testStep.mock.calls[0]![0].waitSample).toBe('{"order_id":"B"}')
  expect(await screen.findByText(/would not match.*order_id.*A-1/)).toBeInTheDocument()
})

test('a waiting run says what it waits for and until when', async () => {
  const run: Run = {
    run: { id: 5, workflowId: 1, workflow: 'orders', status: 'waiting', createdAt: '2026-12-27T10:00:00Z', finishedAt: null },
    nodes: [wait(config)], edges: [], body: '{}',
    steps: [{
      nodeId: 'payment', item: -1, type: 'wait', status: 'waiting', attempts: 1, error: null,
      startedAt: '2026-12-27T10:00:00Z', finishedAt: null,
      output: JSON.stringify({ address: '/hooks/abc123', match: 'order_id', equals: 'A-1', until: '2026-12-30T10:00:00Z' }),
    }],
  }
  vi.spyOn(api, 'run').mockResolvedValue(run)
  vi.spyOn(api, 'catalog').mockResolvedValue(catalog)

  show(<RunPage />, '/runs/:id', '/runs/5')

  const waiting = await screen.findByRole('status', { name: 'Waiting for' })
  expect(waiting).toHaveTextContent('order_id')
  expect(waiting).toHaveTextContent('A-1')
  expect(waiting).toHaveTextContent('/hooks/abc123')
  expect(waiting).toHaveTextContent(/until .*30/)
})
