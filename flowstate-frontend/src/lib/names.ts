/** The name, or the name with the first number that makes it one nobody has. */
export function freeName(wanted: string, taken: string[]): string {
  let name = wanted
  for (let n = 2; taken.includes(name); n++) name = `${wanted} ${n}`
  return name
}
