<template>
  <div class="rv2">
    <el-card shadow="never" class="rv2-card">
      <div class="rv2-meta">
        <span>截至 {{ report.header.asOf }} · 展望 {{ report.header.horizon }}<template v-if="report.header.symbol"> · {{ report.header.symbol }}</template></span>
        <el-tag v-if="report.header.loops" size="small" effect="plain">交锋 {{ report.header.loops }} 轮</el-tag>
        <el-tag v-if="report.header.skippedCount" size="small" type="danger" effect="plain">{{ report.header.skippedCount }} 人作答无效</el-tag>
        <el-tag v-if="report.header.review" size="small" type="info" effect="plain">复议：上一版截至 {{ report.header.review.parentAsOf }}</el-tag>
      </div>
      <div class="rv2-members">
        <div v-for="m in report.header.members" :key="m.name" class="rv2-member" :class="{ down: m.down }">
          <strong>{{ m.name }}</strong><span class="rv2-muted">{{ m.model }}</span>
          <el-tag v-if="m.down" size="small" type="danger">{{ m.downReason || '作答无效' }}</el-tag>
        </div>
      </div>
    </el-card>

    <div class="rv2-glance">
      <el-card shadow="never" class="rv2-card">
        <div class="rv2-h">结果题</div>
        <template v-if="report.outcome">
          <div class="rv2-muted rv2-caption">
            {{ report.outcome.title }}<template v-if="report.outcome.baseClose != null">。起点收盘 {{ report.outcome.baseClose }}</template>，{{ report.outcome.horizonTradingDays }} 个交易日后按实际涨跌落档计分。
          </div>
          <div class="rv2-bar" role="img" aria-label="合议概率">
            <span v-for="(o, i) in report.outcome.pooled" :key="o.id" :style="{ width: o.mean * 100 + '%', background: BIN_COLORS[i] }">{{ o.mean >= 0.12 ? pct(o.mean) : '' }}</span>
          </div>
          <div class="rv2-bins">
            <template v-for="(o, i) in report.outcome.pooled" :key="o.id">
              <span><i class="rv2-sw" :style="{ background: BIN_COLORS[i] }"></i>{{ o.label }}</span>
              <strong>{{ pct(o.mean) }}</strong>
              <span class="rv2-muted">各人 {{ pct(o.min) }}–{{ pct(o.max) }}</span>
            </template>
          </div>
          <div class="rv2-member-bars">
            <div v-for="m in report.outcome.members" :key="m.name" class="rv2-mb">
              <span class="rv2-muted">{{ shortLabel(m.name) }}</span>
              <div class="rv2-bar thin"><span v-for="(p, i) in m.probabilities" :key="i" :style="{ width: p * 100 + '%', background: BIN_COLORS[i] }"></span></div>
            </div>
          </div>
          <div class="rv2-muted rv2-caption">{{ judgementText }}</div>
        </template>
        <div v-else class="rv2-empty">这场会议没有结果题，所以没有能到期计分的概率。</div>
      </el-card>

      <el-card shadow="never" class="rv2-card">
        <div class="rv2-h">结论一览</div>
        <div class="rv2-counts">
          <div class="rv2-count"><b>{{ report.counts.conclusions }}</b><span>条结论</span></div>
          <div class="rv2-count dispute"><b>{{ report.counts.disputes }}</b><span>条分歧</span></div>
          <div class="rv2-count"><b>{{ report.counts.changes }}</b><span>处改判</span></div>
          <div class="rv2-count"><b>{{ report.counts.gaps }}</b><span>个证据缺口</span></div>
        </div>
        <div class="rv2-verdicts">
          <div v-for="v in report.verdicts" :key="v.qid" class="rv2-verdict" :class="{ dispute: v.dispute }">
            <span class="rv2-qid">{{ v.qid }}</span><span class="rv2-muted">{{ v.title }}</span>
            <span class="rv2-answer">{{ v.answer }}<span v-if="!v.dispute" class="rv2-muted rv2-plain"> {{ v.support }}/{{ v.total }} 人<template v-if="v.afterDispute"> · 交锋后形成</template></span></span>
          </div>
        </div>
        <el-button link type="primary" class="rv2-flag-link" @click="tab = 'evolution'">
          程序标出 {{ report.counts.flags }} 处需要你核对的地方，看结论怎么一步步形成
        </el-button>
      </el-card>
    </div>

    <el-card shadow="never" class="rv2-card">
      <el-tabs v-model="tab">
        <el-tab-pane label="结论与分歧" name="conclusions">
          <div class="rv2-panel">
            <template v-if="report.disputes.length">
              <div class="rv2-h">分歧</div>
              <article v-for="d in report.disputes" :key="d.qid" class="rv2-q dispute">
                <div class="rv2-qhead">
                  <span><span class="rv2-qid">{{ d.qid }}</span><strong>{{ d.title }}</strong></span>
                  <span><el-tag size="small" type="warning">{{ d.typeLabel }}</el-tag> <el-tag size="small" type="info" effect="plain">{{ d.statusLabel }}</el-tag></span>
                </div>
                <div class="rv2-crux">{{ d.crux ? `关键分歧点：${d.crux}` : '这条分歧没有分类，看不出要什么证据才能裁决。' }}</div>
                <div class="rv2-positions">
                  <div v-for="p in d.positions" :key="p.label" class="rv2-position">
                    <strong>{{ p.label }} · {{ p.members.length }} 人</strong>
                    <div class="rv2-muted">{{ p.members.map(m => m.name).join('、') }}</div>
                    <details><summary>理由</summary>
                      <div v-for="m in p.members" :key="m.name" class="rv2-who">
                        <strong>{{ m.name }}</strong>
                        <ul class="rv2-reasons"><li v-for="(r, i) in m.reasons" :key="i"><span v-if="r.rebut" class="rv2-rebut">反驳</span>{{ r.text }} <Chips :ids="r.factIds" /></li></ul>
                        <div v-if="m.falsifier" class="rv2-muted">什么情况会推翻：{{ m.falsifier }}</div>
                      </div>
                    </details>
                  </div>
                </div>
              </article>
            </template>
            <div class="rv2-h">结论</div>
            <div v-if="!report.conclusions.length" class="rv2-empty">没有达到共识门槛的结论。</div>
            <article v-for="c in report.conclusions" :key="c.qid" class="rv2-q">
              <div class="rv2-qhead">
                <span><span class="rv2-qid">{{ c.qid }}</span><strong>{{ c.title }}</strong></span>
                <span>
                  <el-tag size="small" type="success">{{ c.support }}/{{ c.total }} 人</el-tag>
                  <el-tag v-if="c.afterDispute" size="small" effect="plain">交锋后形成</el-tag>
                  <el-tag v-if="c.changed" size="small" type="warning" effect="plain">有人改判</el-tag>
                  <el-tag v-if="c.userInfluenced" size="small" type="info" effect="plain">受你补充的资料影响</el-tag>
                </span>
              </div>
              <div class="rv2-big">{{ c.answer }}</div>
              <details><summary>看 {{ c.members.length }} 位议员的理由和推翻条件</summary>
                <div v-for="m in c.members" :key="m.name" class="rv2-who">
                  <strong>{{ m.name }}</strong>
                  <ul class="rv2-reasons"><li v-for="(r, i) in m.reasons" :key="i"><span v-if="r.rebut" class="rv2-rebut">反驳</span>{{ r.text }} <Chips :ids="r.factIds" /></li></ul>
                  <div v-if="m.falsifier" class="rv2-muted">什么情况会推翻：{{ m.falsifier }}</div>
                </div>
              </details>
            </article>
            <div class="rv2-h">谁改了判断</div>
            <div v-if="!report.changes.length" class="rv2-muted">没有人改判。</div>
            <div v-for="(c, i) in report.changes" :key="i" class="rv2-change">
              <strong>{{ c.memberName }}</strong>　{{ c.what }}
              <div class="rv2-muted">{{ c.reason ? `理由：${c.reason}` : c.unexplained ? '未说明理由' : '' }}</div>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`结论演化`" name="evolution">
          <div class="rv2-panel">
            <div class="rv2-h">需要你核对的地方 · {{ report.flags.length }} 处</div>
            <div class="rv2-muted">程序按规则标出来的提示，不是结论。比如“改判都靠向同一个人”不等于从众，要看他的理由。</div>
            <Flags :flags="report.flags" />
            <div class="rv2-h">结论怎么一步步变成现在这样</div>
            <div class="rv2-muted">每格写的是选这个选项的人；红底是有分歧。中间一列是两个阶段之间发生的事。</div>
            <div class="rv2-scroll">
              <table class="rv2-evo">
                <thead><tr><th>子问题</th><template v-for="(s, i) in report.evolution.stages" :key="s"><th v-if="i">之间发生了什么</th><th>{{ s }}</th></template></tr></thead>
                <tbody>
                  <tr v-for="row in report.evolution.rows" :key="row.qid">
                    <td class="q"><strong>{{ row.outcome ? '结果题' : row.qid }}</strong> {{ row.title }}<div v-if="row.path" class="rv2-path">{{ row.path }}</div></td>
                    <template v-for="(cell, i) in row.cells" :key="i">
                      <td v-if="i" class="ev"><div v-for="e in row.events[i - 1]" :key="e">{{ e }}</div></td>
                      <td v-if="row.outcome" class="st">
                        <template v-if="cell.mean">
                          <div class="rv2-bar thin"><span v-for="(p, k) in cell.mean" :key="k" :style="{ width: p * 100 + '%', background: BIN_COLORS[k] }"></span></div>
                          <div class="rv2-muted">{{ cell.mean.map((p, k) => `${String.fromCharCode(65 + k)} ${Math.round(p * 100)}%`).join(' ') }}</div>
                        </template>
                        <span v-else class="rv2-muted">—</span>
                      </td>
                      <td v-else class="st" :class="{ split: cell.split }">
                        <div v-for="g in cell.groups" :key="g.label"><strong>{{ g.label }}</strong> <span class="rv2-muted">{{ g.names.join('·') }}</span></div>
                        <span v-if="!cell.groups.length" class="rv2-muted">—</span>
                      </td>
                    </template>
                  </tr>
                </tbody>
              </table>
            </div>
            <div class="rv2-h">这份记录还缺什么</div>
            <ul class="rv2-reasons">
              <li>议员轨迹中的“看到的材料”可查看再估时保存的材料，旧会议可能没有记录。</li>
              <li>作答无效时，已保存的模型文字可在议员轨迹的“原始回复”中核对；没有记录的回复无法还原。</li>
              <li>改判理由是自由文本，没有指明是交锋里哪句话或哪条新事实让他改的，“改得有没有依据”只能人工读。</li>
            </ul>
          </div>
        </el-tab-pane>

        <el-tab-pane label="议员轨迹" name="members">
          <div class="rv2-panel">
            <div class="rv2-pick">
              <el-button v-for="m in memberNames" :key="m" size="small" round :type="m === memberSel ? 'primary' : ''" :plain="m === memberSel" @click="memberSel = m">{{ m }}</el-button>
            </div>
            <template v-if="memberFlags.length">
              <div class="rv2-h">这位议员需要核对的地方 · {{ memberFlags.length }} 处</div>
              <Flags :flags="memberFlags" />
            </template>
            <div class="rv2-track">
              <div v-for="(item, i) in currentTrack" :key="i" class="rv2-stage">
                <div class="rv2-mark" :class="item.kind"></div>
                <div class="rv2-stage-body">
                  <strong>{{ item.title }}</strong>
                  <div v-if="item.line" class="rv2-muted">{{ item.line }}</div>
                  <RoundtableV2Audit :materials="item.materials" :raw-replies="item.rawReplies" />
                  <details v-if="item.questions"><summary>问题清单</summary>
                    <ul class="rv2-reasons"><li v-for="(q, k) in item.questions" :key="k">{{ q.text }} <Chips :ids="q.facts" /></li></ul>
                  </details>
                  <Exam v-for="(e, k) in item.exams || []" :key="k" :exam="e" />
                  <div v-if="item.text" class="rv2-exam">{{ item.text }}</div>
                  <div v-for="c in item.checks || []" :key="c.factId" class="rv2-check"><Chips :ids="[c.factId]" /> <el-tag size="small" :type="toneType(c.tone)">{{ c.label }}</el-tag> {{ c.explanation }}</div>
                  <div v-for="line in item.lines || []" :key="line.qid" class="rv2-qline">
                    <span class="rv2-muted">{{ line.title }}</span>
                    <div>
                      <template v-if="line.probabilities">
                        <div class="rv2-bar thin rv2-narrow"><span v-for="(p, k) in line.probabilities" :key="k" :style="{ width: p * 100 + '%', background: BIN_COLORS[k] }"></span></div>
                        <span class="rv2-muted">{{ line.probabilities.map((p, k) => `${String.fromCharCode(65 + k)} ${Math.round(p * 100)}%`).join(' ') }}</span>
                        <span v-if="line.changed" class="rv2-changed">移动 {{ line.shift }} 个百分点</span>
                      </template>
                      <template v-else>
                        <strong>{{ line.answer }}</strong><span v-if="line.changed" class="rv2-changed">从「{{ line.from }}」改来</span>
                      </template>
                      <div v-if="line.changed && !item.fallback" class="rv2-small">{{ line.changeReason ? `改判理由：${line.changeReason}` : '没写改判理由' }}</div>
                      <details><summary>理由</summary>
                        <ul class="rv2-reasons"><li v-for="(r, k) in line.reasons" :key="k"><span v-if="r.rebut" class="rv2-rebut">反驳</span>{{ r.text }} <Chips :ids="r.factIds" /></li></ul>
                        <div v-if="line.falsifier" class="rv2-muted">什么情况会推翻：{{ line.falsifier }}</div>
                      </details>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="过程" name="process">
          <div class="rv2-panel">
            <div class="rv2-track">
              <div v-for="(step, i) in report.process" :key="step.key" class="rv2-stage">
                <div class="rv2-num" :class="{ round2: step.round2 }">{{ i + 1 }}</div>
                <div class="rv2-stage-body">
                  <strong>{{ step.title }}</strong>
                  <div class="rv2-muted">{{ step.line }}</div>
                  <details v-if="hasDetail(step)"><summary>展开</summary>
                    <div v-for="q in step.questions || []" :key="q.id"><strong>{{ q.id }} {{ q.title }}</strong><div class="rv2-muted">{{ q.options.join(' / ') }}</div></div>
                    <div v-for="m in step.members || []" :key="m.name" class="rv2-who">
                      <strong>{{ m.name }}</strong>
                      <el-tag v-if="m.failed" size="small" type="danger">作答无效</el-tag>
                      <span v-if="m.line"> {{ m.line }}</span>
                      <ul v-if="m.lines" class="rv2-reasons"><li v-for="(l, k) in m.lines" :key="k">{{ l }}</li></ul>
                      <details v-if="m.questions"><summary>问题清单</summary>
                        <ul class="rv2-reasons"><li v-for="(q, k) in m.questions" :key="k">{{ q.text }} <Chips :ids="q.facts" /></li></ul>
                      </details>
                    </div>
                    <Exam v-for="(e, k) in step.exams || []" :key="`e${k}`" :exam="e" />
                    <div v-if="step.text" class="rv2-exam">{{ step.text }}</div>
                    <div v-for="c in step.checks || []" :key="c.factId" class="rv2-check"><Chips :ids="[c.factId]" /> <el-tag size="small" :type="toneType(c.tone)">{{ c.label }}</el-tag> {{ c.explanation }}</div>
                  </details>
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`证据 ${report.evidence.length}`" name="evidence">
          <div class="rv2-panel">
            <div class="rv2-filters">
              <el-radio-group v-model="evidenceFilter" size="small">
                <el-radio-button value="all">全部 {{ report.evidence.length }}</el-radio-button>
                <el-radio-button value="F">已核实 {{ tierCount('F') }}</el-radio-button>
                <el-radio-button value="L">低置信 {{ tierCount('L') }}</el-radio-button>
                <el-radio-button value="G">缺口 {{ tierCount('G') }}</el-radio-button>
                <el-radio-button value="check">原文核验 {{ checkedCount }}</el-radio-button>
              </el-radio-group>
              <el-input v-model="evidenceQuery" size="small" clearable placeholder="搜索事实内容或编号" class="rv2-search" />
            </div>
            <div class="rv2-facts">
              <div v-for="f in filteredEvidence" :key="f.id" class="rv2-fact">
                <Chips :ids="[f.id]" />
                <div>
                  {{ f.text }}
                  <div class="rv2-muted">
                    <template v-if="f.period">口径 {{ f.period }} · </template>
                    <a v-if="f.source" :href="f.source" target="_blank" rel="noopener noreferrer">{{ f.host }}</a>
                    · {{ f.askedBy ? `${f.askedBy} 查的` : '共享底稿' }}
                    <el-tag v-if="f.check" size="small" :type="toneType(f.check.tone)">{{ f.check.label }}</el-tag>
                  </div>
                </div>
              </div>
              <div v-if="!filteredEvidence.length" class="rv2-empty">没有符合条件的事实。</div>
            </div>
            <div class="rv2-h">人工核对与被否定账本</div>
            <RoundtableV2Result v-bind="passthrough" :parts="['facts']" embedded v-on="relay" />
            <RoundtableV2Result v-if="ledger" v-bind="passthrough" :parts="['ledger']" embedded v-on="relay" />
          </div>
        </el-tab-pane>

        <el-tab-pane label="其他" name="other">
          <div class="rv2-panel">
            <RoundtableV2Result v-bind="passthrough" :parts="['outcome', 'review', 'solo', 'usage']" embedded v-on="relay" />
            <div class="rv2-h">旧版卡片</div>
            <div class="rv2-muted">会议流程、贡献度、决策卡片、结论版本链是旧流程留下的，收在这里，内容没有删。</div>
            <div id="v2-report-other" class="rv2-other"></div>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <div v-if="challengeTarget || view.interventions.length" ref="challengePanel">
      <el-card shadow="never" class="rv2-card">
        <RoundtableV2Result :view="view" :parts="['intervention']" embedded :challenge-target="challengeTarget"
          :members="members" :intervene-loading="interveneLoading" :intervene-error="interveneError"
          :intervene-version="interveneVersion" @intervene="emit('intervene', $event)" />
      </el-card>
    </div>

    <div v-if="pop" class="rv2-pop" :style="pop.style" @click.stop>
      <template v-if="!pop.fact.missing">
        <div class="rv2-meta">
          <span class="rv2-chip" :class="`t-${pop.fact.tier}`">{{ pop.fact.id }}</span>
          <el-tag size="small" :type="pop.fact.tier === 'F' ? 'success' : pop.fact.tier === 'L' ? 'warning' : 'info'">{{ pop.fact.tierName }}</el-tag>
          <el-tag v-if="pop.fact.check" size="small" :type="toneType(pop.fact.check.tone)">{{ pop.fact.check.label }}</el-tag>
        </div>
        <div>{{ pop.fact.text }}</div>
        <div v-if="pop.fact.checkNote" class="rv2-muted">{{ pop.fact.checkNote }}</div>
        <div v-if="pop.fact.challengeReason" class="rv2-muted">你的质疑：{{ pop.fact.challengeReason }}</div>
        <div class="rv2-muted">
          <template v-if="pop.fact.period">口径 {{ pop.fact.period }}<br></template>
          <template v-if="pop.fact.source">来源 <a :href="pop.fact.source" target="_blank" rel="noopener noreferrer">{{ pop.fact.host }}</a></template>
        </div>
        <el-button v-if="pop.fact.challenge" link type="primary" @click="challengeFact(pop.fact.challenge)">质疑这条事实</el-button>
      </template>
      <div v-else>{{ pop.fact.id }}：这条事实不在本场的底稿里。</div>
    </div>
  </div>
