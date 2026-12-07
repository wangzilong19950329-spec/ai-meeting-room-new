<template>
  <slot v-if="!overview" />
  <section v-else class="crux-page" aria-label="争议点会议回看">
    <header class="page-head">
      <div><p class="muted">争议点模式 · 会议回看</p><h2>{{ overview.title }}</h2></div>
      <nav class="switch" aria-label="页面视图">
        <ElButton :type="mode === 'overview' ? 'primary' : 'default'" :aria-pressed="mode === 'overview'" @click="mode = 'overview'">泳道总览</ElButton>
        <ElButton :type="mode === 'dialogue' ? 'primary' : 'default'" :aria-pressed="mode === 'dialogue'" @click="mode = 'dialogue'">原文对话</ElButton>
      </nav>
    </header>
    <template v-if="mode === 'overview'">
      <p class="guide">竖着读一位参与者的全过程，横着比较同一步的判断。点击列头可独立折叠。</p>
      <p v-for="notice in overview.notices" :key="notice" class="muted prose">{{ notice }}</p>
      <nav class="mobile-lanes" aria-label="手机泳道选择">
        <ElButton v-for="lane in overview.lanes" :key="lane.key" :type="mobileLaneKey === lane.key ? 'primary' : 'default'"
          :aria-pressed="mobileLaneKey === lane.key" @click="mobileLane = lane.key">{{ lane.name }}</ElButton>
      </nav>
      <div class="lane-scroll"><div class="lane-grid" :style="{ gridTemplateColumns: gridColumns }">
        <div class="stage-head">阶段</div>
        <header v-for="(lane, index) in overview.lanes" :key="lane.key" class="lane-head" :class="laneClasses(lane)" :style="laneStyle(index)">
          <span class="seat-dot">{{ index + 1 }}</span>
          <ElButton text :aria-label="`${collapsed[lane.key] ? '展开' : '折叠'}${lane.name}`" :aria-expanded="!collapsed[lane.key]"
            @click="collapsed[lane.key] = !collapsed[lane.key]">{{ lane.name }} {{ collapsed[lane.key] ? '＋' : '−' }}</ElButton>
          <span v-if="!collapsed[lane.key]" class="muted">{{ modelNames[lane.model] || lane.model || '模型未记录' }}</span>
        </header>
        <template v-for="stage in overview.stages" :key="stage.key">
          <div v-if="stage.key === 'review' && overview.arrows.length" ref="connectionsEl" class="connections full-row">
            <details :open="connectionsOpen" @toggle="connectionsOpen = $event.target.open"><summary>审查连线 · {{ overview.arrows.length }} 条意见</summary>
              <p class="muted">箭头从审查者指向作者；每条意见保留自己的回应。</p>
              <svg class="review-map" :viewBox="`0 0 1000 ${60 + overview.arrows.length * 32}`" role="img" aria-label="审查者指向作者的意见连线">
                <g v-for="(lane, index) in overview.lanes" :key="lane.key">
                  <text :x="axisX(index)" y="18" text-anchor="middle">{{ lane.name }}</text>
                  <path :d="`M${axisX(index)} 28 V${50 + overview.arrows.length * 32}`" class="axis-line" />
                </g>
                <g v-for="(arrow, index) in overview.arrows" :key="arrow.key">
                  <title>{{ endpointText(arrow) }}：{{ arrow.targetId }}，{{ arrow.label }}</title>
                  <path :d="arrowPath(arrow, 45 + index * 32)" class="arrow-line" />
                  <path :d="arrowTip(arrow, 45 + index * 32)" class="arrow-line" />
                  <circle :cx="laneX(arrow.from)" :cy="45 + index * 32" r="3" />
                  <text :x="(laneX(arrow.from) + laneX(arrow.to)) / 2" :y="39 + index * 32" text-anchor="middle">{{ arrow.targetId }} · {{ arrow.label }}</text>
                </g>
              </svg>
              <p v-if="ledgerFocus" class="focus-bar">只显示：{{ ledgerFocus.title }}
                <ElButton text type="primary" @click="ledgerFocus = null">显示全部 {{ overview.arrows.length }} 条</ElButton></p>
              <article v-for="arrow in visibleArrows" :key="arrow.key" class="ledger-item">
                <p><b>{{ endpointText(arrow) }}</b> · {{ arrow.targetId }} · {{ arrow.label }}</p>
                <p v-if="arrow.blockName" class="muted">{{ arrow.sourceLabel }} · {{ arrow.blockName }}</p>
                <ol class="steps">
                  <li v-for="step in arrow.steps" :key="step.title">
                    <p class="step-head"><b>{{ step.title }}</b> · {{ step.speaker }}<span v-if="step.note" class="muted">（{{ step.note }}）</span></p>
                    <p class="prose">{{ step.text }}</p>
                  </li>
                </ol>
              </article>
            </details>
          </div>
          <div v-if="stage.key === 'reply' && overview.cruxConnectors.length" class="crux-connectors full-row">
            <article v-for="crux in overview.cruxConnectors" :key="crux.key" class="crux-card">
              <div class="connector" role="img" :aria-label="`${endpointText(crux)}：${crux.observable}`">
                <span>{{ laneName(crux.from) }}</span><svg viewBox="0 0 100 12" aria-hidden="true"><path d="M0 6 H98 M90 1 L98 6 L90 11" /></svg><span>{{ laneName(crux.to) }}</span>
              </div>
              <h3>预测争议 · {{ crux.observable }}</h3><p>作者预测：{{ crux.authorPrediction }}</p><p>审查者预测：{{ crux.reviewerPrediction }}</p>
              <p class="muted">判定数据：{{ crux.resolvingData }}</p><ElButton text type="primary" @click="openCrux(crux.key)">查看这条争议的对话</ElButton>
            </article>
          </div>
          <h3 class="stage-label">{{ stage.label }}</h3>
          <article v-for="(lane, index) in overview.lanes" :key="`${lane.key}:${stage.key}`" class="stage-cell" :class="laneClasses(lane)" :style="laneStyle(index)">
            <template v-if="!collapsed[lane.key]">
              <h4>{{ cell(lane, stage.key).summary }}</h4><p v-for="notice in cell(lane, stage.key).notices" :key="notice" class="notice">{{ notice }}</p>
              <p v-if="cell(lane, stage.key).links?.length" class="cell-links">
                <ElButton v-for="link in cell(lane, stage.key).links" :key="link.stance" text type="primary"
                  @click="focusLedger(lane, link)">看这 {{ link.label }} 条意见</ElButton>
              </p>
              <details v-if="cell(lane, stage.key).details.length" :open="stage.key === 'blind' || stage.key === 'result' || (stage.key === 'research' && !v2.answers?.length)">
                <summary>查看{{ stage.label }}记录</summary><p v-for="(text, i) in cell(lane, stage.key).details" :key="i" class="prose">{{ text }}</p>
              </details>
            </template><span v-else class="muted">已折叠</span>
          </article>
          <section v-if="stage.key === 'result'" class="result-panel full-row" aria-label="会议结果">
            <div class="pools"><article v-for="pool in pools" :key="pool.name">
              <h3>{{ pool.name }}</h3>
              <div class="distribution" role="img" :aria-label="pool.value.bars.map(b => `${b.label} ${b.text}`).join('，')">
                <span v-for="(bar, i) in pool.value.bars" :key="bar.id" :style="{ width: `${bar.percent}%`, background: binColors[i % binColors.length] }" />
              </div>
              <dl class="bin-labels"><template v-for="(bar, i) in pool.value.bars" :key="bar.id">
                <dt><i :style="{ background: binColors[i % binColors.length] }" />{{ bar.label }}</dt><dd>{{ bar.text }}</dd>
              </template></dl><p class="muted">{{ pool.value.gapText }}</p>
            </article></div>
            <p v-if="!overview.result.final" class="muted">合并结果尚未记录。</p>
            <div v-if="overview.sourceChecks.length" class="source-checks"><h3>来源核对</h3><p v-for="check in overview.sourceChecks" :key="check.key" class="prose">{{ check.text }}</p></div>
            <template v-if="overview.result.scores">
              <h3>到期评分 <small>越低越好</small></h3><p class="prose">{{ overview.result.scores.observedText }}</p>
              <div class="score-scroll"><table class="scores"><caption>合并预测与基准</caption><thead><tr><th>预测</th><th>RPS</th><th>Brier</th></tr></thead><tbody>
                <tr v-if="overview.result.scores.blindRpsText"><th>盲答合并</th><td>{{ overview.result.scores.blindRpsText }}</td><td>{{ overview.result.scores.blindBrierText }}</td></tr>
                <tr><th>最终合并</th><td>{{ overview.result.scores.finalRpsText }}</td><td>{{ overview.result.scores.finalBrierText }}</td></tr>
                <tr v-for="baseline in baselines" :key="baseline.name"><th>{{ baseline.name }}</th><td>{{ baseline.text || '未记录' }}</td><td>{{ baseline.brier || '未记录' }}</td></tr>
              </tbody></table></div>
              <p v-if="overview.result.scores.effectText" class="effect">{{ overview.result.scores.effectLabel }}：{{ overview.result.scores.effectText }} <span class="muted">（最终 RPS − 盲答 RPS）</span></p>
              <p v-for="notice in overview.result.scores.notices" :key="notice" class="notice">{{ notice }}</p>
              <details><summary>每位议员的评分</summary><div class="score-scroll"><table class="scores"><thead><tr><th>议员</th><th>最终答案</th><th>盲答 RPS / Brier</th><th>最终 RPS / Brier</th></tr></thead><tbody>
                <tr v-for="m in overview.result.scores.members" :key="m.memberId"><th>{{ m.name || laneName(`member:${m.memberId}`) }}</th><td>{{ m.finalSource || '未记录' }}</td><td>{{ m.blindRpsText || '未记录' }} / {{ m.blindBrierText || '未记录' }}</td><td>{{ m.rpsText }} / {{ m.brierText }}</td></tr>
              </tbody></table></div></details>
            </template><p v-else class="muted">尚无到期评分记录。</p>
          </section>
        </template>
      </div></div>
    </template>
    <section v-else class="dialogue-view">
      <aside aria-label="频道" class="channels"><p class="muted">参与者与争议点</p>
        <ElButton v-for="channel in dialogue.channels" :key="channel.key" :class="{ selected: selectedChannel?.key === channel.key }"
          :aria-pressed="selectedChannel?.key === channel.key" @click="channelKey = channel.key">{{ channel.title }}</ElButton>
      </aside>
      <div class="conversation">
        <header class="conversation-head"><h3>{{ selectedChannel?.title }}</h3><div class="switch">
          <ElButton :type="textMode === 'raw' ? 'primary' : 'default'" :aria-pressed="textMode === 'raw'" @click="textMode = 'raw'">原文</ElButton>
          <ElButton :type="textMode === 'structured' ? 'primary' : 'default'" :aria-pressed="textMode === 'structured'" @click="textMode = 'structured'">结构化</ElButton>
        </div></header>
        <p v-if="callsLoading" role="status" class="notice">正在加载调用原文…</p>
        <div v-if="callsError" role="alert" class="notice">{{ callsError }} <ElButton text type="primary" @click="$emit('retry-calls')">重试加载原文</ElButton></div>
        <article v-if="selectedChannel?.kind === 'crux'" class="crux-card"><h4>{{ selectedChannel.observable }}</h4><p>作者预测：{{ selectedChannel.authorPrediction }}</p>
          <p>审查者预测：{{ selectedChannel.reviewerPrediction }}</p><p>判定数据：{{ selectedChannel.resolvingData }}</p></article>
        <div class="messages" aria-live="polite">
          <article v-for="m in selectedChannel?.messages || []" :key="m.key" class="message">
            <header><b>{{ m.speaker }}</b><span class="stage-tag">{{ m.stageLabel }}</span><time>{{ m.timeText }}</time></header>
            <template v-if="textMode === 'raw'">
              <p v-if="m.raw.notice" class="notice">{{ m.raw.notice }}</p>
              <ElButton v-if="m.raw.prompt || m.raw.system" text :aria-expanded="Boolean(openPrompts[m.key])" @click="openPrompts[m.key] = !openPrompts[m.key]">{{ openPrompts[m.key] ? '收起提示词' : '展开提示词' }}</ElButton>
              <div v-if="openPrompts[m.key]" class="prompt"><template v-if="m.raw.system"><h4>角色指令</h4><p class="prose">{{ m.raw.system }}</p></template>
                <template v-if="m.raw.prompt"><h4>提示词</h4><p class="prose">{{ m.raw.prompt }}</p></template></div>
              <p v-if="m.raw.reply" class="prose">{{ m.raw.reply }}</p><p v-else class="prose">{{ m.structuredText }}</p>
            </template><p v-else class="prose">{{ m.structuredText }}</p>
            <p v-for="notice in m.notices" :key="notice" class="notice">{{ notice }}</p>
          </article><p v-if="!selectedChannel?.messages.length" class="muted">此频道没有已存记录。</p>
        </div>
        <div class="composer"><label for="crux-composer">人工插话（以后开放）</label><div>
          <textarea id="crux-composer" disabled rows="2" placeholder="人工插话（以后开放）" /><ElButton type="primary" disabled>发送</ElButton>
        </div></div>
      </div>
    </section>
  </section>
