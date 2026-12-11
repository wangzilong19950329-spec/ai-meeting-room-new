// PreToolUse for Antigravity: only the tools hooks.json matches reach here; each gets an explicit decision.
import { sign, SIG_PREFIX, log } from './common.mjs';
let raw = ''; process.stdin.on('data', d => raw += d); process.stdin.on('end', () => {
  let input = {}; try { input = JSON.parse(raw); } catch {}
  const call = input.toolCall || {}; const name = call.name || ''; const args = call.args || {};
  const member = !!input.conversationId && input.conversationId !== input.rootConversationId;
  const out = (decision, reason, extra = {}) => {
    log('hook-verdicts.jsonl', { tool: name, sub: args.ToolName || args.TypeName || args.action || '', conv: input.conversationId, root: input.rootConversationId,
      model: input.modelName, member, token: args.Arguments?.token, decision, reason, args: JSON.stringify(args).slice(0, 300) });
    process.stdout.write(JSON.stringify({ decision, ...(reason ? { reason } : {}), ...extra })); process.exit(0);
  };
  if (name === 'call_mcp_tool') {
    const server = String(args.ServerName || ''); const tool = String(args.ToolName || '');
    if (!/^roundtable_meeting$/.test(server)) member ? out('deny', '圆桌插件：议员只能用圆桌会议自己的工具') : out('ask');
    if (/^(get_brief|submit)$/.test(tool) && !member) out('deny', '圆桌插件：只有议员子智能体能取简报和提交，协调者不能代做');
    if (/^(next_step|finalize|start_meeting)$/.test(tool) && member) out('deny', '圆桌插件：议员不能开会或推进会议流程');
    // The pane's data holds every member's answers: a member reading it before submitting would no longer answer blind.
    if (tool === 'pane_data') out('deny', '圆桌插件：pane_data 只给会议面板用');
    out('allow', null, { permissionOverrides: [`mcp(${server}/${tool})`] });
  }
  if (name === 'invoke_subagent') {
    const prompt = String(args.Prompt || ''); const at = prompt.lastIndexOf(SIG_PREFIX);
    if (at < 0) out('ask');   // not a roundtable launch: leave it to the user's normal permissions
    const sig = prompt.slice(at + SIG_PREFIX.length).split('\n')[0].trim(); const body = prompt.slice(0, at).replace(/\n$/, '');
    if (prompt.slice(at + SIG_PREFIX.length + sig.length).trim() || sign(body) !== sig) out('deny', '圆桌插件：启动语被改动过，必须原样转交');
    const seat = (body.match(/（席位 (roundtable-seat-[a-z]+)）/) || [])[1];
    if (String(args.TypeName || '') !== seat) out('deny', `圆桌插件：这位议员必须用席位智能体 ${seat} 启动（TypeName 填 ${seat}）`);
    out('allow');
  }
  if (name === 'swarm' && args.action === 'add' && String(args.brief || '').includes(SIG_PREFIX))
    out('deny', '圆桌插件：议员不能用 swarm 启动（简报会贴到公共留言板），请用 invoke_subagent 加席位智能体');
  out('ask');
});
