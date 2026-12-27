import { ReactFlowProvider } from '@xyflow/react'
import { fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { expect, test, vi } from 'vitest'
import { api } from '../lib/api'
import type { Catalog, Field, Run, Step, Undo, UndoItem, Workflow } from '../lib/types'
import { Editor } from './EditorPage'
import { RunPage } from './RunPage'

const field = (name: string, label: string, kind: Field['kind'], required = true): Field =>
  ({ name, label, kind, required, help: '', placeholder: '', options: [] })
const catalog: Catalog = {
  steps: [{
    type: 'http', allowsSecrets: true,
    info: {
      label: 'HTTP request', description: '', freeForm: false, ports: [], plainExit: true,
      fields: [field('url', 'URL', 'TEXT'), field('undo', 'Undo request', 'UNDO', false)],
    },
  }],
  webhookSecrets: {}, secrets: [], connections: ['books'],
}
const step: Step = { id: 'invoice', type: 'http', config: { url: 'https://api.example.com/invoices' }, position: { x: 0, y: 0 } }

function show(element: React.ReactNode, path = '/', at = '/') {
  render(<RouterProvider router={createMemoryRouter([{ path, element }], { initialEntries: [at] })} />)
}

test('an undo request is added to an http step and saved with it', async () => {
  const workflow: Workflow = {
    id: 1, name: 'orders', enabled: false, version: 1, hookPath: '/hooks/x', connector: 'generic',
    secretEnv: 'PAY_WEBHOOK_SECRET', nodes: [step], edges: [], problems: [],
  }
  const save = vi.spyOn(api, 'save').mockResolvedValue({ ...workflow, version: 2 })
  show(
    <ReactFlowProvider>
      <Editor initial={workflow} catalog={catalog} initialSample={{ body: null, receivedAt: null, listeningUntil: null }} />
    </ReactFlowProvider>,
  )
  fireEvent.click(screen.getByText('invoice'))
  await screen.findByRole('complementary', { name: 'Step settings' })

  await userEvent.click(screen.getByRole('button', { name: 'Add an undo request' }))
  const undo = within(screen.getByRole('group', { name: 'Undo request' }))
  await userEvent.type(undo.getByLabelText('URL'), 'https://api.example.com/invoices/1')
  await userEvent.selectOptions(undo.getByLabelText(/Connection/), 'books')
  await userEvent.click(screen.getByRole('button', { name: 'Save' }))

  expect(save.mock.calls[0]![2].nodes[0]!.config.undo)
    .toEqual({ method: 'DELETE', url: 'https://api.example.com/invoices/1', connection: 'books' })
})

const run: Run = {
  run: { id: 5, workflowId: 1, workflow: 'orders', status: 'parked', createdAt: '2026-12-27T10:00:00Z', finishedAt: '2026-12-27T10:00:01Z' },
  nodes: [step], edges: [], body: '{}', steps: [],
}
const item = (state: UndoItem['state'], id: number | null, node = 'invoice'): UndoItem => ({
  id, node, item: -1, state, note: state === 'cant' ? 'an email cannot be unsent' : null,
  method: state === 'cant' ? null : 'DELETE', url: state === 'cant' ? null : 'https://api.example.com/invoices/7', body: null,
})
const undo = (status: Undo['status'], ...items: UndoItem[]): Undo => ({ available: true, status, items, record: [] })

test('nothing is sent until the preview is confirmed', async () => {
  vi.spyOn(api, 'catalog').mockResolvedValue(catalog)
  vi.spyOn(api, 'run').mockResolvedValue(run)
  vi.spyOn(api, 'undo').mockResolvedValue(undo(null, item('pending', null), item('cant', null, 'mail')))
  const start = vi.spyOn(api, 'startUndo').mockResolvedValue(undo('done', item('done', 1)))
  show(<RunPage />, '/runs/:id', '/runs/5')

  await userEvent.click(await screen.findByRole('button', { name: 'Undo…' }))

  expect(screen.getByText('DELETE https://api.example.com/invoices/7')).toBeInTheDocument()
  expect(screen.getByText(/an email cannot be unsent/)).toBeInTheDocument()
  expect(start).not.toHaveBeenCalled()

  await userEvent.click(screen.getByRole('button', { name: 'Undo 1 request' }))

  expect(start).toHaveBeenCalledWith(5)
  expect(await screen.findByText('undone')).toBeInTheDocument()
})

test('an unknown outcome is put to the owner, and the run cannot be tried again', async () => {
  vi.spyOn(api, 'catalog').mockResolvedValue(catalog)
  vi.spyOn(api, 'run').mockResolvedValue(run)
  vi.spyOn(api, 'undo').mockResolvedValue(undo('stopped', item('unknown', 3)))
  const decide = vi.spyOn(api, 'decideUndo').mockResolvedValue(undo('done', item('done', 3)))
  show(<RunPage />, '/runs/:id', '/runs/5')

  await userEvent.click(await screen.findByRole('button', { name: 'It happened' }))

  expect(decide).toHaveBeenCalledWith(5, 3, 'done')
  expect(screen.queryByRole('button', { name: /Try again from/ })).not.toBeInTheDocument()
})