</template>

<script setup>
import { computed, nextTick, ref } from 'vue'
import { ElButton } from 'element-plus'
import { buildCruxOverview, buildCruxDialogue } from '../modules/roundtable-v2/runtime/cruxPageView.mjs'
const props = defineProps({
  v2: { type: Object, default: null }, meeting: { type: Object, default: null },
  modelCalls: { type: Array, default: () => [] }, modelNames: { type: Object, default: () => ({}) },
  callsLoading: Boolean, callsError: { type: String, default: '' }
})
defineEmits(['retry-calls'])
const overview = computed(() => buildCruxOverview(props.v2, props.meeting, { modelNames: props.modelNames }))
const dialogue = computed(() => buildCruxDialogue(props.v2, props.meeting, props.modelCalls, { modelNames: props.modelNames }))
const mode = ref('overview'), textMode = ref('raw'), channelKey = ref(''), mobileLane = ref('')
const collapsed = ref({}), openPrompts = ref({})
const selectedChannel = computed(() => dialogue.value?.channels.find(c => c.key === channelKey.value) || dialogue.value?.channels[0])
const mobileLaneKey = computed(() => mobileLane.value || overview.value?.lanes[0]?.key)
const gridColumns = computed(() => `100px ${overview.value?.lanes.map(l => collapsed.value[l.key] ? '80px' : 'minmax(240px, 1fr)').join(' ')}`)
const pools = computed(() => [{ name: '盲答合并', value: overview.value?.result.blind }, { name: '最终合并', value: overview.value?.result.final }].filter(p => p.value))
const baselines = computed(() => [
  { name: '历史分布基准', text: overview.value?.result.scores?.historyRpsText, brier: overview.value?.result.scores?.historyBrierText },
  { name: '随机游走基准', text: overview.value?.result.scores?.randomWalkRpsText, brier: overview.value?.result.scores?.randomWalkBrierText },
  { name: '均匀分布基准', text: overview.value?.result.scores?.uniformRpsText, brier: overview.value?.result.scores?.uniformBrierText }
])
const binColors = ['#8F2D1A', '#D98060', '#B9B8B0', '#6E9BD8', '#1D4FA0']
const seatColors = ['#2563C9', '#C2410C', '#0F766E', '#7C3AED', '#5B5B57']
const laneStyle = i => ({ '--seat-color': seatColors[i % seatColors.length] })
const laneClasses = lane => ({ 'mobile-hidden': lane.key !== mobileLaneKey.value, collapsed: collapsed.value[lane.key] })
const cell = (lane, stage) => lane.cells.find(c => c.stage === stage)
const laneName = key => overview.value?.lanes.find(l => l.key === key)?.name || '参与者未记录'
const endpointText = arrow => `${laneName(arrow.from)} → ${laneName(arrow.to)}`
const axisX = i => 100 + i * (800 / Math.max(1, overview.value.lanes.length - 1))
const laneX = key => axisX(Math.max(0, overview.value.lanes.findIndex(l => l.key === key)))
const arrowPath = (arrow, y) => `M${laneX(arrow.from)} ${y} H${laneX(arrow.to)}`
const arrowTip = (arrow, y) => {
  const x = laneX(arrow.to), back = x + (laneX(arrow.from) < x ? -8 : 8)
  return `M${back} ${y - 4} L${x} ${y} L${back} ${y + 4}`
}
function openCrux(key) { channelKey.value = key; mode.value = 'dialogue' }
// "部分承认 N" in an author's response cell opens the critique list filtered to those N critiques.
const connectionsOpen = ref(false), ledgerFocus = ref(null), connectionsEl = ref(null)
const visibleArrows = computed(() => ledgerFocus.value
  ? overview.value.arrows.filter(a => ledgerFocus.value.keys.includes(a.key)) : overview.value?.arrows || [])
