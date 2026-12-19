import { useEffect, useMemo, useRef, useState } from 'react';
import { spans } from './ansi';
import { getLog, type Log, type LogOf } from './api';
import { filter, lines } from './logFilter';

/** The end of the log of a project stack or stack, read again every few seconds, so that a run can be followed. */
export function LogView({ of, id }: { of: LogOf; id: string }) {
  const [log, setLog] = useState<Log | null>(null);
  const [error, setError] = useState<string | null>(null);
  const text = useRef<HTMLPreElement>(null);
  // follows the end of the log, until the reader scrolls up from it
  const following = useRef(true);
  const [problemsOnly, setProblemsOnly] = useState(false);
  const [search, setSearch] = useState('');
  const all = useMemo(() => lines(spans(log?.text ?? '')), [log?.text]);
  const shown = useMemo(() => filter(all, problemsOnly, search), [all, problemsOnly, search]);

  useEffect(() => {
    let current = true;
    const read = () =>
      getLog(of, id)
        .then((read) => {
          if (current) {
            setLog(read);
            setError(null);
          }
        })
        .catch((e: Error) => current && setError(e.message));
    setLog(null);
    following.current = true;
    read();
    const timer = setInterval(read, 3000);
    return () => {
      current = false;
      clearInterval(timer);
    };
  }, [of, id]);

  useEffect(() => {
    if (following.current && text.current) {
      text.current.scrollTop = text.current.scrollHeight;
    }
  }, [log, shown]);

  const scrolled = () => {
    const pre = text.current;
    if (pre) {
      following.current = pre.scrollHeight - pre.scrollTop - pre.clientHeight < 20;
    }
  };

  return (
    <>
      {error && <p className="error">{error}</p>}
      {log && !log.exists && <p className="path">No log yet: {log.path} is written when {of === 'stacks' ? 'manage-stack next runs this stack' : 'manage-project-stack next runs this project stack'}.</p>}
      {log?.exists && (
        <>
          <p className="path">
            {log.truncated ? 'The tail of ' : ''}
            {log.path}
          </p>
          <div className="log-filter">
            <label>
              <input type="checkbox" checked={problemsOnly} onChange={(e) => setProblemsOnly(e.target.checked)} /> Warnings and errors only
            </label>
            <input type="search" placeholder="Search the log" aria-label="Search the log" value={search} onChange={(e) => setSearch(e.target.value)} />
          </div>
          {shown.length === 0 ? (
            <p className="path">No line matches.</p>
          ) : (
            <pre className="log" ref={text} onScroll={scrolled}>
              {shown.map((line, i) => (
                <div key={i}>
                  {line.length === 0
                    ? '\n'
                    : line.map((span, j) => (
                        <span key={j} className={span.className}>
                          {span.text}
                        </span>
                      ))}
                </div>
              ))}
            </pre>
          )}
        </>
      )}
    </>
  );
}