</template>

<script setup>
import { computed, defineComponent, h, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElTag } from 'element-plus'
import RoundtableV2Result from '@/components/RoundtableV2Result.vue'
import RoundtableV2Audit from './RoundtableV2Audit.vue'
import { shortName } from '@/modules/roundtable-v2/runtime/reportView.mjs'

const props = defineProps({
  report: { type: Object, required: true },
  view: { type: Object, required: true },
  ledger: { type: Object, default: null },
  members: { type: Array, default: () => [] },
  interveneLoading: { type: Boolean, default: false },
  interveneError: { type: String, default: '' },
  interveneVersion: { type: Number, default: 0 },
  soloLoading: { type: Boolean, default: false },
  soloError: { type: String, default: '' },
  reviewLoading: { type: Boolean, default: false },
  reviewError: { type: String, default: '' },
  markLoadingKey: { type: String, default: '' },
  markError: { type: Object, default: null },
  factCheckLoadingId: { type: String, default: '' },
  factCheckError: { type: Object, default: null },
  factTally: { type: Object, default: null }
})
const emit = defineEmits(['request-solo', 'review', 'ledger-mark', 'fact-check', 'intervene'])
const challengeTarget = ref(null)
const challengePanel = ref(null)
async function challengeFact(target) {
  challengeTarget.value = { ...target }
  closePop()
  await nextTick()
  challengePanel.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  challengePanel.value?.querySelector('textarea')?.focus({ preventScroll: true })
}

