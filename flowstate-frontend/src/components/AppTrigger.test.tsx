import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test, vi } from 'vitest'
import type { Catalog, Trigger } from '../lib/types'
import { TriggerPanel } from './TriggerPanel'

const catalog: Catalog = {
  steps: [], webhookSecrets: {}, secrets: [],
  appTriggers: [{ app: 'github', label: 'GitHub', accounts: ['ann'], events: [{ id: 'issues', label: 'Issues' }, { id: 'push', label: 'Pushes' }] }],
}

function open(trigger: Trigger) {
  const onChange = vi.fn()
  render(<TriggerPanel trigger={trigger} hookPath="/hooks/x" connector="github" secretEnv={null} catalog={catalog}
    problems={[]} sample={{ body: null, receivedAt: null, listeningUntil: null }} onChange={onChange}
    onListen={vi.fn()} onSaveSample={vi.fn()} />)
  return onChange
}

test('choosing an app event takes the app and drops the secret', async () => {
  const onChange = open({ type: 'webhook' })
  await userEvent.selectOptions(screen.getByLabelText('Starts'), 'app')
  expect(onChange).toHaveBeenCalledWith({ trigger: { type: 'app' }, connector: 'github', secretEnv: null })
})

test('all events by default, or the ones ticked', async () => {
  const onChange = open({ type: 'app', events: ['issues'] })
  expect(screen.getByText('Events from ann.')).toBeInTheDocument()
  await userEvent.click(screen.getByLabelText('Pushes'))
  expect(onChange).toHaveBeenCalledWith({ trigger: { type: 'app', events: ['issues', 'push'] } })
  await userEvent.click(screen.getByLabelText('All events'))
  expect(onChange).toHaveBeenCalledWith({ trigger: { type: 'app', events: null } })
})
