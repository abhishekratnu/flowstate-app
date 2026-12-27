import { ReactFlowProvider } from '@xyflow/react'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { beforeEach, expect, test, vi } from 'vitest'
import { api, ApiError } from '../lib/api'
import type { Catalog, Draft, Step, Workflow } from '../lib/types'
import { Editor } from './EditorPage'

const field = { required: false, help: '', placeholder: '', options: [] }
const catalog: Catalog = {
  steps: [
    { type: 'log', allowsSecrets: false, info: { label: 'Log', description: '', freeForm: false, fields: [{ ...field, name: 'message', label: 'Message', kind: 'LONG_TEXT' }] } },
    { type: 'set', allowsSecrets: false, info: { label: 'Set data', description: '', freeForm: true, fields: [] } },
    { type: 'if', allowsSecrets: false, info: { label: 'If', description: '', freeForm: false, fields: [], ports: ['true', 'false'], plainExit: false } },
    { type: 'switch', allowsSecrets: false, info: { label: 'Switch', description: '', freeForm: false, fields: [{ ...field, name: 'cases', label: 'Cases', kind: 'LIST' }], ports: ['default'], casesField: 'cases', plainExit: false } },
  ],
  webhookSecrets: { generic: ['A_WEBHOOK_SECRET'] }, secrets: [],
}
const step = (id: string, config = {}): Step => ({ id, type: 'log', config, position: { x: 0, y: 0 } })
const workflow = (draft: Partial<Draft> = {}): Workflow => ({
  id: 1, name: 'orders', enabled: false, version: 1, hookPath: '/hooks/x', connector: 'generic',
  secretEnv: 'A_WEBHOOK_SECRET', nodes: [], edges: [], problems: [], ...draft,
})

const save = vi.spyOn(api, 'save')
const runNow = vi.spyOn(api, 'runNow')

function open(initial: Workflow) {
  const router = createMemoryRouter([{
    path: '/',
    element: (
      <ReactFlowProvider>
        <Editor initial={initial} catalog={catalog} initialSample={{ body: null, receivedAt: null, listeningUntil: null }} />
      </ReactFlowProvider>
    ),
  }])
  render(<RouterProvider router={router} />)
}

const palette = (name: string) => within(screen.getByRole('navigation', { name: 'Add a step' })).getByText(name)
const pressSave = () => userEvent.click(screen.getByRole('button', { name: 'Save' }))

beforeEach(() => {
  save.mockReset()
  save.mockImplementation(async (_id, version, draft) => ({ ...workflow(draft), version: version + 1 }))
})

test('steps added one after another are joined, set up and saved', async () => {
  open(workflow())
  expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()

  await userEvent.click(palette('Set data'))
  await userEvent.click(palette('Log'))
  await userEvent.type(screen.getByLabelText(/^Message/), 'hello')
  await pressSave()

  const [, version, draft] = save.mock.calls[0]!
  expect(version).toBe(1)
  expect(draft.nodes.map((n) => [n.id, n.config])).toEqual([['set', {}], ['log', { message: 'hello' }]])
  expect(draft.edges).toEqual([{ from: 'set', to: 'log' }])
  expect(await screen.findByText('Saved, version 2')).toBeInTheDocument()
})

test('deleting the step in the middle joins the others', async () => {
  open(workflow({
    nodes: [step('a'), step('b'), step('c')], edges: [{ from: 'a', to: 'b' }, { from: 'b', to: 'c' }],
  }))
  fireEvent.click(screen.getByText('b')) // user-event's mousedown lacks what d3-drag reads
  await userEvent.click(await screen.findByRole('button', { name: 'Delete step' }))
  await pressSave()

  expect(save.mock.calls[0]![2].nodes.map((n) => n.id)).toEqual(['a', 'c'])
  expect(save.mock.calls[0]![2].edges).toEqual([{ from: 'a', to: 'c' }])
})

test('a refused save keeps the changes and shows which step is wrong', async () => {
  save.mockRejectedValue(new ApiError(400, [{ node: 'a', message: 'message is bad' }]))
  open(workflow({ nodes: [step('a', { message: 'x' })] }))
  fireEvent.click(screen.getByText('a')) // user-event's mousedown lacks what d3-drag reads
  await userEvent.type(await screen.findByLabelText(/^Message/), 'y')
  await pressSave()

  await waitFor(() => expect(screen.getAllByText('message is bad')).not.toHaveLength(0))
  expect(screen.getByLabelText(/^Message/)).toHaveValue('xy')
  expect(screen.getByText('Unsaved changes')).toBeInTheDocument()
})

test('steps added after an If take one exit each', async () => {
  open(workflow({ nodes: [{ id: 'if', type: 'if', config: {}, position: { x: 0, y: 0 } }] }))
  expect(screen.getByText('true')).toBeInTheDocument()

  fireEvent.click(screen.getByText('if', { selector: '.node code' })) // user-event's mousedown lacks what d3-drag reads
  await userEvent.click(palette('Log'))
  fireEvent.click(screen.getByText('if', { selector: '.node code' }))
  await userEvent.click(palette('Log'))
  await pressSave()

  expect(save.mock.calls[0]![2].edges).toEqual([{ from: 'if', to: 'log', port: 'true' }, { from: 'if', to: 'log2', port: 'false' }])
})

test('renaming a switch case keeps its arrow', async () => {
  open(workflow({
    nodes: [{ id: 'sw', type: 'switch', config: { cases: ['a'] }, position: { x: 0, y: 0 } }, step('next')],
    edges: [{ from: 'sw', to: 'next', port: 'a' }],
  }))
  fireEvent.click(screen.getByText('sw'))
  await userEvent.type(await screen.findByLabelText(/^Cases/), 'b')
  await pressSave()

  expect(save.mock.calls[0]![2].nodes[0]!.config).toEqual({ cases: ['ab'] })
  expect(save.mock.calls[0]![2].edges).toEqual([{ from: 'sw', to: 'next', port: 'ab' }])
})

test('a workflow can be set to run on a schedule, without a secret or sample', async () => {
  open(workflow())
  await userEvent.selectOptions(screen.getByLabelText('Starts'), 'schedule')
  expect(screen.queryByLabelText('Signing secret')).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Listen for an event' })).not.toBeInTheDocument()

  await userEvent.clear(screen.getByLabelText('When'))
  await userEvent.type(screen.getByLabelText('When'), '30 8 * * *')
  await userEvent.clear(screen.getByLabelText('Time zone'))
  await userEvent.type(screen.getByLabelText('Time zone'), 'Asia/Kolkata')
  await userEvent.click(palette('Log'))
  await pressSave()

  expect(save.mock.calls[0]![2].trigger).toEqual({ type: 'schedule', cron: '30 8 * * *', timeZone: 'Asia/Kolkata' })
})

test('a manual workflow is run with Run now', async () => {
  runNow.mockRejectedValue(new ApiError(400, [{ node: null, message: 'not ready' }]))
  open(workflow({ trigger: { type: 'manual' }, nodes: [step('a')] }))
  expect(screen.queryByRole('button', { name: 'Test run' })).not.toBeInTheDocument()

  await userEvent.click(screen.getByRole('button', { name: 'Run now' }))

  expect(runNow).toHaveBeenCalledWith(1)
  expect(await screen.findAllByText('not ready')).not.toHaveLength(0)
})
