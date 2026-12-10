// Side pane: serves the meeting page (pane.html) and data.json, built on every request from the meeting files the
// server writes, so the page shows the meeting as it runs. Nothing is loaded from the network.
import { createServer } from 'node:http';
import { readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { buildPaneData } from '../../lib/pane-data.mjs';

const HERE = new URL('.', import.meta.url).pathname;
const HOME = process.env.HOME;

/** When the current meeting of a plugin data directory last changed, or -1 when it has none. */
function lastChange(dir) {
  try {
    const id = JSON.parse(readFileSync(join(dir, 'current.json'), 'utf8')).id;
    return statSync(join(dir, 'meetings', id, 'meeting.json')).mtimeMs;
  } catch { return -1; }
}

/** The plugin data directory whose current meeting changed last: this host's, the app's or the CLI's. */
function stateDir() {
  const candidates = [process.env.PLUGIN_DATA, join(HOME, '.gemini/antigravity/plugin_data/roundtable'),
    join(HOME, '.gemini/antigravity-cli/plugin_data/roundtable')].filter(Boolean);
  const found = candidates.filter(dir => lastChange(dir) >= 0).sort((a, b) => lastChange(b) - lastChange(a))[0];
  return found || candidates[0];
}

createServer((req, res) => {
  if (req.url.startsWith('/data.json')) {
    res.setHeader('content-type', 'application/json; charset=utf-8');
    res.setHeader('cache-control', 'no-store');
    try {
      return res.end(JSON.stringify(buildPaneData({ stateDir: stateDir() })));
    } catch (e) {
      res.statusCode = 500;
      return res.end(JSON.stringify({ error: String(e.message || e) }));
    }
  }
  res.setHeader('content-type', 'text/html; charset=utf-8');
  res.end(readFileSync(join(HERE, 'pane.html')));
}).listen(Number(process.env.ANTIGRAVITY_SIDECAR_WEB_PORT || 4719), '127.0.0.1');
