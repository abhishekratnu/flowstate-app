const full = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' })

export const time = (iso: string | null) => (iso ? full.format(new Date(iso)) : '–')

export function took(from: string, to: string | null): string {
  if (!to) return '–'
  const seconds = (Date.parse(to) - Date.parse(from)) / 1000
  if (seconds < 60) return `${seconds.toFixed(1)} s`
  if (seconds < 3600) return `${Math.round(seconds / 60)} min`
  return `${(seconds / 3600).toFixed(1)} h`
}
