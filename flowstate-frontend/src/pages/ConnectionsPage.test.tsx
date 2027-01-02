import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { beforeEach, expect, test, vi } from 'vitest'
import { api } from '../lib/api'
import type { Connection, Connections } from '../lib/types'
import { leave } from '../lib/leave'
import { ConnectionsPage } from './ConnectionsPage'

vi.mock('../lib/leave', () => ({ leave: vi.fn() }))

const shop: Connection = {
  id: 4, app: 'mock', name: 'shop', status: 'connected', hosts: ['https://api.mock.test'], header: null,
  createdAt: '2026-12-27T10:00:00Z', usedBy: [],
}
const crm: Connection = { ...shop, id: 5, app: 'generic', name: 'crm', header: 'X-Key' }
const overview = (more: Partial<Connections> = {}): Connections => ({
  ready: true,
  apps: [
    { id: 'generic', label: 'Any API with a key', kind: 'api_key', hosts: [], missing: [], callback: null },
    { id: 'mock', label: 'Mock app', kind: 'oauth2', hosts: ['https://api.mock.test'], missing: [], callback: 'https://me.test/oauth/callback/mock' },
  ],
  connections: [],
  ...more,
})

const load = vi.spyOn(api, 'connections')
const authorize = vi.spyOn(api, 'authorize')
const addKey = vi.spyOn(api, 'addKey')
const replaceKey = vi.spyOn(api, 'replaceKey')
const remove = vi.spyOn(api, 'removeConnection')
const secrets = vi.spyOn(api, 'secrets')
const installations = vi.spyOn(api, 'installations')
const saveSecret = vi.spyOn(api, 'saveSecret')

function open(data: Connections, at = '/connections') {
  load.mockResolvedValue(data)
  render(<RouterProvider router={createMemoryRouter([{ path: '/connections', element: <ConnectionsPage /> }], { initialEntries: [at] })} />)
}

beforeEach(() => {
  vi.clearAllMocks()
  authorize.mockResolvedValue({ url: 'https://mock.test/authorize?x' })
  addKey.mockResolvedValue(crm)
  replaceKey.mockResolvedValue(crm)
  remove.mockResolvedValue(undefined)
  secrets.mockResolvedValue([])
  installations.mockResolvedValue({ apps: [] })
  saveSecret.mockResolvedValue(undefined)
})

test('an app is connected by signing in there', async () => {
  open(overview())
  await userEvent.click(await screen.findByRole('button', { name: /Mock app/ }))
  expect(screen.getByText('https://me.test/oauth/callback/mock')).toBeInTheDocument()
  await userEvent.clear(screen.getByLabelText('Name'))
  await userEvent.type(screen.getByLabelText('Name'), 'shop')
  await userEvent.click(screen.getByRole('button', { name: 'Sign in to Mock app' }))

  expect(authorize).toHaveBeenCalledWith({ app: 'mock', name: 'shop' })
  expect(leave).toHaveBeenCalledWith('https://mock.test/authorize?x')
})

test('a key is stored with the hosts it may go to', async () => {
  open(overview())
  await userEvent.click(await screen.findByRole('button', { name: /Any API with a key/ }))
  await userEvent.clear(screen.getByLabelText('Name'))
  await userEvent.type(screen.getByLabelText('Name'), 'crm')
  await userEvent.type(screen.getByLabelText('Key'), 's3cret')
  await userEvent.type(screen.getByLabelText('Hosts'), 'api.crm.test{Enter}eu.crm.test')
  await userEvent.click(screen.getByRole('button', { name: 'Save key' }))

  expect(screen.queryByLabelText('Key')).not.toBeInTheDocument()
  expect(addKey).toHaveBeenCalledWith({
    app: 'generic', name: 'crm', key: 's3cret', hosts: ['api.crm.test', 'eu.crm.test'], header: 'Authorization', prefix: 'Bearer ',
  })
})

