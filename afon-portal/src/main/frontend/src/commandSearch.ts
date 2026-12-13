/** What the general usage of the cli, which is that of no command, is shown as. */
export const GENERAL = 'general usage';

/** The commands that have every word of the search in their name, whatever the case and order, with the general usage first. */
export function search(commands: string[], sought: string): string[] {
  const words = sought.toLowerCase().split(/\s+/).filter(Boolean);
  return [GENERAL, ...commands].filter((command) => words.every((word) => command.includes(word)));
}
