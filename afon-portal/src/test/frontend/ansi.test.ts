import { describe, expect, it } from 'vitest';
import { spans } from '../../main/frontend/src/ansi';

const ESC = '\u001b';

describe('spans', () => {
  it('colours a line as the logging writes it, without the codes', () => {
    const line = `${ESC}[33m14:00${ESC}[0;39m | ${ESC}[1;31mERROR${ESC}[0;39m | ${ESC}[36mLogger${ESC}[0;39m`;

    expect(spans(line)).toEqual([
      { text: '14:00', className: 'ansi-33' },
      { text: ' | ', className: '' },
      { text: 'ERROR', className: 'ansi-31 ansi-bold' },
      { text: ' | ', className: '' },
      { text: 'Logger', className: 'ansi-36' },
    ]);
  });

  it('carries a colour over lines, and drops the codes that are not colours', () => {
    expect(spans(`${ESC}[34mone\ntwo${ESC}[2K${ESC}[m three`)).toEqual([
      { text: 'one\ntwo', className: 'ansi-34' },
      { text: ' three', className: '' },
    ]);
  });
});
