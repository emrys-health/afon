import type { LastRun } from './api';

/** How the last run of a project stack ended, in words and colour: `up failed`. */
export function RunOutcome({ run }: { run: LastRun }) {
  return (
    <span className={`outcome outcome-${run.outcome.replaceAll(' ', '-')}`}>
      {run.command.split(' ')[0]} {run.outcome}
    </span>
  );
}

/** A time as the run records it, `2026-12-13T14:40:01`, as `2026-12-13 14:40`. */
export const shortTime = (time: string) => time.replace('T', ' ').slice(0, 16);
