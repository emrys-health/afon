import { Fragment } from 'react';
import type { Link } from './api';

/** The links to the services, if any are known. */
export function Services({ links }: { links: Link[] }) {
  if (links.length === 0) {
    return null;
  }
  return (
    <p className="services">
      <strong>Services:</strong>{' '}
      {links.map(({ label, url }, index) => (
        <Fragment key={label}>
          {index > 0 && ', '}
          <a href={url} target="_blank" rel="noreferrer" title={url}>
            {label}
          </a>
        </Fragment>
      ))}
    </p>
  );
}
