import { useState } from 'react';

/** A command for the deployer to run in their own terminal: the portal does not run it. */
export function Command({ label, command }: { label: string; command: string }) {
  const [copied, setCopied] = useState(false);

  async function copy() {
    await navigator.clipboard.writeText(command);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  }

  return (
    <div className="command">
      {label && <strong>{label}</strong>}
      <code>{command}</code>
      <button className="action" onClick={copy}>
        {copied ? 'Copied' : 'Copy'}
      </button>
    </div>
  );
}
