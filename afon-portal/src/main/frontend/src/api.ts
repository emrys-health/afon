export interface LastRun {
  command: string;
  started: string;
  ended: string | null;
  outcome: 'succeeded' | 'failed' | 'running' | 'did not finish';
  message: string | null;
  resume: string | null;
}

export type Status = 'up' | 'partly up' | 'down' | 'in progress' | 'incomplete' | 'unknown';

export interface ProjectStack {
  id: string;
  cloud: string | null;
  role: string | null;
  env: string | null;
  identity: string | null;
  dataProviders: string[];
  status: Status;
  error: string | null;
  warnings: string[];
  lastRun: LastRun | null;
}

export interface Link {
  label: string;
  url: string;
}

export interface Stage {
  id: string;
  stack: string | null;
  status: Status | null;
}

export interface Detail {
  summary: ProjectStack;
  stages: Stage[];
  commands: { configure: string; up: string; down: string };
  links: Link[];
  content: unknown;
  yaml: string;
}

/** A stack of non-project mode, that `manage-stack` deploys. */
export interface Stack {
  env: string | null;
  id: string;
  cloud: string;
  status: Status;
  current: boolean;
  commands: { setup: string; deploy: string; delete: string; validate: string };
  lastRun: LastRun | null;
  links: Link[];
}

export interface Theme {
  name: string;
  displayName: string;
}

async function request<T>(path: string): Promise<T> {
  const response = await fetch(path);
  if (response.status === 401) {
    throw new Error('Not signed in: open the sign in link that the portal printed when it started.');
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new Error(problem?.detail ?? `${response.status} ${response.statusText}`);
  }
  return response.json() as Promise<T>;
}

export const getTheme = () => request<Theme>('/api/theme');

export type DirName = 'cli' | 'config' | 'projects' | 'stacks';

export interface Dir {
  path: string;
  target: string | null;
  exists: boolean;
  entries: string[];
}

export const getDir = (name: DirName) => request<Dir>(`/api/dirs/${name}`);

export const listStacks = () => request<Stack[]>('/api/stacks');

/** An env of non-project mode, whose name is null where envs are not used. */
export interface Env {
  name: string | null;
  current: boolean;
}

export const listEnvs = () => request<Env[]>('/api/envs');

export const listProjectStacks = () => request<ProjectStack[]>('/api/project-stacks');

export const getProjectStack = (id: string) => request<Detail>(`/api/project-stacks/${encodeURIComponent(id)}`);

export interface Log {
  path: string;
  exists: boolean;
  truncated: boolean;
  text: string;
}

/** Whose log it is: a project stack, or a stack of non-project mode. */
export type LogOf = 'project-stacks' | 'stacks';

export const getLog = (of: LogOf, id: string) => request<Log>(`/api/${of}/${encodeURIComponent(id)}/log`);

export interface Help {
  command: string;
  text: string;
}

export const listHelpCommands = () => request<string[]>('/api/help/commands');

export const getHelp = (command: string) => request<Help>(`/api/help?command=${encodeURIComponent(command)}`);
