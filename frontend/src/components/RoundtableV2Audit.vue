<template>
  <div v-if="materials || rawReplies" class="rv2-audit">
    <template v-if="materials">
      <el-button link type="primary" :loading="loading" @click="loadMaterials">{{ materials.label }}</el-button>
      <div v-if="error" class="rv2-audit-error" role="alert">{{ error }}</div>
      <div v-if="materials.emptyText" class="rv2-audit-muted">{{ materials.emptyText }}</div>
      <div v-if="materials.record?.recorded" class="rv2-audit-materials">
        <div>{{ materials.record.summary?.factCount ?? 0 }} 条事实</div>
        <div>作答之后由用户加入：{{ materials.record.summary?.addedAfterAnswerIds?.join('、') || '无' }}</div>
        <div>交锋：{{ materials.record.summary?.crossExams?.length || 0 }} 项</div>
        <div v-for="(exam, i) in materials.record.summary?.crossExams || []" :key="i" class="rv2-audit-item">
          <strong>{{ exam.questionId }} {{ exam.title }}</strong>
          <div v-if="exam.failed">质询没能完成</div>
          <template v-else>
            <div>质询：{{ exam.question }}</div>
            <div>回应：{{ exam.reply || '未回应' }}</div>
          </template>
        </div>
        <div>红队：{{ materials.record.summary?.redTeam ? '已包含' : '未包含' }}</div>
        <div v-if="materials.record.summary?.redTeam" class="rv2-audit-item">
          <strong>{{ materials.record.summary.redTeam.title }}</strong>
          <div>{{ materials.record.summary.redTeam.argument }}</div>
        </div>
        <div>用户提问与回应：{{ materials.record.summary?.userNotesIncluded ? '已包含' : '未包含' }}</div>
        <details>
          <summary>完整提示词</summary>
          <div class="rv2-audit-muted">系统文本</div>
          <pre>{{ materials.record.system }}</pre>
          <div class="rv2-audit-muted">提示词</div>
          <pre>{{ materials.record.prompt }}</pre>
        </details>
      </div>
    </template>
    <details v-if="rawReplies">
      <summary>{{ rawReplies.label }}</summary>
      <div v-if="rawReplies.reason">未采纳原因：{{ rawReplies.reason }}</div>
      <div v-if="rawReplies.rewriteReason">要求重写的原因：{{ rawReplies.rewriteReason }}</div>
      <template v-if="typeof rawReplies.first === 'string'">
        <div class="rv2-audit-muted">首次回复</div>
        <pre>{{ rawReplies.first }}</pre>
      </template>
      <template v-if="typeof rawReplies.rewrite === 'string'">
        <div class="rv2-audit-muted">重写回复</div>
        <pre>{{ rawReplies.rewrite }}</pre>
      </template>
    </details>
  </div>
</template>

<script setup>
import { ref, shallowRef, triggerRef, watch } from 'vue'
import { ElButton } from 'element-plus'

const props = defineProps({
  materials: { type: Object, default: null },
  rawReplies: { type: Object, default: null }
})
const materials = shallowRef(props.materials)
const loading = ref(false)
const error = ref('')
// Polling rebuilds the view; keep an opened snapshot until the member or round changes.
watch(() => props.materials?.key, () => {
  materials.value = props.materials
  loading.value = false
  error.value = ''
})
async function loadMaterials() {
  const entry = materials.value
  if (!entry || loading.value) return
  loading.value = true
  error.value = ''
  try {
    await entry.load()
  } catch {
    if (materials.value === entry) error.value = '材料加载失败，请点击“看到的材料”重试'
  } finally {
    if (materials.value === entry) {
      loading.value = false
      triggerRef(materials)
    }
  }
}
</script>

<style scoped>
.rv2-audit { margin-top: 8px; font-size: 13px; line-height: 1.75; overflow-wrap: anywhere; }
.rv2-audit-materials { margin-top: 6px; padding: 10px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; }
.rv2-audit-item { margin: 4px 0 8px; padding-left: 10px; border-left: 2px solid var(--el-border-color-lighter); white-space: pre-wrap; }
.rv2-audit-muted { color: var(--el-text-color-secondary); }
.rv2-audit-error { color: var(--el-color-danger); }
.rv2-audit details { margin-top: 6px; }
.rv2-audit summary { cursor: pointer; color: var(--el-color-primary); }
.rv2-audit pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 420px; overflow-y: auto; padding: 10px; border-radius: 6px; background: var(--el-fill-color-light); font: inherit; }
</style>
