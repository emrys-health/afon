import { describe, expect, it } from 'vitest';
import { GENERAL, search } from '../../main/frontend/src/commandSearch';

const commands = ['manage-data', 'manage-project-stack', 'project-pods', 'show-env'];

describe('search', () => {
  it('gives every command, after the general usage, when nothing is typed', () => {
    expect(search(commands, '')).toEqual([GENERAL, ...commands]);
  });

  it('gives those with every word typed, in any order and case', () => {
    expect(search(commands, 'Project')).toEqual(['manage-project-stack', 'project-pods']);
    expect(search(commands, 'stack manage')).toEqual(['manage-project-stack']);
    expect(search(commands, 'nothing')).toEqual([]);
  });
});
