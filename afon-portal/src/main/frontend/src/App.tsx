import { useEffect, useState } from 'react';
import { getProjectStack, getTheme, listEnvs, listProjectStacks, listStacks, type Detail, type Env, type ProjectStack, type Stack } from './api';
import { Dirs } from './Dirs';
import { byRole, projects } from './project';
import { ProjectStackView } from './ProjectStackView';
import { StackView } from './StackView';
import { StatusBadge } from './StatusBadge';

/** How often the page is read again, as the deployer brings project stacks up and down in a terminal. */
const REFRESH_MILLIS = 10_000;

export function App() {
  const [stacks, setStacks] = useState<ProjectStack[] | null>(null);
  const [others, setOthers] = useState<Stack[]>([]);
  const [envs, setEnvs] = useState<Env[]>([]);
  // the env whose non-project stacks are shown, or null to follow the one switched to
  const [env, setEnv] = useState<string | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  // the key of the non-project stack that is selected, in place of a project stack
  const [chosen, setChosen] = useState<string | null>(null);
  const [detail, setDetail] = useState<Detail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [brand, setBrand] = useState('Afon');

  useEffect(() => {
    getTheme()
      .then((theme) => {
        setBrand(theme.displayName);
        document.title = `${theme.displayName} portal`;
      })
      // the list of project stacks says why the portal cannot be reached
      .catch(() => {});
  }, []);

  useEffect(() => {
    // what a read answers after another project stack was selected is dropped
    let current = true;
    async function read() {
      try {
        const [list, one, rest, all] = await Promise.all([listProjectStacks(), selected ? getProjectStack(selected) : null, listStacks(), listEnvs()]);
        if (current) {
          setStacks(list);
          setDetail(one);
          setOthers(rest);
          setEnvs(all);
          setError(null);
        }
      } catch (e) {
        if (current) {
          setError((e as Error).message);
        }
      }
    }
    read();
    const timer = setInterval(read, REFRESH_MILLIS);
    return () => {
      current = false;
      clearInterval(timer);
    };
  }, [selected]);

  const select = (id: string) => {
    setChosen(null);
    setSelected(id);
  };

  const keyOf = (stack: Stack) => `${stack.env ?? ''}/${stack.id}`;
  const other = others.find((stack) => keyOf(stack) === chosen);
  const shownEnv = env ?? (envs.find((e) => e.current) ?? envs[0])?.name ?? '';
  const ofShownEnv = others.filter((stack) => (stack.env ?? '') === shownEnv);

  const link = (id: string) => (
    <button className="link" onClick={() => select(id)}>
      {id}
    </button>
  );

  return (
    <>
      <div className="card">
        <header>
          <h1>
            <span className="logo" role="img" aria-label={brand} />
            portal
          </h1>
        </header>
        <Dirs />
        {error && <p className="error">{error}</p>}
        {stacks?.length === 0 && others.length === 0 && <p>No stacks in the Afon home.</p>}
        <main>
          <div>
          {stacks && stacks.length > 0 && (
            <>
              <h2>Projects</h2>
              <table>
                <thead>
                  <tr>
                    <th>Project</th>
                    <th>Status</th>
                    <th>Needs</th>
                  </tr>
                </thead>
                <tbody>
                  {projects(stacks).map((project) => (
                    <tr key={project.id}>
                      <td>{link(project.id)}</td>
                      <td>
                        <StatusBadge status={project.status} />
                      </td>
                      <td>
                        {project.members.map((member) => (
                          <div key={member.id}>
                            {member.status === 'missing' ? member.id : link(member.id)} <StatusBadge status={member.status} />
                          </div>
                        ))}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <details className="fold">
                <summary>
                  <h2>Project stacks</h2>
                </summary>
                <table>
                  <thead>
                    <tr>
                      <th>Project stack</th>
                      <th>Role</th>
                      <th>Cloud</th>
                      <th>Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    {byRole(stacks).map((s) => (
                      <tr key={s.id} className={s.id === selected ? 'selected' : ''}>
                        <td>
                          {link(s.id)}
                          {s.warnings.length > 0 && (
                            <span className="warned" title={s.warnings.join('\n')}>
                              {' '}
                              ⚠ {s.warnings.length}
                            </span>
                          )}
                        </td>
                        <td>{s.role ?? <span className="error">invalid</span>}</td>
                        <td>{s.cloud}</td>
                        <td>
                          <StatusBadge status={s.status} />
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </details>
            </>
          )}
          {others.length > 0 && (
            <>
              <details className="fold">
                <summary>
                  <h2>Non-project stacks</h2>
                </summary>
                <label className="env">
                  Env:{' '}
                  <select
                    value={shownEnv}
                    onChange={(e) => {
                      setEnv(e.target.value);
                      setChosen(null);
                    }}
                  >
                    {envs.map((e) => (
                      <option key={e.name ?? ''} value={e.name ?? ''}>
                        {e.name ?? 'default'}
                        {e.current && ' (current)'}
                      </option>
                    ))}
                  </select>
                </label>
                {ofShownEnv.length === 0 && <p className="path">No stacks in this env.</p>}
                {ofShownEnv.length > 0 && (
                  <table>
                    <thead>
                      <tr>
                        <th>Stack</th>
                        <th>Cloud</th>
                        <th>Status</th>
                      </tr>
                    </thead>
                    <tbody>
                      {ofShownEnv.map((s) => (
                        <tr key={keyOf(s)} className={keyOf(s) === chosen ? 'selected' : ''}>
                          <td>
                            <button
                              className="link"
                              onClick={() => {
                                setSelected(null);
                                setChosen(keyOf(s));
                              }}
                            >
                              {s.id}
                            </button>
                          </td>
                          <td>{s.cloud}</td>
                          <td>
                            <StatusBadge status={s.status} />
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </details>
            </>
          )}
          {(others.length > 0 || (stacks && stacks.length > 0)) && (
            <p className="note">Status is what the tofu states on this machine record. The clouds are not asked.</p>
          )}
          </div>
          {detail && detail.summary.id === selected && <ProjectStackView key={detail.summary.id} detail={detail} stacks={stacks ?? []} onSelect={select} />}
          {other && <StackView key={chosen} stack={other} />}
        </main>
      </div>
      <footer aria-label="Emrys Health" />
    </>
  );
}
