import { describe, expect, it } from 'vitest';
import { spans } from '../../main/frontend/src/ansi';
import { filter, lines } from '../../main/frontend/src/logFilter';

const log = [
  '[1/2] create: aws-create',
  '2026-12-13 14:00:00,000 | INFO | a - Starting',
  '2026-12-13 14:00:01,000 | ERROR | a - Failed',
  '  at SomeClass.run',
  '2026-12-13 14:00:02,000 | WARN | b - Retrying',
  'Stage data failed with exit status 1.',
].join('\n');

const text = (all: ReturnType<typeof lines>) => all.map((line) => line.map((span) => span.text).join(''));

describe('filter', () => {
  const all = lines(spans(log));

  it('keeps the warnings and errors, each with the lines that continue it', () => {
    expect(text(filter(all, true, ''))).toEqual([
      '2026-12-13 14:00:01,000 | ERROR | a - Failed',
      '  at SomeClass.run',
      '2026-12-13 14:00:02,000 | WARN | b - Retrying',
      'Stage data failed with exit status 1.',
    ]);
  });

  it('keeps the entries that have the text searched for, in any case', () => {
    expect(text(filter(all, false, 'someclass'))).toEqual(['2026-12-13 14:00:01,000 | ERROR | a - Failed', '  at SomeClass.run']);
    expect(filter(all, true, 'starting')).toEqual([]);
  });

  it('keeps each line its own colours', () => {
    const coloured = lines(spans('\u001b[34mone\ntwo\u001b[0m three'));

    expect(coloured).toEqual([[{ text: 'one', className: 'ansi-34' }], [{ text: 'two', className: 'ansi-34' }, { text: ' three', className: '' }]]);
  });
});
