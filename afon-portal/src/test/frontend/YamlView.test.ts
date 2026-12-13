import { describe, expect, it } from 'vitest';
import { highlightYaml } from '../../main/frontend/src/YamlView';

describe('highlightYaml', () => {
  it('marks the keys and comments', () => {
    const html = highlightYaml('# a comment\nrole: tre\n');

    expect(html).toContain('<span class="hljs-comment"># a comment</span>');
    expect(html).toContain('<span class="hljs-attr">role:</span>');
  });

  it('escapes markup in the text', () => {
    expect(highlightYaml('name: <img src=x onerror=alert(1)>')).not.toContain('<img');
  });
});
