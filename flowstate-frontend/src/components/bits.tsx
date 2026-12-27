import { X } from 'lucide-react'
import type { ReactNode } from 'react'

const WORDS: Record<string, string> = {
  parked: 'needs attention', retrying: 'failed, will retry',
  paused: 'waiting for a connection', connected: 'connected', reconnect_needed: 'reconnect needed',
}

export function Status({ status }: { status: string }) {
  return <span className={`status ${status}`}>{WORDS[status] ?? status}</span>
}

export function Notice({ children, onClose }: { children: ReactNode; onClose?: () => void }) {
  return (
    <div className="notice" role="alert">
      <div>{children}</div>
      {onClose && (
        <button className="icon" aria-label="Dismiss" onClick={onClose}><X size={16} /></button>
      )}
    </div>
  )
}

export function Switch({ on, label, onChange, disabled }: {
  on: boolean; label: string; onChange: (on: boolean) => void; disabled?: boolean
}) {
  return (
    <button type="button" role="switch" className="switch" aria-checked={on} aria-label={label} disabled={disabled}
      onClick={() => onChange(!on)}>
      <span />
    </button>
  )
}
