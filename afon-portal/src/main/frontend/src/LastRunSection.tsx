import type { LastRun } from './api';
import { Command } from './Command';
import { duration } from './duration';
import { RunOutcome, shortTime } from './RunOutcome';
import { Section } from './Section';

export function LastRunSection({ run, tool }: { run: LastRun | null; tool: 'manage-project-stack' | 'manage-stack' }) {
  return (
    <Section
      title={
        run ? (
          <>
            Last run: <RunOutcome run={run} />
          </>
        ) : (
          'Last run'
        )
      }
    >
      {run ? (
        <>
          <p>
            <RunOutcome run={run} />: <code>{tool} {run.command}</code>, started {shortTime(run.started)}
            {run.ended && `, ended ${shortTime(run.ended)}`}
            {run.ended && duration(run.started, run.ended) && `, took ${duration(run.started, run.ended)}`}
            {run.outcome === 'running' && `, running for ${duration(run.started, new Date()) ?? 'a moment'}`}
          </p>
          {run.message && <p className="message">{run.message}</p>}
          {run.resume && <Command label="Resume" command={run.resume} />}
        </>
      ) : (
        <p className="path">No run is recorded.</p>
      )}
    </Section>
  );
}
