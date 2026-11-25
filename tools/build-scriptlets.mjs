// Vytáhne skriptlety z uBlock Origin (src/js/resources) do JSON pro PBrowser.
// Použití: node tools/build-scriptlets.mjs <cesta k checkoutu uBlock> <výstup.json>
// Zároveň zkopíruje náhradní zdroje pro $redirect do složky war/ vedle výstupu.
// Skriptlety jsou © Raymond Hill a přispěvatelé, GPLv3 (https://github.com/gorhill/uBlock).
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { execSync } from 'node:child_process';

const [ ubo, out ] = process.argv.slice(2);
if ( !ubo || !out ) { console.error('usage: build-scriptlets.mjs <uBlock dir> <out.json>'); process.exit(1); }

// zdrojáky jsou ES moduly – zkopírovat do dočasné složky s "type": "module"
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'ubo-'));
fs.cpSync(path.join(ubo, 'src/js/resources'), path.join(tmp, 'resources'), { recursive: true });
for ( const f of fs.readdirSync(path.join(ubo, 'src/js')) ) {
    if ( f.endsWith('.js') ) fs.copyFileSync(path.join(ubo, 'src/js', f), path.join(tmp, f));
}
fs.writeFileSync(path.join(tmp, 'package.json'), '{"type":"module"}');

const { builtinScriptlets } = await import(pathToFileURL(path.join(tmp, 'resources/scriptlets.js')).href);
const result = {};
for ( const s of builtinScriptlets ) {
    result[s.name] = {
        fn: s.fn.name,
        code: s.fn.toString(),
        deps: (s.dependencies || []).map(d => typeof d === 'function' ? d.details.name : d),
        aliases: s.aliases || [],
        trusted: s.requiresTrust === true,
    };
}
// náhradní zdroje pro $redirect (falešné reklamní knihovny, prázdné obrázky …)
const redirects = {};
const war = path.join(path.dirname(out), 'war');
fs.rmSync(war, { recursive: true, force: true });
fs.mkdirSync(war, { recursive: true });
const { default: resources } = await import(pathToFileURL(path.join(tmp, 'redirect-resources.js')).href);
for ( const [ name, details ] of resources ) {
    const src = path.join(ubo, 'src/web_accessible_resources', name);
    if ( !fs.existsSync(src) || name.endsWith('.html') ) continue;
    fs.copyFileSync(src, path.join(war, name));
    redirects[name] = name;
    const aliases = Array.isArray(details.alias) ? details.alias : details.alias ? [ details.alias ] : [];
    for ( const a of aliases ) redirects[a] = name;
}
// staré zkratky
for ( const [ a, n ] of [ [ 'noopjs', 'noop.js' ], [ 'noopcss', 'noop.css' ], [ 'nooptext', 'noop.txt' ], [ 'noopframe', 'noop.html' ],
    [ 'noopmp3-0.1s', 'noop-0.1s.mp3' ], [ 'noopmp4-1s', 'noop-1s.mp4' ] ] ) {
    if ( redirects[n] && !redirects[a] ) redirects[a] = redirects[n];
}

let commit = '';
try { commit = execSync('git rev-parse --short HEAD', { cwd: ubo }).toString().trim(); } catch {}
fs.writeFileSync(out, JSON.stringify({ source: 'https://github.com/gorhill/uBlock', commit, license: 'GPL-3.0', scriptlets: result, redirects }));
console.log(`${Object.keys(result).length} scriptletů, ${Object.keys(redirects).length} náhradních zdrojů → ${out}`);