const BIN_COLORS = ['#b4472c', '#e08a5b', '#909399', '#5b9be0', '#2f6bd8']
const pct = x => `${Math.round(Number(x || 0) * 1000) / 10}%`
const shortLabel = name => String(name || '').replace(/^股票/, '')
const toneType = tone => ({ ok: 'success', warn: 'warning', bad: 'danger' }[tone] || 'info')

const passthrough = computed(() => ({
  view: props.view, ledger: props.ledger, members: props.members, soloLoading: props.soloLoading, soloError: props.soloError,
  reviewLoading: props.reviewLoading, reviewError: props.reviewError, markLoadingKey: props.markLoadingKey, markError: props.markError,
  factCheckLoadingId: props.factCheckLoadingId, factCheckError: props.factCheckError, factTally: props.factTally
}))
const relay = {
  'request-solo': (...args) => emit('request-solo', ...args),
  review: (...args) => emit('review', ...args),
  'ledger-mark': (...args) => emit('ledger-mark', ...args),
  'fact-check': (...args) => emit('fact-check', ...args)
}

const tab = ref('conclusions')
const judgementText = computed(() => props.view.judgement
  ? `到期：实际涨跌 ${props.view.judgement.returnText}，落在「${props.view.judgement.observedLabel}」，${props.view.judgement.verdictText}`
  : props.view.judgementPendingText || '')

