import { useEffect, useState } from 'react';
import { getProjectStack, getTheme, listProjectStacks, type Detail, type ProjectStack } from './api';
import { Dirs } from './Dirs';
import { byRole, projects } from './project';
import { ProjectStackView } from './ProjectStackView';
import { StatusBadge } from './StatusBadge';

/** How often the page is read again, as the deployer brings project stacks up and down in a terminal. */
const REFRESH_MILLIS = 10_000;

export function App() {
  const [stacks, setStacks] = useState<ProjectStack[] | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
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
        const [list, one] = await Promise.all([listProjectStacks(), selected ? getProjectStack(selected) : null]);
        if (current) {
          setStacks(list);
          setDetail(one);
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

  const link = (id: string) => (
    <button className="link" onClick={() => setSelected(id)}>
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
        {stacks?.length === 0 && <p>No project stacks in the Afon home.</p>}
        <main>
          {stacks && stacks.length > 0 && (
            <div>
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
              <h2>Project stacks</h2>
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
              <p className="note">Status is what the tofu states on this machine record. The clouds are not asked.</p>
            </div>
          )}
          {detail && detail.summary.id === selected && <ProjectStackView key={detail.summary.id} detail={detail} stacks={stacks ?? []} onSelect={setSelected} />}
        </main>
      </div>
      <footer aria-label="Emrys Health" />
    </>
  );
}
