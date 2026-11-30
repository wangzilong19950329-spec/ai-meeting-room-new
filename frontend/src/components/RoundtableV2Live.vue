<template>
  <div class="lv2">
    <el-card shadow="never" class="lv2-card">
      <div class="lv2-bar">
        <el-tag :type="statusType">{{ live.status.state === 'paused' ? '已暂停' : live.status.label }}</el-tag>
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
          <details v-if="item.round != null" class="lv2-round" :open="item.inProgress">
            <summary>
              <strong>{{ item.actor }}</strong> · 第 {{ item.round }} 轮 · {{ item.questions }} 道
              <el-tag v-if="item.inProgress" size="small" type="warning" effect="plain">本轮尚未结束</el-tag>
            </summary>
            <LiveEvent v-for="(event, i) in item.events" :key="i" :event="event" />
          </details>
          <LiveEvent v-else :event="item.event" />
        </template>
      </el-card>

      <aside class="lv2-side">
        <el-card shadow="never" class="lv2-card">
          <details :open="!narrow" class="lv2-panel">
            <summary><h2>介入</h2><span class="lv2-muted">补充资料、追加取证、向议员提问</span></summary>
            <RoundtableV2Result v-if="view" :view="view" :parts="['intervention']" embedded
              :members="members" :intervene-loading="interveneLoading" :intervene-error="interveneError"
              :intervene-version="interveneVersion" @intervene="emit('intervene', $event)" />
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
  </div>
</template>

<script setup>
import { computed, defineComponent, h, onMounted, onUnmounted, ref } from 'vue'
import { ElTag } from 'element-plus'
import RoundtableV2Result from './RoundtableV2Result.vue'

const props = defineProps({
  live: { type: Object, required: true },
  view: { type: Object, default: null },
  members: { type: Array, default: () => [] },
  interveneLoading: { type: Boolean, default: false },
  interveneError: { type: String, default: '' },
  interveneVersion: { type: Number, default: 0 }
})
const emit = defineEmits(['intervene'])
const statusType = computed(() => ({ running: 'primary', paused: 'warning', cancelled: 'info', finished: 'success' }[props.live.status.state] || 'info'))
const flagType = level => ({ bad: 'danger', warn: 'warning', info: 'info' }[level] || 'info')
const flagLabel = level => ({ bad: '要核对', warn: '留意', info: '说明' }[level] || '说明')

const narrow = ref(false)
let media
const updateWidth = () => { narrow.value = media.matches }
onMounted(() => {
  media = window.matchMedia('(max-width: 900px)')
  updateWidth()
  media.addEventListener('change', updateWidth)
})
onUnmounted(() => media?.removeEventListener('change', updateWidth))

// Stable round keys keep a reader's expanded groups intact as polling appends records.
const stream = computed(() => {
  const items = []
  for (const [index, event] of props.live.events.entries()) {
    if (event.phase === 'research' && event.round != null
      && (['search', 'reuse', 'lead'].includes(event.kind) || event.researchActor)) {
      const actor = event.researchActor || event.actor
      const key = `research:${actor}:${event.round}`
      let group = items.at(-1)
      if (group?.key !== key) {
        group = { key, actor, round: event.round, inProgress: event.inProgress, events: [], questions: 0 }
        items.push(group)
      }
      group.events.push(event)
      group.inProgress ||= event.inProgress
      if (['search', 'reuse', 'lead'].includes(event.kind)) group.questions++
    } else {
      items.push({ key: `event:${event.phase}:${event.kind}:${event.actor}:${index}`, event })
    }
  }
  return items
})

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
        e.facts?.length ? h('div', { class: 'lv2-chips' }, e.facts.map(id => h('span', {
          class: ['lv2-chip', `tier-${props.live.tierOf(id)}`]
        }, id))) : null,
        e.detail ? h('details', { class: 'lv2-detail' }, [h('summary', '看理由'), h('div', { class: 'lv2-text' }, e.detail)]) : null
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
</style>
