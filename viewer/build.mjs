// Builds dist/DriveViewer.html: one file with the map library, the shared coverage rules (built by
// Gradle from signal-probe/rules) and the viewer's own code inlined, so it opens with a double-click.
//   node viewer/build.mjs            (builds the rules first, with ../signal-probe/gradlew)
//   node viewer/build.mjs --no-gradle (uses the rules already built)
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const probe = join(here, '..', 'signal-probe');
const rulesJs = join(probe, 'rules', 'build', 'dist', 'js', 'productionLibrary', 'signal-probe-rules.js');

if (!process.argv.includes('--no-gradle')) {
  execFileSync(join(probe, process.platform === 'win32' ? 'gradlew.bat' : 'gradlew'),
    [':rules:jsNodeProductionLibraryDistribution', '-q'], { cwd: probe, stdio: 'inherit' });
}

const read = (p) => readFileSync(join(here, p), 'utf8');
const dataUrl = (p) => 'data:image/png;base64,' + readFileSync(join(here, p)).toString('base64');
// Keep "</script>" inside the code from closing the tag early.
const safeJs = (s) => s.replace(/<\/script/gi, '<\\/script').replace(/\/\/# sourceMappingURL=.*$/gm, '');

const version = JSON.parse(readFileSync(join(here, 'package.json'), 'utf8')).version;
const parts = {
  'vendor/leaflet/leaflet.css': read('vendor/leaflet/leaflet.css')
    .replace('url(images/layers.png)', `url(${dataUrl('vendor/leaflet/layers.png')})`)
    .replace('url(images/layers-2x.png)', `url(${dataUrl('vendor/leaflet/layers-2x.png')})`),
  'src/viewer.css': read('src/viewer.css'),
  'vendor/leaflet/leaflet.js': safeJs(read('vendor/leaflet/leaflet.js')),
  rules: safeJs(readFileSync(rulesJs, 'utf8')),
  'src/library.js': safeJs(read('src/library.js')),
  'src/pointlayer.js': safeJs(read('src/pointlayer.js')),
  'src/analysis.js': safeJs(read('src/analysis.js')),
  'src/hexlayer.js': safeJs(read('src/hexlayer.js')),
  'vendor/h3-js/h3-js.umd.js': safeJs(read('vendor/h3-js/h3-js.umd.js').replace(/\n\/\/# sourceMappingURL=.*$/, '')),
  'src/viewer.js': safeJs(read('src/viewer.js')),
};

// The tab icon (the Signal Probe pin), inlined so the one-file viewer needs nothing beside it.
const favicon = 'data:image/svg+xml,' + encodeURIComponent(read('src/favicon.svg').replace(/<!--[\s\S]*?-->/g, '').replace(/\s+/g, ' ').trim());
let html = read('src/DriveViewer.html').replace('/*VERSION*/', version).replace('/*FAVICON*/', () => favicon);
for (const [k, v] of Object.entries(parts)) {
  const marker = `/*INLINE:${k}*/`;
  if (!html.includes(marker)) throw new Error('missing ' + marker);
  html = html.replace(marker, () => v);
}
mkdirSync(join(here, 'dist'), { recursive: true });
writeFileSync(join(here, 'dist', 'DriveViewer.html'), html);
console.log(`dist/DriveViewer.html ${version} (${Math.round(html.length / 1024)} KB)`);