test('a key is typed where it cannot be read', async () => {
  open(overview())
  await userEvent.click(await screen.findByRole('button', { name: /Any API with a key/ }))
  expect(screen.getByLabelText('Key')).toHaveAttribute('type', 'password')
})

test('lost access is shown, and regained by signing in again', async () => {
  open(overview({ connections: [{ ...shop, status: 'reconnect_needed' }, crm] }))
  const row = (await screen.findByText('shop')).closest('li')!
  expect(within(row).getByText('reconnect needed')).toBeInTheDocument()
  await userEvent.click(within(row).getByRole('button', { name: 'Reconnect shop' }))

  expect(authorize).toHaveBeenCalledWith({ id: 4 })
  expect(leave).toHaveBeenCalled()
})

test('a stored key can be replaced', async () => {
  open(overview({ connections: [crm] }))
  await userEvent.click(await screen.findByRole('button', { name: 'Replace key of crm' }))
  await userEvent.type(screen.getByLabelText('New key for crm'), 'n3w')
  await userEvent.click(screen.getByRole('button', { name: 'Save key' }))

  expect(replaceKey).toHaveBeenCalledWith(5, 'n3w')
})

test('deleting warns about the workflows that would fail', async () => {
  const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true)
  open(overview({ connections: [{ ...shop, usedBy: ['orders', 'digest'] }] }))
  await userEvent.click(await screen.findByRole('button', { name: 'Delete shop' }))
  expect(confirm.mock.calls[0]![0]).toContain('orders, digest')
  expect(remove).not.toHaveBeenCalled()

  await userEvent.click(screen.getByRole('button', { name: 'Delete shop' }))
  expect(remove).toHaveBeenCalledWith(4)
})

test('what the server still needs is named', async () => {
  open(overview({ apps: [{ ...overview().apps[1]!, missing: ['FLOWSTATE_OAUTH_MOCK_CLIENT_ID'] }] }))
  await userEvent.click(await screen.findByRole('button', { name: /Mock app/ }))
  expect(screen.getByText('FLOWSTATE_OAUTH_MOCK_CLIENT_ID')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Sign in to Mock app' })).toBeDisabled()
})

test('without a key to encrypt with, nothing can be connected', async () => {
  open(overview({ ready: false }))
  expect(await screen.findByText('FLOWSTATE_ENCRYPTION_KEY')).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: /Mock app/ })).not.toBeInTheDocument()
})

test.each([['?connected', /Connected/], ['?failed=denied', /did not allow/], ['?failed=odd', /did not work/]])(
  'coming back with %s says how it went', async (query, words) => {
    open(overview(), `/connections${query}`)
    expect(await screen.findByText(words)).toBeInTheDocument()
  })

test('a secret is saved under a name, and only the name is shown afterwards', async () => {
  secrets.mockResolvedValueOnce([]).mockResolvedValue(['MY_WEBHOOK_SECRET'])
  open(overview())
  await userEvent.type(await screen.findByLabelText('Secret name'), 'my_webhook_secret')
  await userEvent.type(screen.getByLabelText('Secret value'), 'whsec_abc')
  await userEvent.click(screen.getByRole('button', { name: 'Save secret' }))

  expect(saveSecret).toHaveBeenCalledWith('MY_WEBHOOK_SECRET', 'whsec_abc')
  expect(await screen.findByText('MY_WEBHOOK_SECRET')).toBeInTheDocument()
  expect(screen.getByLabelText('Secret value')).toHaveValue('')
})

test('for an app that connecting installs, the events button signs in like any connection', async () => {
  installations.mockResolvedValue({
    apps: [{ id: 'slack', label: 'Slack', connects: true, missing: [], callback: 'c', eventsUrl: 'e', installations: [] }],
  })
  open(overview())
  await userEvent.click(await screen.findByRole('button', { name: 'Connect Slack' }))

  expect(authorize).toHaveBeenCalledWith({ app: 'slack', name: 'Slack' })
})
