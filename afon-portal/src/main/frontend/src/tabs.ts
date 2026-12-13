/** A tab of the project stack view: the sections of the file that it shows, by their keys. */
export interface Tab {
  title: string;
  sections: [string, unknown][];
}

/** The sections of a file that go together. */
const GROUPS: { title: string; keys: string[] }[] = [
  { title: 'Overview', keys: ['projectStack'] },
  { title: 'Identity', keys: ['identity'] },
  { title: 'Data', keys: ['dataProviders', 'catalogs'] },
  { title: 'Members', keys: ['members', 'smokeMembers'] },
  { title: 'Deployment', keys: ['stacks', 'dns', 'cluster'] },
];

export const isObject = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value);

/** The tabs for a file: those of the groups that it has something of, a section of no group being in the overview, so that none is left out. */
export function tabs(content: unknown): Tab[] {
  if (!isObject(content)) {
    return [];
  }
  const grouped = new Set(GROUPS.flatMap((group) => group.keys));
  const others = Object.keys(content).filter((key) => !grouped.has(key));
  return GROUPS.map(({ title, keys }) => ({
    title,
    sections: (title === 'Overview' ? [...keys, ...others] : keys).filter((key) => key in content).map((key): [string, unknown] => [key, content[key]]),
  })).filter((tab) => tab.sections.length > 0);
}
