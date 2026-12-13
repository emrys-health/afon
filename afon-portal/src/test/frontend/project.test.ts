import { describe, expect, it } from 'vitest';
import type { ProjectStack, Status } from '../../main/frontend/src/api';
import { byRole, needs, projects, usedBy } from '../../main/frontend/src/project';

const stack = (id: string, role: string | null, status: Status = 'down', identity: string | null = null, dataProviders: string[] = []): ProjectStack => ({
  id,
  role,
  status,
  identity,
  dataProviders,
  cloud: 'aws',
  env: null,
  error: null,
  warnings: [],
  lastRun: null,
});

describe('byRole', () => {
  it('puts the identity first, then the Data Providers, the TREs, and last what is not valid', () => {
    const sorted = byRole([stack('broken', null), stack('cvd', 'tre'), stack('lon', 'data'), stack('idp', 'identity')]);

    expect(sorted.map((s) => s.id)).toEqual(['idp', 'lon', 'cvd', 'broken']);
  });
});

describe('projects', () => {
  const tre = (status: Status) => stack('cvd', 'tre', status, 'idp', ['lon']);

  it('has the identity and Data Providers of its TRE, and not the TRE itself', () => {
    const [project] = projects([stack('idp', 'identity', 'up'), tre('up')]);

    expect(project.members).toEqual([
      { id: 'idp', status: 'up' },
      { id: 'lon', status: 'missing' },
    ]);
  });

  it('is up only when all of its stacks are', () => {
    expect(projects([stack('idp', 'identity', 'up'), stack('lon', 'data', 'up'), tre('up')])[0].status).toBe('up');
    expect(projects([stack('idp', 'identity', 'up'), stack('lon', 'data', 'down'), tre('up')])[0].status).toBe('partly up');
  });

  it('is down while its TRE is, whatever it shares', () => {
    expect(projects([stack('idp', 'identity', 'up'), stack('lon', 'data', 'up'), tre('down')])[0].status).toBe('down');
  });
});

describe('needs and usedBy', () => {
  const all = [stack('cvd', 'tre', 'down', 'idp', ['lon']), stack('lon', 'data', 'up', 'idp'), stack('idp', 'identity', 'up')];

  it('tells what a project stack needs, and what needs it', () => {
    expect(needs(all[0], all).map((m) => m.id)).toEqual(['idp', 'lon']);
    expect(needs(all[1], all)).toEqual([{ id: 'idp', status: 'up' }]);
    expect(usedBy('idp', all).map((m) => m.id)).toEqual(['lon', 'cvd']);
    expect(usedBy('cvd', all)).toEqual([]);
  });
});
