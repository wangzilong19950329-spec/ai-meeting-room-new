// Side pane: serves the meeting page (pane.html) and data.json, built on every request from the meeting files the
// server writes, so the page shows the meeting as it runs. Nothing is loaded from the network.
import { createServer } from 'node:http';
import { readFileSync, existsSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { buildPaneData } from '../../lib/pane-data.mjs';

const HERE = new URL('.', import.meta.url).pathname;
const DATA = process.env.ROUNDTABLE_DATA || join(HERE, '../../data');
const HOME = process.env.HOME;

/** The meeting directory with the most recently changed meeting.json: this host's first, then the app's and the CLI's. */
function stateDir() {
  const candidates = [process.env.PLUGIN_DATA, join(HOME, '.gemini/antigravity/plugin_data/roundtable'),
    join(HOME, '.gemini/antigravity-cli/plugin_data/roundtable')].filter(Boolean);
  const found = candidates.filter(dir => existsSync(join(dir, 'meeting.json')))
    .sort((a, b) => statSync(join(b, 'meeting.json')).mtimeMs - statSync(join(a, 'meeting.json')).mtimeMs)[0];
  return found || candidates[0];
}

createServer((req, res) => {
  if (req.url.startsWith('/data.json')) {
    res.setHeader('content-type', 'application/json; charset=utf-8');
    res.setHeader('cache-control', 'no-store');
    try {
      return res.end(JSON.stringify(buildPaneData({ stateDir: stateDir(), dataDir: DATA })));
    } catch (e) {
      res.statusCode = 500;
      return res.end(JSON.stringify({ error: String(e.message || e) }));
    }
  }
  res.setHeader('content-type', 'text/html; charset=utf-8');
  res.end(readFileSync(join(HERE, 'pane.html')));
}).listen(Number(process.env.ANTIGRAVITY_SIDECAR_WEB_PORT || 4719), '127.0.0.1');
