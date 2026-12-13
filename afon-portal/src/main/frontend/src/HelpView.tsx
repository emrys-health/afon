import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { spans } from './ansi';
import { getHelp, type Help } from './api';

const DEFAULT = 'afon-cli.sh manage-project-stack -h';

/** What the cli says of itself, for the command line in the box. */
export function HelpView() {
  const [line, setLine] = useState(DEFAULT);
  // what was last asked for: asked again, even if the same, with each press of Show
  const [asked, setAsked] = useState({ line: DEFAULT });
  const [help, setHelp] = useState<Help | null>(null);
  const [error, setError] = useState<string | null>(null);
  const coloured = useMemo(() => spans(help?.text ?? ''), [help?.text]);

  useEffect(() => {
    // what an answer says after another was asked for is dropped
    let current = true;
    setHelp(null);
    setError(null);
    getHelp(asked.line)
      .then((read) => current && setHelp(read))
      .catch((e: Error) => current && setError(e.message));
    return () => {
      current = false;
    };
  }, [asked]);

  const show = (event: FormEvent) => {
    event.preventDefault();
    setAsked({ line });
  };

  return (
    <div className="dir">
      <form className="help-line" onSubmit={show}>
        <input aria-label="Help command" spellCheck={false} value={line} onChange={(e) => setLine(e.target.value)} />
        <button className="action">Show</button>
      </form>
      {error && <p className="error">{error}</p>}
      {!error && !help && <p className="path">Running…</p>}
      {help && (
        <pre className="log">
          {coloured.map((span, i) => (
            <span key={i} className={span.className}>
              {span.text}
            </span>
          ))}
        </pre>
      )}
    </div>
  );
}
