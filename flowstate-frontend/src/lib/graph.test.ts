import { expect, test } from 'vitest'
import { ancestors, canConnect, exitsOf, followExits, heal, layout, loopOf, newId, renameStep, roots } from './graph'
import type { Step } from './types'

const step = (id: string, config = {}): Step => ({ id, type: 'log', config, position: null })
const edge = (from: string, to: string) => ({ from, to })

test('ancestors are the steps that lead here, not those beside', () => {
  const edges = [edge('a', 'b'), edge('b', 'd'), edge('a', 'c')]
  expect([...ancestors('d', edges)].sort()).toEqual(['a', 'b'])
})

test('connections cannot repeat, go round or loop', () => {
  const edges = [edge('a', 'b'), edge('b', 'c')]
  expect(canConnect('a', 'c', edges)).toBe(true)
  expect(canConnect('a', 'b', edges)).toBe(false)
  expect(canConnect('c', 'a', edges)).toBe(false)
  expect(canConnect('a', 'a', edges)).toBe(false)
})

test('the trigger starts whatever nothing leads to', () => {
  expect(roots(['a', 'b', 'c'], [edge('a', 'b')])).toEqual(['a', 'c'])
})

test('new ids do not clash', () => {
  expect(newId('http', [])).toBe('http')
  expect(newId('http', ['http', 'http2'])).toBe('http3')
})

test('deleting a step joins its neighbours, whether or not its edges are already gone', () => {
  const removed = [edge('a', 'b'), edge('b', 'c')]
  expect(heal([], ['b'], removed)).toEqual([edge('a', 'c')])
  expect(heal(removed, ['b'], removed)).toEqual([edge('a', 'c')])
  expect(heal([edge('c', 'd')], ['b', 'c'], [...removed, edge('c', 'd')])).toEqual([edge('a', 'd')])
})

test('steps without a place get a row per level, and the rest stay put', () => {
  const placed = { ...step('c'), position: { x: 7, y: 9 } }
  const [a, b, c] = layout([step('a'), step('b'), placed], [edge('a', 'b')])
  expect(b!.position.y).toBeGreaterThan(a!.position.y)
  expect(c!.position).toEqual({ x: 7, y: 9 })
})

test('a new name is followed through edges and settings', () => {
  const renamed = renameStep([step('a'), step('b', { list: ['{{steps.a.x}}'] })], [edge('a', 'b')], 'a', 'z')
  expect(renamed.nodes[0]!.id).toBe('z')
  expect(renamed.nodes[1]!.config).toEqual({ list: ['{{steps.z.x}}'] })
  expect(renamed.edges).toEqual([edge('z', 'b')])
})

test('a step without a place never covers one that has been moved', () => {
  const at = (id: string, x: number, y: number) => ({ ...step(id), position: { x, y } })
  // c follows b, which sits lower than its level; d is free to go beside c
  const [, b, c, d] = layout([at('a', 0, 130), at('b', 0, 260), step('c'), step('d')],
    [edge('a', 'b'), edge('b', 'c'), edge('b', 'd')])
  expect(c!.position.y).toBeGreaterThan(b!.position.y)
  expect(d!.position).not.toEqual(c!.position)
  const [e, f] = layout([at('e', 0, 0), step('f')], [])
  expect(f!.position).not.toEqual(e!.position)
})

test('the exits of a step come from its kind and, for a switch, from its cases', () => {
  const info = { ports: ['default'], casesField: 'cases', plainExit: false }
  expect(exitsOf(info, { cases: ['high', 'low'] })).toEqual(['high', 'low', 'default'])
  expect(exitsOf({ ports: ['each'], casesField: null, plainExit: true }, {})).toEqual([null, 'each'])
  expect(exitsOf(undefined, {})).toEqual([null])
})

test('arrows follow a renamed exit and leave with a removed one', () => {
  const edges = [{ from: 's', to: 'a', port: 'x' }, { from: 's', to: 'b', port: 'y' }, { from: 's', to: 'c', port: 'error' }]
  expect(followExits(edges, 's', ['x', 'y'], ['z', 'y'])).toEqual([{ ...edges[0], port: 'z' }, edges[1], edges[2]])
  expect(followExits(edges, 's', ['x', 'y'], ['y'])).toEqual([edges[1], edges[2]])
})

test('deleting a step does not join what hung from its branches', () => {
  const edges = [{ from: 'a', to: 'if', port: 'each' }, { from: 'if', to: 'yes', port: 'true' }, edge('if', 'next')]
  expect(heal(edges, ['if'], edges)).toEqual([{ from: 'a', to: 'next', port: 'each' }])
})

test('a step knows which loop it is inside', () => {
  const nodes = [{ ...step('l'), type: 'loop' }, step('in'), step('deeper'), step('out')]
  const edges = [{ from: 'l', to: 'in', port: 'each' }, edge('in', 'deeper'), edge('l', 'out')]
  expect(loopOf('deeper', nodes, edges)).toBe('l')
  expect(loopOf('out', nodes, edges)).toBeUndefined()
})
