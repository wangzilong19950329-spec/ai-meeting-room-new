<template>
  <div class="lv2">
    <el-card shadow="never" class="lv2-card">
      <div class="lv2-bar">
        <el-tag :type="statusType">{{ live.status.label }}</el-tag>
        <span class="lv2-current">当前：{{ live.current }}</span>
      </div>
      <div v-if="live.status.state === 'paused'" class="lv2-pause" role="status">
        {{ live.status.reason || '手动暂停，没有记录原因' }}
      </div>
    </el-card>

    <div class="lv2-layout">
      <el-card shadow="never" class="lv2-card lv2-stream">
        <template #header><h2>讨论实况</h2></template>
        <div v-if="!live.events.length" class="lv2-empty">{{ live.status.state === 'created' ? '会议尚未开始。' : '还没有已保存的讨论记录。' }}</div>
        <template v-for="item in stream" :key="item.key">
          <details v-if="item.base" class="lv2-round" :open="item.open">
            <summary><strong>共享底稿</strong> · {{ item.count }} 条</summary>
            <LiveEvent v-for="(event, i) in item.events" :key="i" :event="event" />
          </details>
          <details v-else-if="item.round != null" class="lv2-round" :open="item.open">
            <summary>
              <strong>{{ item.actor }}</strong> · 第 {{ item.round }} 轮 · {{ item.questions }} 道
              <el-tag v-if="item.inProgress" size="small" type="warning" effect="plain">本轮尚未结束</el-tag>
            </summary>
            <LiveEvent v-for="(event, i) in item.events" :key="i" :event="event" />
          </details>
          <LiveEvent v-else :event="item.event" />
          <div v-if="item.event?.kind === 'gate' && live.cardGate?.pending" class="lv2-gate">
            <div v-if="!cardDraft" class="lv2-gate-actions">
              <el-button type="primary" :loading="cardGateLoading" @click="emit('confirm-card', {})">确认，开始取证</el-button>
              <el-button :disabled="cardGateLoading" @click="editCard">修改问题卡</el-button>
            </div>
            <el-form v-else class="lv2-card-editor" label-position="top" :disabled="cardGateLoading" @submit.prevent="confirmDraft">
              <h2>修改问题卡</h2>
              <p class="lv2-muted">子问题和选项各保留 2–4 个，取证题最多 8 道。</p>
              <div v-for="(question, index) in cardDraft.subQuestions" :key="question.id" class="lv2-edit-question">
                <el-form-item :label="`子问题 ${question.id}`">
                  <el-input v-model="question.title" :value="question.title" :aria-label="`子问题 ${question.id} 标题`" />
                </el-form-item>
                <div v-for="(option, optionIndex) in question.options" :key="option.id" class="lv2-edit-row">
                  <span>{{ option.id }}</span>
                  <el-input v-model="option.label" :value="option.label" :aria-label="`子问题 ${question.id} 选项 ${option.id}`" />
                  <el-button :disabled="question.options.length <= 2" @click="question.options.splice(optionIndex, 1)">删除选项</el-button>
                </div>
                <div class="lv2-gate-actions">
                  <el-button :disabled="question.options.length >= 4" @click="addCardOption(question)">添加选项</el-button>
                  <el-button type="danger" plain :disabled="cardDraft.subQuestions.length <= 2" @click="cardDraft.subQuestions.splice(index, 1)">删除子问题</el-button>
                </div>
              </div>
              <el-button :disabled="cardDraft.subQuestions.length >= 4" @click="addCardQuestion">添加子问题</el-button>
              <h3>取证题</h3>
              <div v-for="(_, index) in cardDraft.evidenceQuestions" :key="index" class="lv2-edit-row">
                <template v-if="typeof cardDraft.evidenceQuestions[index] === 'object'">
                  <div>
                    <el-input v-model="cardDraft.evidenceQuestions[index].question" :value="cardDraft.evidenceQuestions[index].question" type="textarea" :rows="2" :aria-label="`取证题 ${index + 1}`" />
                    <el-form-item v-for="(label, field) in caliberLabels" :key="field" :label="label">
                      <el-input v-model="cardDraft.evidenceQuestions[index].caliber[field]" :aria-label="`取证题 ${index + 1} ${label}`" />
                    </el-form-item>
                    <el-checkbox v-model="cardDraft.evidenceQuestions[index].caliber.sameSeries">变化两端使用同一序列或工具</el-checkbox>
                  </div>
                </template>
                <el-input v-else v-model="cardDraft.evidenceQuestions[index]" :value="cardDraft.evidenceQuestions[index]" type="textarea" :rows="2" :aria-label="`取证题 ${index + 1}`" />
                <el-button @click="cardDraft.evidenceQuestions.splice(index, 1)">删除取证题</el-button>
              </div>
              <el-button :disabled="cardDraft.evidenceQuestions.length >= 8" @click="cardDraft.evidenceQuestions.push('')">添加取证题</el-button>
              <div class="lv2-gate-actions">
                <el-button type="primary" :loading="cardGateLoading" @click="confirmDraft">保存并确认</el-button>
                <el-button @click="cardDraft = null">取消修改</el-button>
              </div>
            </el-form>
            <p v-if="cardGateError" class="lv2-gate-error" role="alert">{{ cardGateError }}</p>
          </div>
        </template>
      </el-card>

      <aside class="lv2-side">
        <el-card shadow="never" class="lv2-card">
          <details ref="interventionPanel" :open="!narrow" class="lv2-panel">
            <summary><h2>介入</h2><span class="lv2-muted">补充资料、追加取证、向议员提问、质疑</span></summary>
            <RoundtableV2Result v-if="view" :view="view" :parts="['intervention']" embedded
              :members="members" :intervene-loading="interveneLoading" :intervene-error="interveneError"
              :intervene-version="interveneVersion" :challenge-target="challengeTarget" @intervene="emit('intervene', $event)" />
            <p v-else class="lv2-muted">问题卡生成后可提交介入。</p>
          </details>
        </el-card>
        <el-card shadow="never" class="lv2-card">
          <details :open="!narrow" class="lv2-panel">
            <summary><h2>程序提醒 · {{ live.flags.length }}</h2></summary>
            <div v-if="!live.flags.length" class="lv2-muted lv2-empty">目前没有需要核对的提示。</div>
            <div v-for="(flag, i) in live.flags" :key="i" class="lv2-flag" :class="flag.level">
              <el-tag size="small" :type="flagType(flag.level)">{{ flagLabel(flag.level) }}</el-tag>
              <p>{{ flag.text }}</p>
            </div>
          </details>
        </el-card>
      </aside>
    </div>

    <div v-if="pop" class="lv2-pop" :style="pop.style" @click.stop>
      <template v-if="!pop.fact.missing">
        <div class="lv2-meta">
          <span class="lv2-chip" :class="`tier-${pop.fact.tier}`">{{ pop.fact.id }}</span>
          <el-tag size="small" :type="pop.fact.tier === 'F' ? 'success' : pop.fact.tier === 'L' ? 'warning' : 'info'">{{ pop.fact.tierName }}</el-tag>
          <el-tag v-if="pop.fact.check" size="small" :type="flagType(pop.fact.check.tone)">{{ pop.fact.check.label }}</el-tag>
        </div>
        <div>{{ pop.fact.text }}</div>
        <div v-if="pop.fact.checkNote" class="lv2-muted">{{ pop.fact.checkNote }}</div>
        <div v-if="pop.fact.challengeReason" class="lv2-muted">你的质疑：{{ pop.fact.challengeReason }}</div>
        <div class="lv2-muted">
          <template v-if="pop.fact.period">口径 {{ pop.fact.period }}<br></template>
          <template v-if="pop.fact.source">来源 <a :href="pop.fact.source" target="_blank" rel="noopener noreferrer">{{ pop.fact.host }}</a></template>
        </div>
        <el-button v-if="pop.fact.challenge" link type="primary" @click="selectChallenge(pop.fact.challenge)">质疑这条事实</el-button>
      </template>
      <div v-else>{{ pop.fact.id }}：这条事实不在本场的底稿里。</div>
    </div>
  </div>