// Member tracks
const memberNames = computed(() => Object.keys(props.report.tracks))
const memberSel = ref('')
watch(() => props.report, report => {
  const names = Object.keys(report.tracks)
  if (!names.includes(memberSel.value)) memberSel.value = names.find(n => !report.header.members.find(m => m.name === n)?.down) || names[0] || ''
}, { immediate: true })
const currentTrack = computed(() => props.report.tracks[memberSel.value] || [])
const memberFlags = computed(() => props.report.flags.filter(f => f.member === memberSel.value))
function goToMember(name) {
  memberSel.value = name
  tab.value = 'members'
}

const hasDetail = step => Boolean(step.questions?.length || step.members?.length || step.exams?.length || step.text || step.checks?.length)

// Evidence
const evidenceFilter = ref('all')
const evidenceQuery = ref('')
const tierCount = tier => props.report.evidence.filter(f => f.tier === tier).length
const checkedCount = computed(() => props.report.evidence.filter(f => f.check).length)
const filteredEvidence = computed(() => props.report.evidence.filter(f => {
  if (evidenceFilter.value === 'check' && !f.check) return false
  if (['F', 'L', 'G'].includes(evidenceFilter.value) && f.tier !== evidenceFilter.value) return false
  const query = evidenceQuery.value.trim()
  return !query || `${f.id} ${f.text}`.includes(query)
}))

