import { useState, type ReactNode } from 'react';

/** A part of a view that is closed until the reader opens it, whose content is only there while open: a closed log is not read. */
export function Section({ title, children }: { title: ReactNode; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <details className="section" onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>
        <h3>{title}</h3>
      </summary>
      {open && children}
    </details>
  );
}
