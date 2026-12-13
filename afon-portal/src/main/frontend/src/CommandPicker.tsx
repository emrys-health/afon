import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { search } from './commandSearch';

/** A drop-down list of the commands, narrowed by what is typed in its box; one is chosen with the mouse, or the arrows and Enter. */
export function CommandPicker({ commands, chosen, onChoose }: { commands: string[]; chosen: string; onChoose: (command: string) => void }) {
  const [open, setOpen] = useState(false);
  const [typed, setTyped] = useState('');
  const [active, setActive] = useState(0);
  const list = useRef<HTMLUListElement>(null);
  const found = search(commands, typed);

  useEffect(() => {
    list.current?.children[active]?.scrollIntoView({ block: 'nearest' });
  }, [active, open]);

  const show = () => {
    setTyped('');
    setActive(Math.max(search(commands, '').indexOf(chosen), 0));
    setOpen(true);
  };

  const choose = (command: string) => {
    setOpen(false);
    onChoose(command);
  };

  const pressed = (event: KeyboardEvent) => {
    if (!open) {
      if (event.key === 'ArrowDown' || event.key === 'Enter') {
        event.preventDefault();
        show();
      }
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      setActive(Math.min(Math.max(active + (event.key === 'ArrowDown' ? 1 : -1), 0), Math.max(found.length - 1, 0)));
    } else if (event.key === 'Enter' && found[active]) {
      event.preventDefault();
      choose(found[active]);
    } else if (event.key === 'Escape') {
      setOpen(false);
    }
  };

  return (
    <div className="picker">
      <input
        role="combobox"
        aria-label="Command to show the help of"
        aria-expanded={open}
        aria-controls="help-commands"
        aria-activedescendant={open && found[active] ? `help-${found[active]}` : undefined}
        spellCheck={false}
        placeholder={open ? 'Search the commands' : undefined}
        value={open ? typed : chosen}
        onClick={() => !open && show()}
        onChange={(e) => {
          setTyped(e.target.value);
          setActive(0);
          setOpen(true);
        }}
        onKeyDown={pressed}
        onBlur={() => setOpen(false)}
      />
      {open && (
        <ul id="help-commands" role="listbox" ref={list}>
          {found.map((command, i) => (
            <li
              key={command}
              id={`help-${command}`}
              role="option"
              aria-selected={command === chosen}
              className={i === active ? 'active' : undefined}
              // before the box loses the focus, which closes the list
              onMouseDown={(e) => {
                e.preventDefault();
                choose(command);
              }}
              onMouseEnter={() => setActive(i)}
            >
              {command}
            </li>
          ))}
          {found.length === 0 && <li className="none">No command matches.</li>}
        </ul>
      )}
    </div>
  );
}
