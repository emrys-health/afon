import { Fragment } from 'react';
import type { Detail, ProjectStack } from './api';
import { Command } from './Command';
import { duration } from './duration';
import { LogView } from './LogView';
import { needs, usedBy } from './project';
import { ProjectStackTabs } from './ProjectStackTabs';
import { Related } from './Related';
import { RunOutcome, shortTime } from './RunOutcome';
import { Section } from './Section';
import { StatusBadge } from './StatusBadge';

export function ProjectStackView({ detail, stacks, onSelect }: { detail: Detail; stacks: ProjectStack[]; onSelect: (id: string) => void }) {
  const { summary, stages, commands, links, content, yaml } = detail;
  return (
    <section>
      <h2>
        {summary.id} <StatusBadge status={summary.status} />
      </h2>
      {links.length > 0 && (
        <p className="services">
          <strong>Services:</strong>{' '}
          {links.map(({ label, url }, index) => (
            <Fragment key={label}>
              {index > 0 && ', '}
              <a href={url} target="_blank" rel="noreferrer" title={url}>
                {label}
              </a>
            </Fragment>
          ))}
        </p>
      )}
      <Related label="Needs" stacks={needs(summary, stacks)} onSelect={onSelect} />
      <Related label="Used by" stacks={usedBy(summary.id, stacks)} onSelect={onSelect} />
      {summary.error && <p className="error">{summary.error}</p>}
      {summary.warnings.length > 0 && (
        <ul className="warnings">
          {summary.warnings.map((warning) => (
            <li key={warning}>{warning}</li>
          ))}
        </ul>
      )}
      <Section title="Project stack">
        <ProjectStackTabs content={content} yaml={yaml} />
      </Section>
      <Section title="Commands">
        <Command label="Configure" command={commands.configure} />
        <Command label="Up" command={commands.up} />
        <Command label="Down" command={commands.down} />
      </Section>
      {stages.length > 0 && (
        <Section title="Stages">
          <ol>
            {stages.map((stage) => (
              <li key={stage.id}>
                <strong>{stage.id}</strong> {stage.stack} {stage.status && <StatusBadge status={stage.status} />}
              </li>
            ))}
          </ol>
        </Section>
      )}
      <Section
        title={
          summary.lastRun ? (
            <>
              Last run: <RunOutcome run={summary.lastRun} />
            </>
          ) : (
            'Last run'
          )
        }
      >
        {summary.lastRun ? (
          <>
            <p>
              <RunOutcome run={summary.lastRun} />: <code>manage-project-stack {summary.lastRun.command}</code>, started {shortTime(summary.lastRun.started)}
              {summary.lastRun.ended && `, ended ${shortTime(summary.lastRun.ended)}`}
              {summary.lastRun.ended && duration(summary.lastRun.started, summary.lastRun.ended) && `, took ${duration(summary.lastRun.started, summary.lastRun.ended)}`}
              {summary.lastRun.outcome === 'running' && `, running for ${duration(summary.lastRun.started, new Date()) ?? 'a moment'}`}
            </p>
            {summary.lastRun.message && <p className="message">{summary.lastRun.message}</p>}
            {summary.lastRun.resume && <Command label="Resume" command={summary.lastRun.resume} />}
          </>
        ) : (
          <p className="path">No run is recorded.</p>
        )}
      </Section>
      <Section title="Log">
        <LogView id={summary.id} />
      </Section>
    </section>
  );
}