async function focusLedger(lane, link) {
  ledgerFocus.value = { title: `${lane.name} 收到的${link.label}条意见`, keys: link.keys }
  connectionsOpen.value = true
  await nextTick()
  const el = Array.isArray(connectionsEl.value) ? connectionsEl.value[0] : connectionsEl.value
  el?.scrollIntoView?.({ behavior: 'smooth', block: 'start' })
}
</script>

<style scoped>
.crux-page { --paper: #f6f6f3; --line: #e2e1dc; --ink: #1c1c1a; --muted: #5b5b57; background: var(--paper); border: 1px solid var(--line); border-radius: 12px; color: var(--ink); padding: 20px; min-width: 0; font-size: 14px; line-height: 1.65; }
h2, h3, h4, p { margin: 0; } h2 { font-size: 20px; line-height: 1.45; } h3 { font-size: 16px; } h4 { font-size: 14px; }
.page-head, .conversation-head { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.muted, time, small { color: var(--muted); font-size: 12px; }.switch { display: flex; gap: 6px; }
.crux-page :deep(.el-button + .el-button) { margin-left: 0; }.guide { color: var(--muted); margin: 14px 0; }
.lane-scroll { overflow-x: auto; margin-top: 16px; padding-bottom: 8px; }.lane-grid { display: grid; gap: 12px; }
.stage-head, .lane-head { background: var(--paper); }.lane-head { display: flex; flex-wrap: wrap; gap: 4px; align-content: start; align-items: center; border-top: 3px solid var(--seat-color); padding: 10px 4px; min-width: 0; }
.lane-head .muted { width: 100%; }.lane-head :deep(.el-button) { white-space: normal; height: auto; min-height: 36px; flex: 1; color: var(--seat-color); padding: 3px; }
.lane-head :deep(.el-button > span) { overflow-wrap: anywhere; }.seat-dot { width: 24px; height: 24px; border-radius: 50%; background: var(--seat-color); color: white; text-align: center; flex-shrink: 0; }
.stage-label { font-size: 13px; padding: 14px 0; border-top: 1px solid var(--line); }.stage-cell { border: 1px solid var(--line); border-top: 2px solid var(--seat-color); border-radius: 8px; background: white; padding: 12px; min-width: 0; }
.stage-cell h4 { font-weight: 600; }.stage-cell.collapsed { padding: 12px 6px; text-align: center; }.prose { white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.8; }
.stage-cell .prose, .ledger-item p + p { margin-top: 10px; } summary { cursor: pointer; color: #2563c9; padding: 6px 0; } summary:focus-visible { outline: 2px solid #2563c9; outline-offset: 3px; }
.notice { color: #9a3412; background: #fdf0e7; border-radius: 6px; padding: 7px 10px; margin: 8px 0; overflow-wrap: anywhere; }.full-row { grid-column: 2 / -1; min-width: 0; }
.connections, .result-panel, .crux-card { background: white; border: 1px solid var(--line); border-radius: 10px; padding: 16px; }.review-map { width: 100%; min-width: 680px; display: block; margin: 12px 0; fill: #5b5b57; }
.review-map text { font-size: 10px; }.axis-line { fill: none; stroke: var(--line); stroke-dasharray: 3 4; }.arrow-line { fill: none; stroke: #5b5b57; stroke-width: 1.5; }.ledger-item { padding: 10px 0; border-top: 1px solid var(--line); }
.steps { margin: 10px 0 0; padding: 0; list-style: none; display: grid; gap: 10px; }.steps li { border-left: 3px solid var(--line); padding-left: 10px; }
.steps .prose { margin-top: 4px; }.step-head .muted { margin-left: 4px; }.cell-links { display: flex; flex-wrap: wrap; gap: 4px 10px; margin-top: 6px; }
.focus-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; background: #eaf1fc; color: #1d4fa0; border-radius: 6px; padding: 6px 10px; margin: 8px 0; }
.crux-connectors { display: grid; gap: 12px; }.crux-card { border-color: #b9cdee; background: #f5f8fd; }.crux-card h3, .crux-card p { margin-top: 8px; }
.connector { display: flex; align-items: center; gap: 12px; font-size: 12px; color: #1d4fa0; }.connector svg { flex: 1; min-width: 32px; height: 16px; fill: none; stroke: #5b5b57; stroke-width: 2; }.connector span { flex-shrink: 0; max-width: 40%; }
.pools { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 24px; }.distribution { display: flex; height: 18px; overflow: hidden; border-radius: 5px; margin: 12px 0; }
.bin-labels { display: grid; grid-template-columns: 1fr auto; gap: 2px 12px; margin: 0 0 10px; }.bin-labels dt { display: flex; align-items: center; gap: 7px; }.bin-labels dd { margin: 0; font-variant-numeric: tabular-nums; }.bin-labels i { width: 8px; height: 8px; border-radius: 2px; }
.source-checks, .result-panel > h3 { border-top: 1px solid var(--line); margin-top: 20px; padding-top: 14px; }.source-checks p { margin: 10px 0; }.score-scroll { overflow-x: auto; }
.scores { width: 100%; border-collapse: collapse; margin-top: 12px; font-variant-numeric: tabular-nums; font-size: 13px; }.scores caption { text-align: left; color: var(--muted); }.scores th, .scores td { text-align: left; border-bottom: 1px solid var(--line); padding: 8px; }.effect { margin: 12px 0; font-weight: 600; }
.dialogue-view { display: grid; grid-template-columns: 240px minmax(0, 1fr); gap: 20px; margin-top: 20px; }.channels { display: flex; flex-direction: column; gap: 6px; align-self: start; position: sticky; top: 16px; }
.channels :deep(.el-button) { justify-content: flex-start; height: auto; min-height: 44px; padding: 10px; text-align: left; white-space: normal; line-height: 1.6; background: transparent; }.channels :deep(.el-button > span) { overflow-wrap: anywhere; }.channels :deep(.selected) { background: #eaf1fc; color: #1d4fa0; border-color: #b9cdee; }
.conversation { min-width: 0; }.conversation-head { background: white; padding: 14px; border: 1px solid var(--line); border-radius: 8px; margin-bottom: 14px; }.messages { display: grid; gap: 16px; margin: 14px 0; }
.message { background: white; border: 1px solid var(--line); padding: 16px; border-radius: 4px 12px 12px 12px; min-width: 0; }.message header { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 10px; }.message time { margin-left: auto; }.stage-tag { background: #eaf1fc; color: #1d4fa0; padding: 1px 6px; border-radius: 4px; font-size: 12px; }
.prompt { border-left: 3px solid #b9cdee; background: var(--paper); padding: 12px; margin: 8px 0 16px; }.composer { padding: 14px; background: white; border: 1px solid var(--line); border-radius: 8px; color: var(--muted); }.composer > div { display: flex; align-items: center; gap: 12px; margin-top: 8px; }
.composer textarea { flex: 1; min-width: 0; resize: none; font: inherit; border: 1px solid var(--line); border-radius: 6px; padding: 10px; background: var(--paper); }.mobile-lanes { display: none; }
@media (max-width: 700px) {
  .crux-page { padding: 12px; }.page-head h2 { font-size: 18px; }.guide { font-size: 12px; }.mobile-lanes { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 12px; }
  .crux-page :deep(.el-button) { min-height: 44px; }.mobile-lanes :deep(.el-button) { max-width: 100%; white-space: normal; height: auto; }
  .lane-scroll { overflow: visible; }.lane-grid { grid-template-columns: minmax(0, 1fr) !important; gap: 8px; }.stage-head { display: none; }.mobile-hidden { display: none; }.stage-label { padding: 12px 0 2px; }.full-row { grid-column: 1; }
  .connections { overflow-x: auto; }.review-map { display: none; }.ledger-item { font-size: 13px; }.pools { grid-template-columns: 1fr; gap: 18px; }.result-panel, .crux-card { padding: 12px; }
  .dialogue-view { grid-template-columns: minmax(0, 1fr); gap: 12px; }.channels { position: static; flex-direction: row; overflow-x: auto; padding-bottom: 6px; }.channels > p { display: none; }.channels :deep(.el-button) { flex-shrink: 0; max-width: 220px; }
  .conversation-head { padding: 10px; }.message { padding: 12px; }.message time { width: 100%; margin: 0; }
}
</style>
