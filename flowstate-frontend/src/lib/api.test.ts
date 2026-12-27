import { beforeEach, expect, test, vi } from 'vitest'

const answer = (status: number, body: unknown) => new Response(JSON.stringify(body), { status })
const token = (value: string) => answer(200, { headerName: 'X-CSRF-TOKEN', token: value })

let api: typeof import('./api').api
const fetch = vi.fn<typeof globalThis.fetch>()

beforeEach(async () => {
  vi.resetModules() // forgets the token
  fetch.mockReset()
  vi.stubGlobal('fetch', fetch)
  api = (await import('./api')).api
})

test('a change carries the token, which is fetched once', async () => {
  fetch.mockResolvedValueOnce(token('t1')).mockImplementation(async () => answer(200, {}))
  await api.setEnabled(1, true)
  await api.setEnabled(1, false)
  expect(fetch.mock.calls.map((call) => call[0])).toEqual([
    '/api/csrf', '/api/workflows/1/enable', '/api/workflows/1/disable',
  ])
  expect(fetch.mock.calls[2]![1]!.headers).toEqual({ 'X-CSRF-TOKEN': 't1' })
})

test('a stale token is replaced and the change sent once more', async () => {
  fetch
    .mockResolvedValueOnce(token('old')).mockResolvedValueOnce(answer(403, {}))
    .mockResolvedValueOnce(token('new')).mockResolvedValueOnce(answer(200, { id: 1 }))
  await api.setEnabled(1, true)
  expect(fetch.mock.calls[3]![1]!.headers).toEqual({ 'X-CSRF-TOKEN': 'new' })
})

test('a refusal keeps the step each problem is in', async () => {
  fetch.mockResolvedValueOnce(token('t')).mockResolvedValueOnce(answer(400, { errors: [{ node: 'a', message: 'bad' }] }))
  await expect(api.setEnabled(1, true)).rejects.toMatchObject({ status: 400, problems: [{ node: 'a', message: 'bad' }] })
})

test('being signed out is told apart', async () => {
  fetch.mockResolvedValueOnce(answer(401, {}))
  await expect(api.workflows()).rejects.toMatchObject({ status: 401 })
})
