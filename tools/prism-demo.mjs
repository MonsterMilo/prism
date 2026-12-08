// Builds prism-demo.json, the data behind the website's "Try the menu" demo, from Prism itself: the
// menu's themes (Theme.java), the built-ins' names and descriptions (plugin.properties), and the
// settings schemas Prism writes to its config folder when it runs. The release job makes it from the
// Windows smoke test's config folder and attaches it to the release; the website reads the newest.
//
//   node tools/prism-demo.mjs <prism repo> <Prism config folder> <out file>
//
// Keys are never read: Sources and keys rows are shown with no key set.
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const [repo, config, file] = process.argv.slice(2);
if (!repo || !config || !file) {
  console.error('usage: node tools/prism-demo.mjs <prism repo> <Prism config folder> <out file>');
  process.exit(1);
}
const read = p => readFileSync(p, 'utf8');
const json = p => JSON.parse(read(p));

// ARGB int (as written in Java) -> CSS colour.
function css(hex) {
  const v = Number(hex) >>> 0;
  const a = (v >>> 24) & 255, r = (v >>> 16) & 255, g = (v >>> 8) & 255, b = v & 255;
  return a === 255 ? `rgb(${r},${g},${b})` : `rgba(${r},${g},${b},${+(a / 255).toFixed(3)})`;
}

// ---------------------------------------------------------------- themes
const themeSrc = read(join(repo, 'java/core/src/main/java/prism/core/menu/Theme.java'));
const FIELDS = ['dim', 'window', 'sidebar', 'border', 'card', 'cardBorder', 'rowHover', 'text', 'muted', 'faint', 'section',
  'accent', 'accentText', 'accentHover', 'track', 'knob', 'knobOff', 'ctrl', 'ctrlBorder', 'ctrlHover', 'navActive',
  'navActiveText', 'navActiveBorder', 'navHover', 'navText', 'shadow', 'glow'];
const themes = [];
for (const m of themeSrc.matchAll(/new Theme\("(\w+)", (true|false)\);([\s\S]*?)return t;/g)) {
  const [, name, light, body] = m;
  const raw = Object.fromEntries(FIELDS.map(f => [f, '0']));
  for (const a of body.matchAll(/t\.(\w+) = (0x[0-9A-Fa-f]+|0);/g)) raw[a[1]] = a[2];
  const list = key => {
    const l = body.match(new RegExp(`t\\.${key} = new int\\[\\] \\{([^}]*)\\}`));
    return l ? l[1].split(',').map(s => css(s.trim())) : null;
  };
  const t = { name, light: light === 'true' };
  for (const f of FIELDS) t[f] = raw[f] === '0' ? null : css(raw[f]);
  t.good = css('0xFF3DBE6E');
  t.bad = css('0xFFE5484D');
  t.topLine = list('topLine');
  t.gem = list('gem');
  // the window's own alpha, so the Background opacity setting can scale it
  themes.push(t);
}
if (themes.length < 6) throw new Error(`found ${themes.length} themes in Theme.java`);

// ---------------------------------------------------------------- pages
const props = id => {
  const p = join(repo, `java/builtins/${id}/src/main/resources/plugin.properties`);
  return Object.fromEntries(read(p).split('\n').filter(l => l.includes('=')).map(l => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).trim()]));
};
const schema = id => json(join(config, `${id}.schema.json`));
const core = schema('prism.settings');

// in the order the menu lists them (the built-ins load in this order)
const BUILTINS = ['stats', 'nicks', 'tags', 'lobby', 'anticheat', 'helpers', 'visuals'];
const ICONS = { prism: 'gear', 'prism.sources': 'key', catalog: 'plus', stats: 'bars', nicks: 'person', tags: 'tag', lobby: 'hourglass',
  anticheat: 'shield', helpers: 'clock', visuals: 'eye' };

const clean = sections => sections.map(s => ({
  key: s.key, label: s.label, description: s.description || '', layout: s.layout || 'list', folded: !!s.folded,
  columns: s.columns || [], settings: s.settings
}));

const pages = [
  { id: 'prism', title: 'Prism', subtitle: 'The menu and how Prism talks to you.', icon: ICONS.prism, sections: clean(core.sections) },
  { id: 'prism.sources', title: 'Sources and keys', subtitle: 'Your API keys, kept encrypted on this PC', icon: ICONS['prism.sources'], sources: true }
];
for (const id of BUILTINS) {
  const p = props(id), s = schema(id);
  pages.push({ id, title: p.name, subtitle: p.description, icon: p.icon || ICONS[id], group: 'Built-in', toggleable: true, sections: clean(s.sections) });
}
pages.push({ id: 'catalog', title: 'Get plugins', subtitle: 'Plugins approved on the Prism website.', icon: ICONS.catalog,
  note: 'Plugins approved on this website show up here, to install in one click.' });

const state = json(join(config, 'prism.sources.state.json'));
const sources = state.sources.map(r => ({
  id: r.id, label: r.label, what: r.what, whats: r.whats || {}, host: r.host, needsKey: !!r.needsKey, canTest: !!r.canTest,
  enabled: r.enabled !== false, users: (r.users || []).join(', ')
}));

const out = { version: core.version, themes, pages, sources };
writeFileSync(file, JSON.stringify(out, null, 1) + '\n');
console.log(`wrote ${file}: Prism ${out.version}, ${themes.length} themes, ${pages.length} pages, ${sources.length} sources`);
if (!existsSync(file)) process.exit(1);
