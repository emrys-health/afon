/** A run of text that has one style, with the classes that show it. */
export interface Span {
  text: string;
  className: string;
}

// a CSI escape sequence: its parameters and its final letter, of which only m, that of the colours, is shown
const ESCAPE = /\u001b\[([0-9;?]*)([A-Za-z])/g;

/** Splits a text with ANSI codes, as logging and tofu write them, into spans of one colour each, without the codes. */
export function spans(text: string): Span[] {
  const result: Span[] = [];
  let colour: number | null = null;
  let bold = false;
  let from = 0;
  const add = (to: number) => {
    if (to > from) {
      const className = [colour === null ? '' : `ansi-${colour}`, bold ? 'ansi-bold' : ''].filter(Boolean).join(' ');
      result.push({ text: text.slice(from, to), className });
    }
  };
  for (const match of text.matchAll(ESCAPE)) {
    add(match.index);
    from = match.index + match[0].length;
    if (match[2] !== 'm') {
      continue;
    }
    // no parameter is a reset
    for (const code of match[1].split(';').map(Number)) {
      if (code === 0) {
        colour = null;
        bold = false;
      } else if (code === 1) {
        bold = true;
      } else if (code === 22) {
        bold = false;
      } else if (code === 39) {
        colour = null;
      } else if ((code >= 30 && code <= 37) || (code >= 90 && code <= 97)) {
        colour = code;
      }
    }
  }
  add(text.length);
  return result;
}
