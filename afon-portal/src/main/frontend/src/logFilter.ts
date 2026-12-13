import type { Span } from './ansi';

/** The lines of a coloured text, each as its spans. */
export function lines(all: Span[]): Span[][] {
  const result: Span[][] = [[]];
  for (const { text, className } of all) {
    text.split('\n').forEach((part, i) => {
      if (i > 0) {
        result.push([]);
      }
      if (part) {
        result[result.length - 1].push({ text: part, className });
      }
    });
  }
  return result;
}

// what starts an entry: a line that logging dates, or one that a run writes of itself or of a stage
const START = /^(\d{4}-\d\d-\d\d |=== |\[\d+\/\d+\]|Stage |WARNING|Warning)/;
const PROBLEM = /^(\d{4}-\d\d-\d\d [^|]*\| (WARN|ERROR) \||Stage .* (failed|could not)|WARNING|Warning)/;

const plain = (line: Span[]) => line.map((span) => span.text).join('');

/**
 * The lines of the entries that match, an entry being a line with those that continue it, such as a stack trace: with `problemsOnly`, the warnings and errors;
 * with `search`, those that have it, whatever the case.
 */
export function filter(all: Span[][], problemsOnly: boolean, search: string): Span[][] {
  if (!problemsOnly && !search) {
    return all;
  }
  const entries: Span[][][] = [];
  for (const line of all) {
    if (entries.length === 0 || START.test(plain(line))) {
      entries.push([]);
    }
    entries[entries.length - 1].push(line);
  }
  const sought = search.toLowerCase();
  return entries
    .filter((entry) => !problemsOnly || PROBLEM.test(plain(entry[0])))
    .filter((entry) => !sought || entry.some((line) => plain(line).toLowerCase().includes(sought)))
    .flat();
}
