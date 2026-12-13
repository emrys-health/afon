import type { Member } from './project';
import { StatusBadge } from './StatusBadge';

/** Project stacks that one has to do with, each selected by clicking it, unless it has no file. */
export function Related({ label, stacks, onSelect }: { label: string; stacks: Member[]; onSelect: (id: string) => void }) {
  if (stacks.length === 0) {
    return null;
  }
  return (
    <p className="related">
      {label}:
      {stacks.map(({ id, status }) => (
        <span key={id}>
          {status === 'missing' ? (
            id
          ) : (
            <button className="link" onClick={() => onSelect(id)}>
              {id}
            </button>
          )}{' '}
          <StatusBadge status={status} />
        </span>
      ))}
    </p>
  );
}
