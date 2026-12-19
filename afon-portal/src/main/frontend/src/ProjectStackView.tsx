import type { Detail, ProjectStack } from './api';
import { Command } from './Command';
import { LastRunSection } from './LastRunSection';
import { LogView } from './LogView';
import { needs, usedBy } from './project';
import { ProjectStackTabs } from './ProjectStackTabs';
import { Related } from './Related';
import { Section } from './Section';
import { Services } from './Services';
import { StatusBadge } from './StatusBadge';

export function ProjectStackView({ detail, stacks, onSelect }: { detail: Detail; stacks: ProjectStack[]; onSelect: (id: string) => void }) {
  const { summary, stages, commands, links, content, yaml } = detail;
  return (
    <section>
      <h2>
        {summary.id} <StatusBadge status={summary.status} />
      </h2>
      <Services links={links} />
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
      <LastRunSection run={summary.lastRun} tool="manage-project-stack" />
      <Section title="Log">
        <LogView of="project-stacks" id={summary.id} />
      </Section>
    </section>
  );
}
