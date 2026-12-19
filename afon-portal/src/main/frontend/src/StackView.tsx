import type { Stack } from './api';
import { Command } from './Command';
import { LastRunSection } from './LastRunSection';
import { LogView } from './LogView';
import { Section } from './Section';
import { Services } from './Services';
import { StatusBadge } from './StatusBadge';

export function StackView({ stack }: { stack: Stack }) {
  const { env, id, status, commands, lastRun, links } = stack;
  return (
    <section>
      <h2>
        {env && `${env} / `}
        {id} <StatusBadge status={status} />
      </h2>
      <Services links={links} />
      <Section title="Commands">
        <Command label="Validate" command={commands.validate} />
        <Command label="Setup" command={commands.setup} />
        <Command label="Deploy" command={commands.deploy} />
        <Command label="Delete" command={commands.delete} />
      </Section>
      <LastRunSection run={lastRun} tool="manage-stack" />
      <Section title="Log">
        <p>The envs share the log of a stack: each run in it says which one it was on.</p>
        <LogView of="stacks" id={id} />
      </Section>
    </section>
  );
}
