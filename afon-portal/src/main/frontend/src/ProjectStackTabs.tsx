import { useState } from 'react';
import { isObject, tabs } from './tabs';
import { YamlView } from './YamlView';

const YAML = 'YAML';

/** A value of the file: a mapping as its keys and values, a list as its items. */
function Value({ value }: { value: unknown }) {
  if (Array.isArray(value)) {
    return (
      <ul>
        {value.map((item, i) => (
          <li key={i}>
            <Value value={item} />
          </li>
        ))}
      </ul>
    );
  }
  if (isObject(value)) {
    return (
      <dl>
        {Object.entries(value).map(([key, item]) => (
          <div key={key}>
            <dt>{key}</dt>
            <dd>
              <Value value={item} />
            </dd>
          </div>
        ))}
      </dl>
    );
  }
  return <>{value === null ? '' : String(value)}</>;
}

/** The project stack as its file defines it, a tab for each part of it, and one for the file itself. */
export function ProjectStackTabs({ content, yaml }: { content: unknown; yaml: string }) {
  const parts = tabs(content);
  const titles = [...parts.map((tab) => tab.title), YAML];
  const [chosen, setChosen] = useState<string | null>(null);
  // the file may have lost the chosen part since it was chosen
  const title = chosen !== null && titles.includes(chosen) ? chosen : titles[0];
  const part = parts.find((tab) => tab.title === title);

  return (
    <>
      <div className="tabs" role="tablist">
        {titles.map((each) => (
          <button key={each} role="tab" aria-selected={each === title} onClick={() => setChosen(each)}>
            {each}
          </button>
        ))}
      </div>
      <div role="tabpanel">
        {part ? (
          part.sections.map(([key, value]) => (
            <div key={key} className="values">
              {/* the only section of a tab needs no heading */}
              {part.sections.length > 1 && <h4>{key}</h4>}
              <Value value={value} />
            </div>
          ))
        ) : (
          <YamlView text={yaml} />
        )}
      </div>
    </>
  );
}
