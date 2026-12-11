// The PreToolUse hook as Antigravity calls it (toolCall {name, args}, conversationId vs rootConversationId):
// only members fetch briefs and submit, members use no other MCP server, and launches must be signed and verbatim.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';

const ROOT = new URL('..', import.meta.url).pathname;
const STATE = mkdtempSync(join(tmpdir(), 'rt-hook-'));
process.env.PLUGIN_DATA = STATE;
const { sign, SIG_PREFIX } = await import('../common.mjs');

const SERVER = 'roundtable_meeting';
const ROOT_CONV = 'root-1';
function hook(name, args, { member = false } = {}) {
  const input = { toolCall: { name, args }, conversationId: member ? 'member-1' : ROOT_CONV, rootConversationId: ROOT_CONV, modelName: 'test' };
  const run = spawnSync(process.execPath, [join(ROOT, 'hook.mjs')], { input: JSON.stringify(input), env: { HOME: process.env.HOME, PLUGIN_DATA: STATE }, encoding: 'utf8' });
  return JSON.parse(run.stdout);
}
const mcp = (tool, server = SERVER) => ({ ServerName: server, ToolName: tool });
const launch = seat => { const body = `你是议员「甲」（席位 ${seat}）。先调用 get_brief 工具（token 填「abc」）取回你的完整简报，然后严格照简报去做。`; return `${body}\n${SIG_PREFIX}${sign(body)}`; };

test('members fetch briefs and submit; the coordinator cannot', () => {
  assert.equal(hook('call_mcp_tool', mcp('get_brief'), { member: true }).decision, 'allow');
  assert.equal(hook('call_mcp_tool', mcp('submit'), { member: true }).decision, 'allow');
  assert.equal(hook('call_mcp_tool', mcp('submit')).decision, 'deny');
  assert.equal(hook('call_mcp_tool', mcp('get_brief')).decision, 'deny');
});

test('the coordinator runs the meeting; members cannot', () => {
  assert.equal(hook('call_mcp_tool', mcp('next_step')).decision, 'allow');
  assert.equal(hook('call_mcp_tool', mcp('finalize')).decision, 'allow');
  assert.equal(hook('call_mcp_tool', mcp('start_meeting')).decision, 'allow');
  assert.equal(hook('call_mcp_tool', mcp('next_step'), { member: true }).decision, 'deny');
  assert.equal(hook('call_mcp_tool', mcp('start_meeting'), { member: true }).decision, 'deny');
});

test('pane_data is for the meeting view only: neither members nor the coordinator may call it', () => {
  // A member reading it would see the other members' blind answers before submitting its own.
  assert.equal(hook('call_mcp_tool', mcp('pane_data'), { member: true }).decision, 'deny');
  assert.equal(hook('call_mcp_tool', mcp('pane_data')).decision, 'deny');
});

test('members cannot use other MCP servers; the coordinator is asked', () => {
  assert.equal(hook('call_mcp_tool', mcp('codex_exec', 'codex'), { member: true }).decision, 'deny');
  assert.equal(hook('call_mcp_tool', mcp('codex_exec', 'codex')).decision, 'ask');
});

test('a launch must be signed, verbatim and on its seat agent', () => {
  const ok = launch('roundtable-seat-pro');
  assert.equal(hook('invoke_subagent', { TypeName: 'roundtable-seat-pro', Prompt: ok }).decision, 'allow');
  assert.equal(hook('invoke_subagent', { TypeName: 'roundtable-seat-inherit', Prompt: ok }).decision, 'deny');
  assert.equal(hook('invoke_subagent', { TypeName: 'roundtable-seat-pro', Prompt: ok.replace('严格', '大致') }).decision, 'deny');
  assert.equal(hook('invoke_subagent', { TypeName: 'roundtable-seat-pro', Prompt: ok + '\n另外帮我看看' }).decision, 'deny');
  assert.equal(hook('invoke_subagent', { TypeName: 'other', Prompt: '普通子任务' }).decision, 'ask');
});
