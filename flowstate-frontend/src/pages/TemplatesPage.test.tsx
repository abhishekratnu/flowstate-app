import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { expect, test, vi } from 'vitest'
import { api } from '../lib/api'
import { TemplatesPage } from './TemplatesPage'

test('picking a template, filling its blanks and creating it opens the new workflow', async () => {
  vi.spyOn(api, 'templates').mockResolvedValue([{
    id: 'chat-alert', name: 'Chat alert', description: 'Post a message', trigger: 'webhook', connector: null,
    blanks: [
      { name: 'url', label: 'Address', kind: 'text', initial: '', help: '' },
      { name: 'message', label: 'Message', kind: 'text', initial: 'Hello', help: '' },
    ],
  }])
  vi.spyOn(api, 'catalog').mockResolvedValue({ steps: [], webhookSecrets: { generic: ['A', 'B'] }, secrets: [] })
  vi.spyOn(api, 'workflows').mockResolvedValue([
    { id: 1, name: 'Chat alert', enabled: false, version: 1, hookPath: '/hooks/x', startedBy: 'webhook' },
  ])
  const use = vi.spyOn(api, 'useTemplate').mockResolvedValue({ id: 7 } as never)
  const router = createMemoryRouter([
    { path: '/', element: <TemplatesPage /> },
    { path: '/workflows/:id', element: <p>editor</p> },
  ])
  render(<RouterProvider router={router} />)

  await userEvent.click(await screen.findByRole('button', { name: /Chat alert/ }))
  expect(screen.getByLabelText('Name')).toHaveValue('Chat alert 2')
  expect(screen.getByLabelText('Message')).toHaveValue('Hello')
  await userEvent.type(screen.getByLabelText('Address'), 'https://x.test/in')
  await userEvent.selectOptions(screen.getByLabelText('Signing secret'), 'B')
  await userEvent.click(screen.getByRole('button', { name: 'Create workflow' }))

  expect(use).toHaveBeenCalledWith('chat-alert', {
    name: 'Chat alert 2', connector: 'generic', secretEnv: 'B', values: { url: 'https://x.test/in', message: 'Hello' },
  })
  expect(await screen.findByText('editor')).toBeInTheDocument()
})
