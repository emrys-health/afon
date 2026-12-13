import { describe, expect, it } from 'vitest';
import { tabs } from '../../main/frontend/src/tabs';

describe('tabs', () => {
  it('groups the sections of the file, leaving none out', () => {
    const result = tabs({ projectStack: { id: 'lon' }, catalogs: ['cvd'], dns: {}, cluster: {}, somethingNew: 1 });

    expect(result.map((tab) => [tab.title, tab.sections.map(([key]) => key)])).toEqual([
      ['Overview', ['projectStack', 'somethingNew']],
      ['Data', ['catalogs']],
      ['Deployment', ['dns', 'cluster']],
    ]);
  });

  it('has none for a file that cannot be read', () => {
    expect(tabs(null)).toEqual([]);
    expect(tabs('text')).toEqual([]);
  });
});