// Fact popover: one floating card near the chip; a bottom sheet on phones (CSS).
const pop = ref(null)
watch(() => props.report, report => {
  if (pop.value) pop.value.fact = report.fact(pop.value.fact.id)
})
function openFact(event, id) {
  const rect = event.currentTarget.getBoundingClientRect()
  const width = Math.min(380, window.innerWidth - 32)
  const left = Math.min(Math.max(8, rect.left), window.innerWidth - width - 8)
  const below = rect.bottom + 280 < window.innerHeight
  pop.value = { fact: props.report.fact(id), style: { left: `${left}px`, width: `${width}px`, ...(below ? { top: `${rect.bottom + 6}px` } : { bottom: `${window.innerHeight - rect.top + 6}px` }) } }
}
const closePop = () => { pop.value = null }
const onKey = e => { if (e.key === 'Escape') closePop() }
onMounted(() => { document.addEventListener('click', closePop); document.addEventListener('keydown', onKey) })
onUnmounted(() => { document.removeEventListener('click', closePop); document.removeEventListener('keydown', onKey) })

const Chips = defineComponent({
  props: { ids: { type: Array, default: () => [] } },
  setup(p) {
    return () => (p.ids || []).map(id => h('button', {
      type: 'button', class: ['rv2-chip', `t-${props.report.tierOf(id)}`], 'aria-label': `查看事实 ${id}`,
      onClick: e => { e.stopPropagation(); openFact(e, id) }
    }, id))
  }
})

