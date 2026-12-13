import { describe, expect, it } from 'vitest';
import { duration } from '../../main/frontend/src/duration';

describe('duration', () => {
  it('is in the largest units that say enough', () => {
    expect(duration('2026-12-13T14:00:00', '2026-12-13T14:00:45')).toBe('45s');
    expect(duration('2026-12-13T14:00:00', '2026-12-13T14:17:30')).toBe('17m');
    expect(duration('2026-12-13T14:00:00', '2026-12-13T15:05:00')).toBe('1h 05m');
  });

  it('is unknown if a time cannot be read, or they are the wrong way round', () => {
    expect(duration('', '2026-12-13T14:00:00')).toBeNull();
    expect(duration('2026-12-13T14:00:00', '2026-12-13T13:00:00')).toBeNull();
  });
});
