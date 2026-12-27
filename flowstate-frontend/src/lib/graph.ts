import { mapTexts, renameStepInText } from './expressions'
import type { Config, Edge, Step } from './types'

export const STEP_ID = /^[A-Za-z0-9_-]{1,64}$/

export const COLUMN = 280
export const ROW = 130

type Positioned = Step & { position: { x: number; y: number } }

/** Every step that leads to this one: the ones its expressions may read. */
export function ancestors(id: string, edges: Edge[]): Set<string> {
  const found = new Set<string>()
  const next = [id]
  for (let at = next.pop(); at !== undefined; at = next.pop()) {
    for (const edge of edges) {
      if (edge.to === at && !found.has(edge.from)) {
        found.add(edge.from)
        next.push(edge.from)
      }
    }
  }
  return found
}

export function canConnect(from: string, to: string, edges: Edge[], port: string | null = null): boolean {
  return from !== to && !edges.some((e) => e.from === from && e.to === to && (e.port ?? null) === port)
    && !ancestors(from, edges).has(to)
}

/** An edge, naming its exit only if it is not the ordinary one. */
export const edgeFrom = (from: string, to: string, port?: string | null): Edge => (port ? { from, to, port } : { from, to })

/** The exits a step has besides "error": null is the ordinary one. */
export function exitsOf(
  info: { ports?: string[]; casesField?: string | null; plainExit?: boolean } | undefined, config: Config,
): (string | null)[] {
  const listed = info?.casesField ? config[info.casesField] : undefined
  const cases = Array.isArray(listed) ? listed.map(String) : []
  return [...new Set([...(info?.plainExit === false ? [] : [null]), ...cases, ...(info?.ports ?? [])])]
}

/** Keeps a step's arrows with its exits: one renamed takes them along, one removed drops them. */
export function followExits(edges: Edge[], id: string, before: (string | null)[], after: (string | null)[]): Edge[] {
  const gone = before.filter((port) => !after.includes(port))
  const come = after.filter((port) => !before.includes(port))
  const renamed = before.length === after.length && gone.length === 1 && come.length === 1
  return edges.flatMap((e) => {
    if (e.from !== id || !e.port || !gone.includes(e.port)) return [e]
    return renamed ? [{ ...e, port: come[0] }] : []
  })
}

/** The loop whose repeated part holds this step, if any. */
export function loopOf(id: string, nodes: Step[], edges: Edge[]): string | undefined {
  return nodes.find((loop) => {
    if (loop.type !== 'loop') return false
    const next = edges.filter((e) => e.from === loop.id && e.port === 'each').map((e) => e.to)
    const seen = new Set<string>()
    for (let at = next.pop(); at !== undefined; at = next.pop()) {
      if (!seen.has(at)) {
        seen.add(at)
        next.push(...edges.filter((e) => e.from === at).map((e) => e.to))
      }
    }
    return seen.has(id)
  })?.id
}

/** Steps that nothing leads to. The trigger starts them. */
export function roots(ids: string[], edges: Edge[]): string[] {
  const led = new Set(edges.map((e) => e.to))
  return ids.filter((id) => !led.has(id))
}

/** A free id such as http or http2. */
export function newId(type: string, taken: string[]): string {
  const base = type.replace(/[^A-Za-z0-9_-]/g, '') || 'step'
  for (let n = 1; ; n++) {
    const id = n === 1 ? base : `${base}${n}`
    if (!taken.includes(id)) {
      return id
    }
  }
}

/** Joins what came before a deleted step to what came after it. */
export function heal(edges: Edge[], deleted: string[], removed: Edge[]): Edge[] {
  let all = [...edges]
  for (const edge of removed) {
    if (!all.some((e) => e.from === edge.from && e.to === edge.to && (e.port ?? null) === (edge.port ?? null))) {
      all.push(edge)
    }
  }
  for (const id of deleted) {
    const parents = all.filter((e) => e.to === id)
    // what hung from a named exit ran only sometimes, so it is not joined to what came before
    const children = all.filter((e) => e.from === id && !e.port).map((e) => e.to)
    all = all.filter((e) => e.from !== id && e.to !== id)
    for (const { from, port } of parents) {
      for (const to of children) {
        if (canConnect(from, to, all, port ?? null)) {
          all.push(edgeFrom(from, to, port))
        }
      }
    }
  }
  return all
}

type Place = Positioned['position']

/** The nearest spot at or to the right of this one that no step covers. */
export function freeSpot(wanted: Place, taken: Place[]): Place {
  let { x } = wanted
  while (taken.some((p) => Math.abs(p.x - x) < COLUMN - 40 && Math.abs(p.y - wanted.y) < ROW - 50)) {
    x += COLUMN
  }
  return { x, y: wanted.y }
}

/** Gives a place to each step without one, such as those from a YAML file: below the steps that lead to it. */
export function layout(nodes: Step[], edges: Edge[]): Positioned[] {
  const places = new Map<string, Place>(nodes.flatMap((n) => (n.position ? [[n.id, n.position]] : [])))
  const known = new Set(nodes.map((n) => n.id))
  const visiting = new Set<string>()
  const place = (id: string): Place => {
    const found = places.get(id)
    if (found) {
      return found
    }
    visiting.add(id) // the server refuses cycles; this only keeps a broken graph from looping
    const parents = edges
      .filter((e) => e.to === id && known.has(e.from) && !visiting.has(e.from))
      .map((e) => place(e.from))
    const wanted = parents.length === 0
      ? { x: 0, y: 0 }
      : { x: Math.min(...parents.map((p) => p.x)), y: Math.max(...parents.map((p) => p.y)) + ROW }
    const spot = freeSpot(wanted, [...places.values()])
    places.set(id, spot)
    visiting.delete(id)
    return spot
  }
  return nodes.map((node) => ({ ...node, position: place(node.id) }))
}

/** Renames a step and every use of it. */
export function renameStep(nodes: Step[], edges: Edge[], from: string, to: string): { nodes: Step[]; edges: Edge[] } {
  const follow = (id: string) => (id === from ? to : id)
  return {
    nodes: nodes.map((node) => ({
      ...node,
      id: follow(node.id),
      config: mapTexts(node.config, (text) => renameStepInText(text, from, to)) as Step['config'],
    })),
    edges: edges.map((e) => ({ ...e, from: follow(e.from), to: follow(e.to) })),
  }
}
