import hljs from 'highlight.js/lib/core';
import yaml from 'highlight.js/lib/languages/yaml';
import { useMemo } from 'react';

hljs.registerLanguage('yaml', yaml);

/** A YAML text with its syntax highlighted: the colours are in styles.css. */
export function YamlView({ text }: { text: string }) {
  // highlight.js escapes what it is given, so the text cannot add markup of its own, which YamlView.test.ts checks
  const html = useMemo(() => highlightYaml(text), [text]);
  return (
    <pre>
      <code dangerouslySetInnerHTML={{ __html: html }} />
    </pre>
  );
}

export function highlightYaml(text: string): string {
  return hljs.highlight(text, { language: 'yaml' }).value;
}