const Flags = defineComponent({
  props: { flags: { type: Array, default: () => [] } },
  setup(p) {
    const name = { bad: '要核对', warn: '留意', info: '说明' }
    return () => h('div', { class: 'rv2-flags' }, p.flags.length ? p.flags.map(f => h('div', { class: ['rv2-flag', f.level] }, [
      h('span', { class: 'rv2-lv' }, name[f.level]),
      h('div', [f.text, f.member ? h('button', { type: 'button', class: 'rv2-linkish', onClick: () => goToMember(f.member) }, ` 看${shortName(f.member)}的轨迹`) : null])
    ])) : h('div', { class: 'rv2-empty' }, '没有标出需要核对的地方。'))
  }
})

const Exam = defineComponent({
  props: { exam: { type: Object, required: true } },
  setup(p) {
    return () => {
      const e = p.exam
      if (e.failed) return h('div', { class: 'rv2-exam' }, [h('strong', `${e.qid} ${e.title}`), ' 质询没能完成。'])
      const type = e.stance === '接受' ? 'success' : e.stance === '反驳' ? 'danger' : 'warning'
      return h('div', { class: 'rv2-exam' }, [
        h('strong', `${e.qid} ${e.title}`),
        h('div', { class: 'rv2-muted' }, `${e.askerName}（${e.askerOption}）质询 → ${e.responderName}（${e.responderOption}）回应`),
        h('div', `问：${e.question}`),
        h('div', [e.stance ? h(ElTag, { size: 'small', type }, () => e.stance) : null, ` 答：${e.reply}`])
      ])
    }
  }
})
</script>