</template>

<script setup>
import { computed, defineComponent, h, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElButton, ElTag } from 'element-plus'
import RoundtableV2Result from './RoundtableV2Result.vue'
import RoundtableV2Audit from './RoundtableV2Audit.vue'
import { groupLiveStream } from '@/modules/roundtable-v2/runtime/liveView.mjs'

const props = defineProps({
  live: { type: Object, required: true },
  view: { type: Object, default: null },
  members: { type: Array, default: () => [] },
  interveneLoading: { type: Boolean, default: false },
  interveneError: { type: String, default: '' },
  interveneVersion: { type: Number, default: 0 },
  cardGateLoading: { type: Boolean, default: false },
  cardGateError: { type: String, default: '' }
})
const emit = defineEmits(['intervene', 'confirm-card'])
const cardDraft = ref(null)
const caliberLabels = { metric: '指标定义', unit: '单位', currency: '币种', scope: '实体或分部', period: '日期或期间', series: '序列', instrument: '工具' }
const copyCard = card => JSON.parse(JSON.stringify(card))
function editCard() {
  cardDraft.value = copyCard(props.live.cardGate.card)
  cardDraft.value.evidenceQuestions ||= []
  for (const question of cardDraft.value.evidenceQuestions) {
    if (question && typeof question === 'object') question.caliber ||= {}
  }
}
function confirmDraft() {
  if (!props.cardGateLoading && cardDraft.value) emit('confirm-card', { card: copyCard(cardDraft.value) })
}
function addCardQuestion() {
  const used = new Set([...props.live.cardGate.card.subQuestions, ...cardDraft.value.subQuestions].map(q => q.id))
  let next = 1
  while (used.has(`Q${next}`)) next++
  cardDraft.value.subQuestions.push({ id: `Q${next}`, title: '', options: [{ id: 'A', label: '' }, { id: 'B', label: '' }] })
}
function addCardOption(question) {
  const original = props.live.cardGate.card.subQuestions.find(q => q.id === question.id)
  const used = new Set([...(original?.options || []), ...question.options].map(o => o.id))
  const id = [...'ABCDEFGHIJKLMNOPQRSTUVWXYZ'].find(value => !used.has(value))
  question.options.push({ id, label: '' })
}
watch(() => props.live.cardGate?.pending, pending => { if (!pending) cardDraft.value = null })
const statusType = computed(() => ({ running: 'primary', paused: 'warning', cancelled: 'info', finished: 'success' }[props.live.status.state] || 'info'))
const flagType = level => ({ ok: 'success', bad: 'danger', warn: 'warning', info: 'info' }[level] || 'info')
const flagLabel = level => ({ bad: '要核对', warn: '留意', info: '说明' }[level] || '说明')
const challengeTarget = ref(null)
const interventionPanel = ref(null)
async function selectChallenge(target) {
  challengeTarget.value = { ...target }
  closePop()
  await nextTick()
  if (interventionPanel.value) {
    interventionPanel.value.open = true
    interventionPanel.value.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
    interventionPanel.value.querySelector('textarea')?.focus({ preventScroll: true })
  }
}

