import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { expect, test, vi } from 'vitest'
import type { Catalog, Config, Step } from '../lib/types'
import { PairsInput, ValueInput } from './fields'
import { StepPanel } from './StepPanel'

const catalog: Catalog = {
  steps: [{
    type: 'http', allowsSecrets: true,
    info: { label: 'HTTP request', description: '', freeForm: false, fields: [
      { name: 'url', label: 'URL', kind: 'TEXT', required: true, help: '', placeholder: '', options: [] },
      { name: 'connection', label: 'Connection', kind: 'CONNECTION', required: false, help: '', placeholder: '', options: [] },
      { name: 'method', label: 'Method', kind: 'CHOICE', required: false, help: '', placeholder: '', options: ['GET'] },
    ] },
  }],
  webhookSecrets: {}, secrets: ['CRM'], connections: ['shop', 'bank'],
}

function Panel({ seen, rename = vi.fn() }: { seen: (config: Config) => void; rename?: (id: string) => void }) {
  const [step, setStep] = useState<Step>({ id: 'call', type: 'http', config: { url: 'https://a.example/' }, position: null })
  return (
    <StepPanel step={step} taken={['first']} earlier={['first']} catalog={catalog} problems={[]}
      sample={'{"order": {"odd key": 1}}'} outputs={{ first: { who: 'Ada' } }} result={null} testing={false}
      onChange={(config) => { seen(config); setStep({ ...step, config }) }}
      onRename={rename} onTest={vi.fn()} onDelete={vi.fn()} />
  )
}

test('picking data inserts its expression at the cursor', async () => {
  const user = userEvent.setup()
  const seen = vi.fn()
  render(<Panel seen={seen} />)
  await user.click(screen.getByLabelText('URL'))
  await user.click(screen.getByRole('button', { name: 'who' }))
  expect(seen).toHaveBeenLastCalledWith({ url: 'https://a.example/{{steps.first.who}}' })
  await user.click(screen.getByRole('button', { name: 'Open order' }))
  await user.click(screen.getByRole('button', { name: 'odd key' }))
  expect(seen).toHaveBeenLastCalledWith({ url: "https://a.example/{{steps.first.who}}{{trigger.body.order['odd key']}}" })
})

test('a step can be given a connection, and rid of it', async () => {
  const seen = vi.fn()
  render(<Panel seen={seen} />)
  await userEvent.selectOptions(screen.getByLabelText(/^Connection/), 'bank')
  expect(seen).toHaveBeenLastCalledWith({ url: 'https://a.example/', connection: 'bank' })
  await userEvent.selectOptions(screen.getByLabelText(/^Connection/), 'None')
  expect(seen).toHaveBeenLastCalledWith({ url: 'https://a.example/' })
})

test('an emptied setting is taken out', async () => {
  const seen = vi.fn()
  render(<Panel seen={seen} />)
  await userEvent.clear(screen.getByLabelText('URL'))
  expect(seen).toHaveBeenLastCalledWith({})
})

test('a step is renamed only to a free, valid name', async () => {
  const user = userEvent.setup()
  const rename = vi.fn()
  render(<Panel seen={vi.fn()} rename={rename} />)
  const name = screen.getByLabelText('Name')
  for (const bad of ['first', 'a b']) {
    await user.clear(name)
    await user.type(name, `${bad}{Enter}`)
    expect(name).toHaveValue('call')
  }
  await user.clear(name)
  await user.type(name, 'send{Enter}')
  expect(rename.mock.calls).toEqual([['send']])
})

test('a value can be typed through forms that are not finished yet', async () => {
  const seen = vi.fn()
  function Host() {
    const [value, setValue] = useState<unknown>('')
    return <ValueInput label="v" value={value} onChange={(v) => { seen(v); setValue(v) }} />
  }
  render(<Host />)
  await userEvent.type(screen.getByLabelText('v'), '1.05')
  expect(seen).toHaveBeenLastCalledWith(1.05)
  await userEvent.clear(screen.getByLabelText('v'))
  await userEvent.type(screen.getByLabelText('v'), '{{"a": [[1]}')
  expect(seen).toHaveBeenLastCalledWith({ a: [1] })
})

test('a row without a name stays on screen but is not saved', async () => {
  const seen = vi.fn()
  function Host() {
    const [value, setValue] = useState<Config>({})
    return <PairsInput label="pairs" value={value} onChange={(v) => { seen(v); setValue(v) }} />
  }
  render(<Host />)
  await userEvent.click(screen.getByRole('button', { name: 'Add' }))
  expect(seen).toHaveBeenLastCalledWith({})
  await userEvent.type(screen.getByPlaceholderText('name'), 'who')
  await userEvent.type(screen.getByPlaceholderText('value'), 'Ada')
  expect(seen).toHaveBeenLastCalledWith({ who: 'Ada' })
})