<style>
/* Not scoped: the small render-function parts (chips, flags, exams) need these too; every class is rv2-prefixed. */
.rv2 { display: flex; flex-direction: column; gap: 14px; margin-bottom: 16px; }
.rv2-card { border-radius: 12px; min-width: 0; }
.rv2-muted { color: var(--el-text-color-secondary); font-size: 12.5px; }
.rv2-plain { font-weight: 400; }
.rv2-small { font-size: 12.5px; }
.rv2-caption { margin: 4px 0 10px; }
.rv2-h { font-weight: 600; font-size: 14px; margin: 4px 0 6px; }
.rv2-empty { border: 1px dashed var(--el-border-color); border-radius: 8px; padding: 12px; color: var(--el-text-color-secondary); font-size: 13px; }
.rv2-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; font-size: 13px; color: var(--el-text-color-secondary); }
.rv2-members { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
.rv2-member { display: flex; align-items: center; gap: 8px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; padding: 4px 10px; background: var(--el-fill-color-lighter); }
.rv2-member.down { border-color: var(--el-color-danger); }
.rv2-glance { display: grid; grid-template-columns: minmax(0, 1.05fr) minmax(0, 1fr); gap: 14px; }
@media (max-width: 760px) { .rv2-glance { grid-template-columns: minmax(0, 1fr); } }
.rv2-bar { display: flex; height: 26px; border-radius: 6px; overflow: hidden; background: var(--el-fill-color-light); }
.rv2-bar span { display: flex; align-items: center; justify-content: center; font-size: 11.5px; color: #fff; white-space: nowrap; overflow: hidden; }
.rv2-bar.thin { height: 10px; border-radius: 3px; }
.rv2-narrow { max-width: 260px; }
.rv2-bins { display: grid; grid-template-columns: minmax(0, 1fr) auto auto; gap: 3px 12px; margin-top: 10px; font-size: 13px; font-variant-numeric: tabular-nums; }
.rv2-sw { display: inline-block; width: 9px; height: 9px; border-radius: 2px; margin-right: 6px; }
.rv2-member-bars { display: flex; flex-direction: column; gap: 6px; margin: 12px 0 6px; }
.rv2-mb { display: grid; grid-template-columns: 7.5em minmax(0, 1fr); gap: 8px; align-items: center; }
.rv2-counts { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin: 10px 0 12px; }
.rv2-count { background: var(--el-fill-color-lighter); border-radius: 8px; padding: 8px 10px; display: flex; flex-direction: column; }
.rv2-count b { font-size: 20px; line-height: 1.2; font-variant-numeric: tabular-nums; }
.rv2-count span { font-size: 12px; color: var(--el-text-color-secondary); }
.rv2-count.dispute b { color: var(--el-color-warning-dark-2); }
.rv2-verdicts { display: flex; flex-direction: column; gap: 8px; }
.rv2-verdict { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 2px 10px; padding: 8px 10px; border-radius: 8px; background: var(--el-fill-color-lighter); font-size: 13px; }
.rv2-verdict .rv2-answer { grid-column: 2; font-weight: 600; }
.rv2-verdict.dispute { background: var(--el-color-warning-light-9); }
.rv2-verdict.dispute .rv2-answer { color: var(--el-color-warning-dark-2); }
.rv2-qid { font-size: 12px; color: var(--el-text-color-secondary); margin-right: 6px; font-variant-numeric: tabular-nums; }
.rv2-flag-link { margin-top: 10px; white-space: normal; text-align: left; height: auto; }
.rv2-panel { display: flex; flex-direction: column; gap: 10px; }
.rv2-q { border: 1px solid var(--el-border-color-lighter); border-radius: 10px; padding: 12px 14px; display: flex; flex-direction: column; gap: 6px; min-width: 0; }
.rv2-q.dispute { border-left: 3px solid var(--el-color-warning); }
.rv2-qhead { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 6px 12px; align-items: baseline; }
.rv2-big { font-size: 17px; font-weight: 700; }
.rv2-crux { background: var(--el-fill-color-lighter); border-radius: 8px; padding: 8px 10px; font-size: 13px; }
.rv2-positions { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 10px; }
.rv2-position { background: var(--el-fill-color-lighter); border-radius: 8px; padding: 10px 12px; min-width: 0; }
.rv2 details > summary { cursor: pointer; color: var(--el-color-primary); font-size: 13px; }
.rv2-who { margin-top: 8px; }
.rv2-reasons { margin: 4px 0 0; padding-left: 18px; display: flex; flex-direction: column; gap: 4px; font-size: 13.5px; }
.rv2-rebut { font-size: 11.5px; color: var(--el-color-warning-dark-2); border: 1px solid currentColor; border-radius: 4px; padding: 0 4px; margin-right: 4px; }
.rv2-change { font-size: 13.5px; }
.rv2-flags { display: flex; flex-direction: column; gap: 6px; }
.rv2-flag { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 8px; align-items: start; padding: 8px 10px; border-radius: 8px; font-size: 13.5px; }
.rv2-flag.bad { background: var(--el-color-danger-light-9); }
.rv2-flag.warn { background: var(--el-color-warning-light-9); }
.rv2-flag.info { background: var(--el-fill-color-lighter); }
.rv2-lv { font-size: 11.5px; font-weight: 600; border: 1px solid currentColor; border-radius: 4px; padding: 0 5px; white-space: nowrap; }
.rv2-flag.bad .rv2-lv { color: var(--el-color-danger); }
.rv2-flag.warn .rv2-lv { color: var(--el-color-warning-dark-2); }
.rv2-flag.info .rv2-lv { color: var(--el-text-color-secondary); }
.rv2-linkish { border: 0; background: none; padding: 0; color: var(--el-color-primary); font: inherit; font-size: 12.5px; cursor: pointer; }
.rv2-scroll { overflow-x: auto; }
.rv2-evo { border-collapse: separate; border-spacing: 0; width: 100%; min-width: 640px; font-size: 13px; }
.rv2-evo th { text-align: left; font-weight: 600; color: var(--el-text-color-secondary); font-size: 12px; padding: 6px 8px; border-bottom: 1px solid var(--el-border-color-lighter); white-space: nowrap; }
.rv2-evo td { vertical-align: top; padding: 8px; border-bottom: 1px solid var(--el-border-color-lighter); }
.rv2-evo td.q { min-width: 9em; }
.rv2-evo td.st { min-width: 8.5em; }
.rv2-evo td.st.split { background: var(--el-color-warning-light-9); }
.rv2-evo td.ev { color: var(--el-text-color-secondary); font-size: 12px; min-width: 8em; border-left: 1px dashed var(--el-border-color-lighter); border-right: 1px dashed var(--el-border-color-lighter); }
.rv2-path { font-size: 12px; color: var(--el-color-warning-dark-2); font-weight: 600; margin-top: 2px; }
.rv2-pick { display: flex; flex-wrap: wrap; gap: 6px; }
.rv2-pick .el-button + .el-button { margin-left: 0; }
.rv2-track { display: flex; flex-direction: column; }
.rv2-stage { display: grid; grid-template-columns: 22px minmax(0, 1fr); gap: 10px; padding-bottom: 14px; position: relative; }
.rv2-stage::before { content: ""; position: absolute; left: 10px; top: 22px; bottom: 0; width: 2px; background: var(--el-border-color-lighter); }
.rv2-stage:last-child::before { display: none; }
.rv2-stage-body { min-width: 0; display: flex; flex-direction: column; gap: 4px; }
.rv2-mark { width: 22px; height: 22px; border-radius: 50%; background: var(--el-color-primary); z-index: 1; }
.rv2-mark.event { background: var(--el-bg-color); border: 2px solid var(--el-color-primary); }
.rv2-mark.warn { background: var(--el-color-warning); }
.rv2-num { width: 22px; height: 22px; border-radius: 50%; background: var(--el-color-success); color: #fff; font-size: 11px; font-weight: 700; display: flex; align-items: center; justify-content: center; z-index: 1; }
.rv2-num.round2 { background: var(--el-color-primary); }
.rv2-qline { display: grid; grid-template-columns: minmax(0, 11em) minmax(0, 1fr); gap: 4px 10px; padding: 6px 0; border-bottom: 1px dashed var(--el-border-color-lighter); font-size: 13.5px; }
.rv2-qline:last-child { border-bottom: 0; }
@media (max-width: 560px) { .rv2-qline { grid-template-columns: minmax(0, 1fr); } }
.rv2-changed { font-size: 11.5px; color: var(--el-color-warning-dark-2); border: 1px solid currentColor; border-radius: 4px; padding: 0 4px; margin-left: 6px; }
.rv2-exam { background: var(--el-fill-color-lighter); border-radius: 8px; padding: 10px 12px; display: flex; flex-direction: column; gap: 6px; font-size: 13.5px; white-space: pre-line; }
.rv2-check { font-size: 13px; }
.rv2-filters { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.rv2-search { flex: 1 1 180px; min-width: 0; max-width: 320px; }
.rv2-facts { display: flex; flex-direction: column; gap: 6px; }
.rv2-fact { display: grid; grid-template-columns: 3.6em minmax(0, 1fr); gap: 8px; padding: 8px 10px; border-radius: 8px; background: var(--el-fill-color-lighter); font-size: 13.5px; overflow-wrap: anywhere; }
.rv2-other { display: flex; flex-direction: column; gap: 12px; }
.rv2-chip { display: inline-block; font: 600 11.5px/1.5 inherit; border-radius: 4px; padding: 0 5px; margin: 0 2px; cursor: pointer; border: 1px solid transparent; font-variant-numeric: tabular-nums; }
.rv2-chip.t-F { background: var(--el-color-success-light-9); color: var(--el-color-success-dark-2); }
.rv2-chip.t-L { background: var(--el-color-warning-light-9); color: var(--el-color-warning-dark-2); }
.rv2-chip.t-G { background: var(--el-fill-color); color: var(--el-text-color-secondary); border-color: var(--el-border-color-lighter); }
.rv2-pop { position: fixed; z-index: 3000; max-height: calc(100dvh - 32px); overflow-y: auto; background: var(--el-bg-color-overlay); border: 1px solid var(--el-border-color-lighter); border-radius: 10px; box-shadow: var(--el-box-shadow-light); padding: 12px 14px; font-size: 13.5px; display: flex; flex-direction: column; gap: 6px; overflow-wrap: anywhere; }
@media (max-width: 600px) {
  .rv2-pop { left: 0 !important; right: 0; top: auto !important; bottom: 0 !important; width: 100% !important; box-sizing: border-box; border-radius: 14px 14px 0 0; padding-bottom: calc(14px + env(safe-area-inset-bottom, 0px)); }
}
</style>
