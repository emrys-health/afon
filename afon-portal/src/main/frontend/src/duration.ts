/** The time between two times as a run records them, `2026-12-13T14:40:01`, as `45s`, `17m` or `1h 05m`; `null` if either cannot be read. */
export function duration(from: string, to: string | Date): string | null {
  const seconds = Math.round((new Date(to).getTime() - new Date(from).getTime()) / 1000);
  if (!(seconds >= 0)) {
    return null;
  }
  if (seconds < 60) {
    return `${seconds}s`;
  }
  const minutes = Math.floor(seconds / 60);
  return minutes < 60 ? `${minutes}m` : `${Math.floor(minutes / 60)}h ${String(minutes % 60).padStart(2, '0')}m`;
}
