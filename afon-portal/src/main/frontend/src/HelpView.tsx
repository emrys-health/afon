import { useEffect, useMemo, useState } from 'react';
import { spans } from './ansi';
import { getHelp, listHelpCommands, type Help } from './api';
import { CommandPicker } from './CommandPicker';
import { GENERAL } from './commandSearch';

/** What the cli says of itself, for the command chosen from those that have help. */
export function HelpView() {
  const [commands, setCommands] = useState<string[]>([]);
  const [chosen, setChosen] = useState('manage-project-stack');
  const [help, setHelp] = useState<Help | null>(null);
  const [error, setError] = useState<string | null>(null);
  const coloured = useMemo(() => spans(help?.text ?? ''), [help?.text]);

  useEffect(() => {
    listHelpCommands()
      .then(setCommands)
      .catch((e: Error) => setError(e.message));
  }, []);

  useEffect(() => {
    // what an answer says after another was asked for is dropped
    let current = true;
    setHelp(null);
    setError(null);
    getHelp(chosen === GENERAL ? '' : chosen)
      .then((read) => current && setHelp(read))
      .catch((e: Error) => current && setError(e.message));
    return () => {
      current = false;
    };
  }, [chosen]);

  return (
    <div className="dir">
      <CommandPicker commands={commands} chosen={chosen} onChoose={setChosen} />
      {error && <p className="error">{error}</p>}
      {!error && !help && <p className="path">Running…</p>}
      {help && (
        <>
          <p className="path">{help.command}</p>
          <pre className="log">
            {coloured.map((span, i) => (
              <span key={i} className={span.className}>
                {span.text}
              </span>
            ))}
          </pre>
        </>
      )}
    </div>
  );
}
