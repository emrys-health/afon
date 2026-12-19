import { useEffect, useState } from 'react';
import { getDir, type Dir, type DirName } from './api';
import { Command } from './Command';
import { HelpView } from './HelpView';

const DIRS: { name: DirName; label: string }[] = [
  { name: 'config', label: 'Config' },
  { name: 'stacks', label: 'Stacks' },
  { name: 'projects', label: 'Projects' },
];

type Shown = 'help' | 'dirs';

/** A button for the Afon dirs, and one for the help of the cli, showing where each is and what is in it: one at a time is shown. */
export function Dirs() {
  const [shown, setShown] = useState<Shown | null>(null);
  const toggle = (button: Shown) => setShown(shown === button ? null : button);

  return (
    <div className="dirs">
      <div className="dir-buttons">
        <button className="action" aria-expanded={shown === 'dirs'} onClick={() => toggle('dirs')}>
          Afon Dirs
        </button>
        <button className="action" aria-expanded={shown === 'help'} onClick={() => toggle('help')}>
          CLI Help
        </button>
      </div>
      {shown === 'help' && (
        <>
          <CliPath />
          <HelpView />
        </>
      )}
      {shown === 'dirs' && DIRS.map(({ name, label }) => <DirView key={name} name={name} label={label} />)}
    </div>
  );
}

function useDir(name: DirName) {
  const [dir, setDir] = useState<Dir | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    getDir(name)
      .then(setDir)
      .catch((e: Error) => setError(e.message));
  }, [name]);

  return { dir, error };
}

/** Where the cli that is run for help, and that the commands name, is. */
function CliPath() {
  const { dir, error } = useDir('cli');
  return (
    <>
      {error && <p className="error">{error}</p>}
      {dir && (
        <p className="path">
          Using CLI {dir.path}
          {!dir.exists && ': there is no such dir'}
        </p>
      )}
    </>
  );
}

function DirView({ name, label }: { name: DirName; label: string }) {
  const { dir, error } = useDir(name);
  return (
    <div className="dir">
      {error && <p className="error">{error}</p>}
      {dir && (
        <>
          <Command label={label} command={dir.path} />
          {dir.target && <p className="path">links to {dir.target}</p>}
          {!dir.exists && <p className="path">There is no such dir.</p>}
          <ul>
            {dir.entries.map((entry) => (
              <li key={entry}>{entry}</li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}