const pop = ref(null)
function openFact(event, id) {
  event.stopPropagation()
  const rect = event.currentTarget.getBoundingClientRect()
  const width = Math.min(380, window.innerWidth - 32)
  const left = Math.min(Math.max(8, rect.left), window.innerWidth - width - 8)
  const below = rect.bottom + 280 < window.innerHeight
  pop.value = { fact: props.live.fact(id), style: { left: `${left}px`, width: `${width}px`,
    ...(below ? { top: `${rect.bottom + 6}px` } : { bottom: `${window.innerHeight - rect.top + 6}px` }) } }
}
const closePop = () => { pop.value = null }
const onKey = event => { if (event.key === 'Escape') closePop() }
watch(() => props.live, live => {
  if (pop.value) pop.value.fact = live.fact(pop.value.fact.id)
})

const narrow = ref(false)
let media
const updateWidth = () => { narrow.value = media.matches }
onMounted(() => {
  media = window.matchMedia('(max-width: 900px)')
  updateWidth()
  media.addEventListener('change', updateWidth)
  document.addEventListener('click', closePop)
  document.addEventListener('keydown', onKey)
})
onUnmounted(() => {
  media?.removeEventListener('change', updateWidth)
  document.removeEventListener('click', closePop)
  document.removeEventListener('keydown', onKey)
})

