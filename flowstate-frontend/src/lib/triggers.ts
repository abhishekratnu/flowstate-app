import type { Trigger, TriggerType } from './types'

export const TRIGGERS: Record<TriggerType, { label: string; summary: string }> = {
  webhook: { label: 'Webhook', summary: 'Starts when an event arrives' },
  schedule: { label: 'Schedule', summary: 'Starts at set times' },
  manual: { label: 'Manual', summary: 'Starts when you press Run now' },
  app: { label: 'App event', summary: 'Starts on app events' },
}

export const browserZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

export const timeZones = () => ['UTC', ...Intl.supportedValuesOf('timeZone')]

/** Whether someone else's event starts it, so that there is a sample of one to take. */
export const receivesEvents = (type: TriggerType) => type === 'webhook' || type === 'app'

/** What steps will see as the event when nobody sends one: shaped like the server's. */
export function exampleEvent(trigger: Trigger, now = new Date()): string {
  const zone = trigger.type === 'schedule' ? (trigger.timeZone ?? 'UTC') : 'UTC'
  let parts: Record<string, string>
  try {
    parts = Object.fromEntries(new Intl.DateTimeFormat('en-US', {
      timeZone: zone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit',
      minute: '2-digit', second: '2-digit', weekday: 'long', timeZoneName: 'longOffset',
    }).formatToParts(now).map((p) => [p.type, p.value]))
  } catch {
    return exampleEvent({ type: 'manual' }, now) // a zone half typed
  }
  const date = `${parts.year}-${parts.month}-${parts.day}`
  const offset = parts.timeZoneName!.replace('GMT', '') || 'Z'
  return JSON.stringify({
    firedAt: `${date}T${parts.hour}:${parts.minute}:${parts.second}${offset}`, date, weekday: parts.weekday, timeZone: zone,
  })
}
