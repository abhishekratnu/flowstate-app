/** The `{{...}}` language, as far as the editor has to write it. The server is what reads it. */

export type Path = (string | number)[]

/** The expression that reads a path, or null if a name in it cannot be written. */
export function expressionFor(path: Path): string | null {
  let text = ''
  for (const part of path) {
    if (typeof part === 'number') {
      text += `[${part}]`
    } else if (/^[\p{L}\p{Nd}_-]+$/u.test(part)) {
      text += text ? `.${part}` : part
    } else if (!part.includes("'")) {
      text += `['${part}']`
    } else if (!part.includes('"')) {
      text += `["${part}"]`
    } else {
      return null
    }
  }
  return `{{${text}}}`
}

/** Follows a step's new name through the expressions in a text, leaving words in quotes alone. */
export function renameStepInText(text: string, from: string, to: string): string {
  // step ids hold only letters, digits, - and _, so none needs escaping
  const uses = new RegExp(
    `(?<![\\w.-])steps(\\.${from}(?![\\w-])|\\s*\\[\\s*(?:'${from}'|"${from}")\\s*\\])|'[^']*'|"[^"]*"`,
    'g',
  )
  return text.replace(/\{\{.*?\}\}/gs, (expression) =>
    expression.replace(uses, (match, use?: string) => (use === undefined ? match : `steps.${to}`)),
  )
}

/** Applies a change to every text inside maps and lists. */
export function mapTexts(value: unknown, change: (text: string) => string): unknown {
  if (typeof value === 'string') {
    return change(value)
  }
  if (Array.isArray(value)) {
    return value.map((item) => mapTexts(item, change))
  }
  if (value !== null && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, mapTexts(item, change)]))
  }
  return value
}

/** What a text means as JSON, or undefined if it is just text. */
function asJson(text: string): unknown {
  try {
    const value: unknown = JSON.parse(text)
    // "1.0" or a very long number would not come back as typed
    return typeof value === 'number' && String(value) !== text.trim() ? undefined : value
  } catch {
    return undefined
  }
}

/** Reads a setting typed by hand: JSON if it is JSON, otherwise the text itself. */
export function fromText(text: string): unknown {
  const value = asJson(text)
  return value === undefined ? text : value
}

/** The text that {@link fromText} reads back as this value. */
export function toText(value: unknown): string {
  if (value === undefined) {
    return ''
  }
  if (typeof value === 'string') {
    return asJson(value) === undefined ? value : JSON.stringify(value)
  }
  return JSON.stringify(value, null, 2)
}

/** An event body as the steps will see it: data if it is JSON, otherwise text. */
export function parseBody(body: string): unknown {
  try {
    return (JSON.parse(body) as unknown) ?? ''
  } catch {
    return body
  }
}

export function kindOf(value: unknown): string {
  if (value === null) return 'empty'
  if (Array.isArray(value)) return 'list'
  return { string: 'text', number: 'number', boolean: 'true/false', object: 'object' }[typeof value as string] ?? ''
}