// Stable group keys keep a reader's expanded groups intact as polling appends records.
const stream = computed(() => groupLiveStream(props.live.events))

const LiveEvent = defineComponent({
  props: { event: { type: Object, required: true } },
  setup(p) {
    return () => {
      const e = p.event
      const type = e.kind === 'fail' || e.kind === 'red' ? 'danger'
        : ['pause', 'progress', 'lead'].includes(e.kind) ? 'warning' : 'info'
      return h('article', { class: ['lv2-event', `lv2-${e.kind}`] }, [
        h('div', { class: 'lv2-meta' }, [h('strong', e.actor),
          h(ElTag, { size: 'small', type, effect: 'plain' }, () => e.tag),
          e.model ? h('span', { class: 'lv2-muted' }, e.model) : null]),
        h('div', { class: 'lv2-text' }, e.text),
        h(RoundtableV2Audit, { materials: e.materials, rawReplies: e.rawReplies }),
        e.facts?.length ? h('div', { class: 'lv2-chips' }, e.facts.map(id => h('button', {
          type: 'button', class: ['lv2-chip', `tier-${props.live.tierOf(id)}`], 'aria-label': `查看事实 ${id}`,
          onClick: event => openFact(event, id)
        }, id))) : null,
        e.detail ? h('details', { class: 'lv2-detail' }, [h('summary', '看理由'), h('div', { class: 'lv2-text' }, e.detail)]) : null,
        e.challenge ? h('div', { class: 'lv2-challenge-actions' }, (e.challenges || [e.challenge]).map(target =>
          h(ElButton, { link: true, type: 'primary', onClick: () => selectChallenge(target) },
            () => `质疑这条${e.challenges?.length > 1 ? ` · ${target.target.questionId}` : ''}`))) : null
      ])
    }
  }
})
</script>

