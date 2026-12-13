import { useEffect, useState } from 'react';
import { getDir, type Dir, type DirName } from './api';
import { Command } from './Command';
import { HelpView } from './HelpView';

const DIRS: { name: DirName; label: string }[] = [
  { name: 'cli', label: 'CLI' },
  { name: 'config', label: 'Config' },
  { name: 'projects', label: 'Projects' },
];

/** A button for each dir, showing where it is and what is in it, and one for the help of the cli: one at a time is shown. */
export function Dirs() {
  const [shown, setShown] = useState<DirName | 'help' | null>(null);
  const [dir, setDir] = useState<Dir | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    // what a read answers after another dir was chosen is dropped
    let current = true;
    setDir(null);
    setError(null);
    if (shown && shown !== 'help') {
      getDir(shown)
        .then((read) => current && setDir(read))
        .catch((e: Error) => current && setError(e.message));
    }
    return () => {
      current = false;
    };
  }, [shown]);

  return (
    <div className="dirs">
      <div className="dir-buttons">
        {DIRS.map(({ name, label }) => (
          <button key={name} className="action" aria-expanded={shown === name} onClick={() => setShown(shown === name ? null : name)}>
            {label}
          </button>
        ))}
        <button className="action" aria-expanded={shown === 'help'} onClick={() => setShown(shown === 'help' ? null : 'help')}>
          Help
        </button>
      </div>
      {shown === 'help' && <HelpView />}
      {error && <p className="error">{error}</p>}
      {shown && dir && (
        <div className="dir">
          <Command label="" command={dir.path} />
          {dir.target && <p className="path">links to {dir.target}</p>}
          {!dir.exists && <p className="path">There is no such dir.</p>}
          <ul>
            {dir.entries.map((entry) => (
              <li key={entry}>{entry}</li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
