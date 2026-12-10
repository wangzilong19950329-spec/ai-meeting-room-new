// Progress pane (to be replaced by the v3 pane): serves a page that polls the meeting state written by the plugin's MCP server.
import { createServer } from 'node:http';
import { readFileSync, existsSync, statSync } from 'node:fs';
import { join } from 'node:path';
const HOME = process.env.HOME;
const candidates = () => [process.env.PLUGIN_DATA, join(HOME, '.gemini/antigravity/plugin_data/roundtable'),
  join(HOME, '.gemini/antigravity-cli/plugin_data/roundtable')].filter(Boolean);
function state() {
  const found = candidates().map(dir => ({ dir, file: join(dir, 'meeting.json') })).filter(c => existsSync(c.file))
    .sort((a, b) => statSync(b.file).mtimeMs - statSync(a.file).mtimeMs)[0];
  if (!found) return { empty: true, looked: candidates() };
  const m = JSON.parse(readFileSync(found.file, 'utf8'));
  const events = existsSync(join(found.dir, 'events.jsonl')) ? readFileSync(join(found.dir, 'events.jsonl'), 'utf8').trim().split('\n').slice(-8).map(l => JSON.parse(l)) : [];
  return { dir: found.dir, stage: m.stage, done: m.done, accepted: Object.keys(m.accepted || {}), attempts: m.attempts || {}, events };
}
const PAGE = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>圆桌</title><style>
:root{--bg:#fafaf8;--ink:#1c1c1a;--muted:#5b5b57;--line:#e2e1dc;--ok:#0f766e;--wait:#b45309}
@media (prefers-color-scheme:dark){:root{--bg:#1b1b1a;--ink:#ecebe6;--muted:#a3a29c;--line:#3a3936}}
body{margin:0;padding:16px;background:var(--bg);color:var(--ink);font:14px/1.6 -apple-system,"PingFang SC",sans-serif}
h1{font-size:16px;margin:0 0 4px}.muted{color:var(--muted);font-size:12px}
table{border-collapse:collapse;width:100%;margin-top:12px}td,th{border-bottom:1px solid var(--line);padding:6px;text-align:left}
.ok{color:var(--ok)}.wait{color:var(--wait)}</style>
<h1>圆桌会议</h1><p class="muted" id="where">读取中…</p><table id="t"></table><p class="muted" id="ev"></p>
<script>
const stages=['blind','review','response'], names={blind:'盲答',review:'审查',response:'回应'}, members=['甲','乙','丙'];
async function tick(){try{const s=await (await fetch('state')).json();
 if(s.empty){where.textContent='还没有会议。查找过：'+s.looked.join('，');t.innerHTML='';return}
 where.textContent=(s.done?'已出报告':'进行中：'+(names[s.stage]||s.stage))+' · '+s.dir;
 t.innerHTML='<tr><th>议员</th>'+stages.map(x=>'<th>'+names[x]+'</th>').join('')+'</tr>'+members.map(m=>'<tr><td>'+m+'</td>'+stages.map(x=>{const k=x+':'+m;const ok=s.accepted.includes(k);const n=s.attempts[k]||0;return '<td class="'+(ok?'ok':'wait')+'">'+(ok?'已收下':(n?'已退回 '+n+' 次':'等待'))+'</td>'}).join('')+'</tr>').join('');
 ev.textContent='最近：'+s.events.map(e=>e.type+(e.member?'·'+e.member:'')+(e.accepted===false?'（退回）':'')).join('，');
}catch(e){where.textContent='读取失败：'+e}}
tick();setInterval(tick,3000);
</script>`;
createServer((req, res) => {
  if (req.url.startsWith('/state')) { res.setHeader('content-type', 'application/json; charset=utf-8'); return res.end(JSON.stringify(state())); }
  res.setHeader('content-type', 'text/html; charset=utf-8'); res.end(PAGE);
}).listen(Number(process.env.ANTIGRAVITY_SIDECAR_WEB_PORT || 4719), '127.0.0.1');
