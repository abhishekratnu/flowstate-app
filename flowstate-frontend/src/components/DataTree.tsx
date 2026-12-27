import { useState } from 'react'
import { expressionFor, type Path } from '../lib/expressions'

const SHOWN = 50

/** Data as a tree. With onPick, each value is a button that gives its expression. */
export function DataTree({ value, path, name, onPick, open = false }: {
  value: unknown; path: Path; name: string; onPick?: (expression: string) => void; open?: boolean
}) {
  const [isOpen, setOpen] = useState(open)
  const [all, setAll] = useState(false)
  const branches: [string | number, unknown][] | null = Array.isArray(value)
    ? value.map((item, i) => [i, item])
    : value !== null && typeof value === 'object' ? Object.entries(value) : null
  const expression = expressionFor(path)
  const pickable = onPick && expression

  return (
    <div className="tree">
      <div className="tree-row">
        {branches ? (
          <button type="button" className="twist" aria-expanded={isOpen} aria-label={`${isOpen ? 'Close' : 'Open'} ${name}`}
            onMouseDown={(e) => e.preventDefault()} onClick={() => setOpen(!isOpen)}>
            {isOpen ? '▾' : '▸'}
          </button>
        ) : <span className="twist" />}
        {pickable ? (
          // mousedown would take the focus, and with it the cursor, out of the setting
          <button type="button" className="pick" title={`Insert ${expression}`}
            onMouseDown={(e) => e.preventDefault()} onClick={() => onPick(expression)}>
            {name}
          </button>
        ) : <span className="pick plain">{name}</span>}
        <span className="leaf">
          {branches ? (Array.isArray(value) ? `${branches.length} items` : '') : preview(value)}
        </span>
      </div>
      {branches && isOpen && (
        <div className="tree-children">
          {branches.length === 0 && <span className="muted">empty</span>}
          {(all ? branches : branches.slice(0, SHOWN)).map(([key, item]) => (
            <DataTree key={key} value={item} path={[...path, key]} name={String(key)} onPick={onPick} />
          ))}
          {!all && branches.length > SHOWN && (
            <button type="button" className="quiet" onClick={() => setAll(true)}>Show all {branches.length}</button>
          )}
        </div>
      )}
    </div>
  )
}

function preview(value: unknown): string {
  const text = typeof value === 'string' ? value : JSON.stringify(value)
  return text === '' ? '(empty text)' : text.length > 200 ? `${text.slice(0, 200)}…` : text
}
