import { describe, expect, it, test } from 'vitest'
import { expressionFor, fromText, parseBody, renameStepInText, toText } from './expressions'

test.each([
  [['trigger', 'body', 'email'], '{{trigger.body.email}}'],
  [['trigger', 'body', 'items', 0, 'name'], '{{trigger.body.items[0].name}}'],
  [['trigger', 'body', 'odd key'], "{{trigger.body['odd key']}}"],
  [['trigger', 'body', 'a.b', 'c'], "{{trigger.body['a.b'].c}}"],
  [['trigger', 'body', "it's"], '{{trigger.body["it\'s"]}}'],
  [['trigger', 'body', `'"`], null],
])('writes the path %j', (path, expected) => {
  expect(expressionFor(path)).toBe(expected)
})

describe('renaming a step', () => {
  test.each([
    ['{{steps.a.x}} {{ upper(steps.a) }}', '{{steps.b.x}} {{ upper(steps.b) }}'],
    ["{{steps['a'].x}}", '{{steps.b.x}}'],
    ['{{steps.ab.x}} {{steps.a-1.x}}', '{{steps.ab.x}} {{steps.a-1.x}}'],
    ['steps.a is just text', 'steps.a is just text'],
    ["{{join(steps.a.x, 'steps.a')}}", "{{join(steps.b.x, 'steps.a')}}"],
    ['{{trigger.steps.a}}', '{{trigger.steps.a}}'],
  ])('%s', (before, after) => {
    expect(renameStepInText(before, 'a', 'b')).toBe(after)
  })
})

describe('typed values', () => {
  test.each([
    ['hello', 'hello'],
    ['5', 5],
    ['"5"', '5'],
    ['true', true],
    ['[1, "a"]', [1, 'a']],
    ['{"a": "{{trigger.body.x}}"}', { a: '{{trigger.body.x}}' }],
    ['{{trigger.body.x}}', '{{trigger.body.x}}'],
    ['1.0', '1.0'],
    ['12345678901234567890', '12345678901234567890'],
    ['', ''],
  ])('%s', (text, value) => {
    expect(fromText(text)).toEqual(value)
    expect(fromText(toText(value))).toEqual(value)
  })
})

it('reads a body as the server does', () => {
  expect(parseBody('{"a":1}')).toEqual({ a: 1 })
  expect(parseBody('a=1')).toBe('a=1')
  expect(parseBody('null')).toBe('')
})
