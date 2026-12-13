import type { ProjectStack, Status } from './api';

/** The order that project stacks come up in: the identity, the Data Providers that use it, then the TREs that read them. */
const ROLE_ORDER = ['identity', 'data', 'tre'];

export function byRole(stacks: ProjectStack[]): ProjectStack[] {
  const rank = (stack: ProjectStack) => (stack.role === null ? ROLE_ORDER.length : ROLE_ORDER.indexOf(stack.role));
  return [...stacks].sort((a, b) => rank(a) - rank(b) || a.id.localeCompare(b.id));
}

/** A project stack of a project, with its status; `missing` for one that is named and has no file. */
export interface Member {
  id: string;
  status: Status | 'missing';
}

export interface Project {
  /** That of its TRE project stack, which defines it. */
  id: string;
  status: Status;
  /** The identity and Data Providers that its TRE needs: not the TRE, whose id is the project's. */
  members: Member[];
}

/**
 * The projects, one for each TRE, with the identity and Data Providers that it needs.  A project is down while its TRE is, as the
 * others may be up for another project; it is up only when all of them are.
 */
export function projects(stacks: ProjectStack[]): Project[] {
  return stacks
    .filter((s) => s.role === 'tre')
    .map((tre) => {
      const needed = needs(tre, stacks);
      const status: Status = tre.status === 'up' && needed.some((m) => m.status !== 'up') ? 'partly up' : tre.status;
      return { id: tre.id, status, members: needed };
    });
}

/** The identity and Data Providers that a project stack needs. */
export function needs(stack: ProjectStack, all: ProjectStack[]): Member[] {
  const byId = new Map(all.map((s) => [s.id, s]));
  return [...(stack.identity ? [stack.identity] : []), ...stack.dataProviders].map((id) => ({ id, status: byId.get(id)?.status ?? 'missing' }));
}

/** The project stacks that need the one with the id, which bringing it down would affect. */
export function usedBy(id: string, all: ProjectStack[]): Member[] {
  return byRole(all.filter((s) => s.identity === id || s.dataProviders.includes(id))).map(({ id, status }) => ({ id, status }));
}