<style>
/* The local event renderer shares these prefixed styles with the template. */
.lv2 { display: flex; flex-direction: column; gap: 14px; margin-bottom: 16px; min-width: 0; max-width: 100%; overflow-wrap: anywhere; }
.lv2 h2 { display: inline; margin: 0; font-size: 15px; font-weight: 600; }
.lv2-card { border-radius: 12px; min-width: 0; }
.lv2 .el-card__body { min-width: 0; }
.lv2-bar, .lv2-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; }
.lv2-current { flex: 1 1 180px; min-width: 0; font-size: 14px; }
.lv2-pause { margin-top: 12px; padding: 12px; border-radius: 8px; background: var(--el-color-warning-light-9); color: var(--el-color-warning-dark-2); white-space: pre-wrap; font-size: 13px; }
.lv2-layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(280px, 340px); grid-template-areas: 'stream side'; gap: 14px; align-items: start; }
.lv2-stream { grid-area: stream; }
.lv2-side { grid-area: side; display: flex; flex-direction: column; gap: 14px; position: sticky; top: 16px; min-width: 0; max-height: calc(100dvh - 32px); overflow-y: auto; }
.lv2-panel > summary { cursor: pointer; line-height: 1.8; }
.lv2-panel > summary .lv2-muted { display: block; }
.lv2-panel > summary { margin-bottom: 10px; }
.lv2-panel:not([open]) > summary { margin-bottom: 0; }
.lv2-muted { color: var(--el-text-color-secondary); font-size: 12px; }
.lv2-empty { padding: 12px 0; color: var(--el-text-color-secondary); font-size: 13px; }
.lv2-event { padding: 12px 0 12px 12px; border-left: 2px solid var(--el-border-color-lighter); font-size: 13px; }
.lv2-event + .lv2-event { border-top: 1px solid var(--el-border-color-extra-light); }
.lv2-meta { margin-bottom: 6px; }
.lv2-meta > * { max-width: 100%; }
.lv2-meta .el-tag { height: auto; min-height: 20px; white-space: normal; }
.lv2-text { white-space: pre-wrap; line-height: 1.75; overflow-wrap: anywhere; }
.lv2-chips { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 6px; }
.lv2-chip { padding: 0 5px; border-radius: 4px; font-size: 11px; line-height: 18px; background: var(--el-fill-color-light); color: var(--el-text-color-secondary); }
button.lv2-chip { border: 1px solid transparent; cursor: pointer; font-family: inherit; }
button.lv2-chip:hover { border-color: var(--el-color-primary); }
.lv2-challenge-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 6px; }
.lv2-gate { padding: 12px; border-radius: 0 8px 8px 0; background: var(--el-color-warning-light-9); }
.lv2-gate-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.lv2-gate-actions .el-button + .el-button { margin-left: 0; }
.lv2-gate-error { color: var(--el-color-danger); font-size: 13px; white-space: pre-wrap; }
.lv2-edit-question { margin: 12px 0; padding: 12px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; background: var(--el-bg-color); }
.lv2-edit-row { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.lv2-edit-row .el-input, .lv2-edit-row .el-textarea { flex: 1; min-width: 0; }
.lv2-card-editor h3 { font-size: 14px; margin: 18px 0 10px; }
.lv2-pop { position: fixed; z-index: 3000; max-height: calc(100dvh - 32px); overflow-y: auto; background: var(--el-bg-color-overlay); border: 1px solid var(--el-border-color-lighter); border-radius: 10px; box-shadow: var(--el-box-shadow-light); padding: 12px 14px; font-size: 13px; display: flex; flex-direction: column; gap: 6px; overflow-wrap: anywhere; }
.lv2-chip.tier-F { background: var(--el-color-success-light-9); color: var(--el-color-success-dark-2); }
.lv2-chip.tier-L { background: var(--el-color-warning-light-9); color: var(--el-color-warning-dark-2); }
.lv2-detail { margin-top: 6px; }
.lv2-detail > summary { cursor: pointer; color: var(--el-color-primary); }
.lv2-round { margin: 10px 0; padding: 10px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; }
.lv2-round > summary { cursor: pointer; font-size: 13px; line-height: 1.8; }
.lv2-round > .lv2-event:first-of-type { margin-top: 8px; }
.lv2-progress, .lv2-pause.lv2-event { border-left-color: var(--el-color-warning); background: var(--el-color-warning-light-9); padding-right: 12px; border-radius: 0 8px 8px 0; }
.lv2-flag { padding: 10px 0; font-size: 13px; border-bottom: 1px solid var(--el-border-color-lighter); }
.lv2-flag p { margin: 6px 0 0; line-height: 1.7; }
.lv2-side .v2-intervene { margin: 0; padding: 0; border: 0; }
.lv2-side .v2-intervene-target { max-width: 100%; }
.lv2-side .el-radio-group { display: flex; flex-wrap: wrap; gap: 4px 0; }
.lv2-side .v2-section { padding-bottom: 0; }
@media (max-width: 900px) {
  .lv2-layout { grid-template-columns: minmax(0, 1fr); grid-template-areas: 'side' 'stream'; }
  .lv2-side { position: static; max-height: none; overflow: visible; }
}
@media (max-width: 480px) {
  .lv2 .el-card__body, .lv2 .el-card__header { padding: 14px; }
  .lv2 .v2-embedded .el-card__body { padding: 0; }
  .lv2-round { padding: 8px; }
}
@media (max-width: 600px) {
  .lv2-pop { left: 0 !important; right: 0; top: auto !important; bottom: 0 !important; width: 100% !important; box-sizing: border-box; border-radius: 14px 14px 0 0; padding-bottom: calc(14px + env(safe-area-inset-bottom, 0px)); }
}
</style>
