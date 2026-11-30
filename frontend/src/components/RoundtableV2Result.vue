<template>
  <el-card shadow="never" class="v2-card" :class="{ 'v2-embedded': embedded }">
    <template v-if="!embedded" #header>
      <div class="v2-head">
        <span>🧭 圆桌研判结果</span>
        <span v-if="view.stats" class="v2-muted">
          {{ view.stats.answeredCount }} 人有效作答<template v-if="view.stats.skippedCount"> · {{ view.stats.skippedCount }} 人作答无效</template>
          · {{ view.stats.loops ? `交锋 ${view.stats.loops} 轮` : '未进行交锋' }}
        </span>
      </div>
    </template>

    <el-tabs v-model="activeTab" class="v2-tabs">
    <el-tab-pane label="会议结果" name="result">
    <!-- 复议：来自哪场会议、新情况、每道题从上一版到这次的变化 -->
    <el-alert v-if="show('main') && view.review" type="info" :closable="false" class="v2-skipped">
      <div>
        {{ view.review.headerText }}
        <router-link :to="`/meetings/${view.review.parentMeetingId}`">查看上一版</router-link>
      </div>
      <div v-for="fact in view.review.newFacts" :key="fact" class="v2-muted">新情况：{{ fact }}</div>
      <div v-for="row in view.review.rows" :key="row.questionId" class="v2-muted">
        {{ row.questionId }} {{ row.title }}：上一版 {{ row.beforeText }} → 复议 {{ row.afterText }}
      </div>
    </el-alert>

    <el-alert v-if="show('main') && view.skippedMembers.length" type="warning" :closable="false" class="v2-skipped">
      <div v-for="member in view.skippedMembers" :key="member.memberName">{{ member.memberName }} 作答无效：{{ member.reason }}</div>
    </el-alert>

    <!-- 问题卡 -->
    <section v-if="show('main')" class="v2-section">
      <div class="v2-title">问题卡</div>
      <div class="v2-issue">
        <strong>{{ view.header.topic }}</strong>
        <span class="v2-muted">
          截至 {{ view.header.asOf }}<template v-if="view.header.horizonText"> · 展望 {{ view.header.horizonText }}</template>
          <template v-if="view.header.stockText"> · {{ view.header.stockText }}</template>
        </span>
      </div>
      <ul class="v2-sub-questions">
        <li v-for="q in view.header.subQuestions" :key="q.id">
          <el-tag size="small" effect="plain">{{ q.id }}</el-tag> {{ q.title }}
          <span class="v2-muted">（{{ q.optionsText }}）</span>
        </li>
      </ul>
    </section>

    <!-- 结果区间 -->
    <section v-if="show('outcome') && view.outcome" class="v2-section">
      <div class="v2-title">结果区间与合议概率</div>
      <div class="v2-muted v2-caption">{{ view.outcome.title }} · {{ view.outcome.memberCount }} 人等权平均，括号内为议员给出的最低–最高</div>
      <div v-for="bar in view.outcome.bars" :key="bar.id" class="v2-bar-row" :class="{ mode: bar.isMode }">
        <span class="v2-bar-label">{{ bar.label }}</span>
        <span class="v2-bar-track"><span class="v2-bar-fill" :style="{ width: bar.widthPct + '%' }"></span></span>
        <span class="v2-bar-value">{{ bar.meanText }}</span>
        <span class="v2-muted v2-bar-range">（{{ bar.rangeText }}）</span>
      </div>
      <div v-if="view.outcome.minority.length" class="v2-minority">
        <div class="v2-minority-head">少数派意见（程序按固定规则列出，不删减）</div>
        <div v-for="member in view.outcome.minority" :key="member.memberName" class="v2-minority-item">
          <strong>{{ member.memberName }}</strong> 认为最可能「{{ member.modeLabel }}」：
          <template v-for="(reason, i) in member.reasons" :key="i">
            {{ reason.text }}<FactRefs :ids="reason.factIds" :facts="factById" />
          </template>
          <div v-if="member.falsifier" class="v2-muted">证伪信号：{{ member.falsifier }}</div>
        </div>
      </div>
      <div v-if="!view.judgement && view.judgementPendingText" class="v2-muted v2-pending">到期复盘：{{ view.judgementPendingText }}</div>
    </section>

    <!-- 到期复盘 -->
    <section v-if="show('outcome') && view.judgement" class="v2-section">
      <div class="v2-title">到期复盘</div>
      <div class="v2-judge-head">
        实际涨跌 <strong>{{ view.judgement.returnText }}</strong>，落在「{{ view.judgement.observedLabel }}」
        <el-tag size="small" :type="view.judgement.verdictText.includes('优于') ? 'success' : 'warning'">{{ view.judgement.verdictText }}</el-tag>
      </div>
      <div class="v2-muted">{{ view.judgement.priceText }}</div>
      <div class="v2-muted">RPS 衡量概率分布离实际结果有多远，0 为完全命中，越低越好；Brier 为辅助参考。</div>
      <div v-if="view.judgement.randomWalkText" class="v2-muted">{{ view.judgement.randomWalkText }}（假设股价按近期波动率随机游走、不带任何判断时各档的概率）</div>
      <el-table :data="[
        { name: '合议分布（等权）', rps: view.judgement.pooledRpsText, brier: view.judgement.pooledBrierText },
        ...(view.judgement.randomWalkRpsText ? [{ name: '随机游走（基准）', rps: view.judgement.randomWalkRpsText, brier: view.judgement.randomWalkBrierText }] : []),
        { name: '均匀猜测' + (view.judgement.randomWalkRpsText ? '（参照）' : '（基准）'), rps: view.judgement.uniformRpsText, brier: view.judgement.uniformBrierText },
        ...view.judgement.members.map(m => ({ name: m.memberName + (m.beatsBaseline ? '' : '（不如基准）'), rps: m.rpsText, brier: m.brierText })),
        ...(view.judgement.solo ? [{ name: '单人分析（对照）' + (view.judgement.solo.beatsRoundtable ? '：优于圆桌' : '：不如圆桌'), rps: view.judgement.solo.rpsText, brier: view.judgement.solo.brierText }] : [])
      ]" size="small" class="v2-judge-table">
        <el-table-column prop="name" label="预测" />
        <el-table-column prop="rps" label="RPS" width="110" />
        <el-table-column prop="brier" label="Brier" width="110" />
      </el-table>
    </section>

    <!-- 结论清单 -->
    <section v-if="show('main') && view.finished" class="v2-section">
      <div class="v2-title">结论清单 <span class="v2-count">{{ view.conclusions.length }}</span></div>
      <div v-if="!view.conclusions.length" class="v2-empty">没有达到共识门槛的结论</div>
      <div v-for="item in view.conclusions" :key="item.questionId" class="v2-item">
        <div class="v2-item-head">
          <el-tag size="small" effect="plain">{{ item.questionId }}</el-tag>
          <span class="v2-item-title">{{ item.title }}</span>
          <el-tag size="small" :type="item.evidenceThin ? 'info' : 'success'">{{ item.optionLabel }}</el-tag>
          <span class="v2-muted">{{ item.supportText }}</span>
          <el-tag v-if="item.evidenceThin" size="small" type="warning">证据不足</el-tag>
          <el-tag v-if="item.resolvedAfterDispute" size="small" type="warning" effect="plain">
            首轮有分歧，交锋或补证后形成共识<template v-if="item.typeLabel">（原为{{ item.typeLabel }}）</template>
          </el-tag>
        </div>
        <div v-if="item.evidenceThin" class="v2-thin">{{ item.evidenceThinText }}</div>
        <div v-if="item.correctedText" class="v2-thin">{{ item.correctedText }}</div>
        <div v-if="item.crux" class="v2-crux">关键分歧点：{{ item.crux }}</div>
        <MemberReasons :members="item.members" :facts="factById" />
      </div>
      <div v-if="view.insufficient.length" class="v2-insufficient">
        <div v-for="line in view.insufficient" :key="line.title">证据不足：{{ line.title }}（{{ line.reason }}）</div>
      </div>
    </section>

    <!-- 分歧清单 -->
    <section v-if="show('main') && view.finished" class="v2-section">
      <div class="v2-title">分歧清单 <span class="v2-count">{{ view.disputes.length }}</span></div>
      <div v-if="!view.disputes.length" class="v2-empty">没有遗留分歧</div>
      <div v-for="item in view.disputes" :key="item.questionId" class="v2-item v2-dispute">
        <div class="v2-item-head">
          <el-tag size="small" effect="plain">{{ item.questionId }}</el-tag>
          <span class="v2-item-title">{{ item.title }}</span>
          <el-tag size="small" type="danger" effect="plain">{{ item.typeLabel }}</el-tag>
          <el-tag size="small" :type="item.statusTone">{{ item.statusLabel }}</el-tag>
        </div>
        <div class="v2-muted">{{ item.typeHint }}</div>
        <div v-if="item.crux" class="v2-crux">关键分歧点：{{ item.crux }}</div>
        <div v-if="item.evidenceQuestion" class="v2-topup">
          补证题：{{ item.evidenceQuestion }}
          <span v-if="item.topUpFacts.length"> → 补到
            <span v-for="fact in item.topUpFacts" :key="fact.id" class="v2-topup-fact">
              <el-tag size="small" :type="tierType(fact.tier)">{{ fact.id }} {{ fact.tierLabel }}</el-tag>
            </span>
          </span>
        </div>
        <div class="v2-positions">
          <div v-for="position in item.positions" :key="position.optionId" class="v2-position">
            <div class="v2-position-head">「{{ position.optionLabel }}」{{ position.members.length }} 人</div>
            <MemberReasons :members="position.members" :facts="factById" />
          </div>
        </div>
      </div>
    </section>

    <!-- 会议过程：按时间顺序，每个环节谁做了什么 -->
    <section v-if="show('main') || show('intervention')" class="v2-section">
      <template v-if="show('main')">
      <div class="v2-title">会议过程</div>
      <el-timeline class="v2-timeline">
        <el-timeline-item v-for="step in view.process" :key="step.key"
          :type="step.done ? 'success' : step.running ? 'primary' : 'info'" :hollow="!step.done && !step.running">
          <div class="v2-step-title">
            {{ step.title }}
            <span v-if="step.running" class="v2-running">进行中…</span>
            <span v-else-if="!step.done" class="v2-muted">未开始</span>
          </div>
          <div v-if="step.summaryText && (step.done || step.running)" class="v2-muted">{{ step.summaryText }}</div>

          <template v-if="step.key === 'research'">
            <details v-for="member in step.members" :key="member.memberName" class="v2-process-member" :open="step.running">
              <summary><strong>{{ member.memberName }}</strong>：{{ member.summaryText }}</summary>
              <div v-for="(q, i) in member.questions" :key="i" class="v2-muted">· {{ q.question }} —— {{ q.sourceText }}</div>
            </details>
          </template>

          <template v-if="step.key === 'answers'">
            <details v-for="member in step.members" :key="member.memberName" class="v2-process-member">
              <summary>
                <strong>{{ member.memberName }}</strong>：
                <span v-if="member.skipped" class="v2-solo-error">作答无效</span>
                <template v-else>{{ member.choices.map(c => `${c.questionId} ${c.optionLabel}`).join(' · ') }}</template>
              </summary>
              <div v-if="member.skipped" class="v2-muted">{{ member.reasonText }}</div>
              <div v-for="choice in member.choices" :key="choice.questionId" class="v2-process-choice">
                <div><el-tag size="small" effect="plain">{{ choice.questionId }}</el-tag> {{ choice.title }}：<b>{{ choice.optionLabel }}</b></div>
                <div class="v2-members">
                  <div class="v2-member">
                    <template v-for="(reason, i) in choice.reasons" :key="i">{{ reason.text }}<FactRefs :ids="reason.factIds" :facts="factById" />；</template>
                    <span v-if="choice.falsifier" class="v2-muted">证伪信号：{{ choice.falsifier }}</span>
                  </div>
                </div>
              </div>
              <div v-if="member.outcomeText" class="v2-muted">结果概率：{{ member.outcomeText }}</div>
            </details>
          </template>

          <template v-if="step.key === 'debate'">
            <div v-for="(exam, i) in step.exams" :key="i" class="v2-item">
              <div class="v2-item-head">
                <el-tag size="small" effect="plain">第 {{ exam.round }} 轮</el-tag>
                <span class="v2-item-title">{{ exam.title }}</span>
                <span class="v2-muted">{{ exam.askerName }}（{{ exam.askerOption }}）质询 {{ exam.responderName }}（{{ exam.responderOption }}）</span>
              </div>
              <div v-if="exam.question" class="v2-quote"><b>{{ exam.askerName }}：</b>{{ exam.question }}</div>
              <div v-if="exam.reply" class="v2-quote reply"><b>{{ exam.responderName }}：</b>{{ exam.reply }}</div>
              <el-alert v-if="exam.failNote" :title="exam.failNote" type="info" :closable="false" show-icon />
            </div>
            <div v-if="step.redTeam" class="v2-item v2-red-team">
              <div class="v2-item-head">
                <el-tag size="small" type="danger">红队</el-tag>
                <span class="v2-item-title">攻击共识：{{ step.redTeam.targetText }}</span>
                <span class="v2-muted">由 {{ step.redTeam.memberName }} 站在反方论证</span>
              </div>
              <div v-if="step.redTeam.argument" class="v2-quote">{{ step.redTeam.argument }}</div>
              <el-alert v-if="step.redTeam.failNote" :title="step.redTeam.failNote" type="info" :closable="false" show-icon />
            </div>
          </template>

          <template v-if="step.key === 'informed'">
            <div v-for="member in step.members" :key="member.memberName" class="v2-change">
              <strong>{{ member.memberName }}</strong>：{{ member.changeText }}
            </div>
          </template>

          <template v-if="step.key === 'reestimate'">
            <div v-for="member in step.members" :key="member.memberName" class="v2-change">
              <strong>{{ member.memberName }}</strong>：{{ member.changeText }}
            </div>
          </template>

          <template v-if="step.key === 'verify'">
            <details v-for="check in step.checks" :key="check.factId" class="v2-process-member">
              <summary>
                <el-tag size="small" effect="plain">{{ check.factId }}</el-tag>
                <el-tag size="small" :type="badgeType(check.statusLabel)" class="v2-badge">{{ check.statusLabel }}</el-tag>
                {{ check.question }}
              </summary>
              <div v-if="check.triggerText" class="v2-muted">核对原因：{{ check.triggerText }}</div>
              <div v-if="check.appealText" class="v2-muted">异议：{{ check.appealText }}</div>
              <div>{{ check.text }}</div>
              <div v-if="check.quote" class="v2-quote">原文<template v-if="check.publishedAt">（{{ check.publishedAt }}）</template>：“{{ check.quote }}”</div>
              <div v-if="check.sourceUrl" class="v2-muted">来源 <a :href="check.sourceUrl" target="_blank" rel="noopener noreferrer">{{ check.sourceText }}</a></div>
            </details>
          </template>
        </el-timeline-item>
      </el-timeline>
      </template>

      <!-- Let the current question finish before sharing new evidence. -->
      <div v-if="canShowForm || view.interventions.length" class="v2-intervene">
        <div class="v2-step-title">人为介入</div>
        <div v-for="(item, i) in view.interventions" :key="i" class="v2-intervention">
          <div class="v2-item-head">
            <el-tag size="small" :type="item.applied ? 'success' : 'info'">{{ item.typeLabel }}</el-tag>
            <span>{{ item.content }}</span>
            <span class="v2-muted">{{ item.statusLabel }}</span>
          </div>
          <div v-if="item.resultText" class="v2-quote reply">{{ item.resultText }}</div>
        </div>
        <div v-if="canShowForm" class="v2-intervene-form">
          <el-radio-group v-model="draft.type" size="small">
            <el-radio-button v-if="view.canIntervene" value="FACT">补充资料</el-radio-button>
            <el-radio-button v-if="view.canIntervene" value="SEARCH">追加取证</el-radio-button>
            <el-radio-button v-if="view.canIntervene" value="ASK">向议员提问</el-radio-button>
            <el-radio-button value="CHALLENGE">质疑</el-radio-button>
          </el-radio-group>
          <div v-if="draft.type === 'CHALLENGE'" class="v2-challenge-target">
            <template v-if="challengeTarget">
              <strong>对象：{{ challengeTargetLabel }}</strong>
              <div v-if="challengeTarget.target?.quote" class="v2-quote">{{ challengeTarget.target.quote }}</div>
              <div class="v2-muted">{{ CHALLENGE_TIMING[challengeTarget.type] }}</div>
            </template>
            <span v-else class="v2-muted">请从发言的「质疑这条」或事实详情的「质疑这条事实」选择对象。</span>
          </div>
          <el-select v-if="draft.type === 'ASK'" v-model="draft.targetMemberId" placeholder="选择议员" size="small" class="v2-intervene-target">
            <el-option v-for="member in askableMembers" :key="member.id" :label="member.memberName" :value="member.id" />
          </el-select>
          <el-input v-model="draft.content" type="textarea" :rows="2" :placeholder="placeholder" />
          <el-input v-if="draft.type === 'FACT'" v-model="draft.source" size="small" placeholder="来源（可选，如：公司公告、业绩会纪要）" />
          <div class="v2-intervene-actions">
            <el-button type="primary" size="small" :loading="interveneLoading" :disabled="!canSubmit" @click="submit">提交介入</el-button>
            <span v-if="draft.type !== 'CHALLENGE'" class="v2-muted">补充资料、追加取证：{{ INTERVENTION_TIMING }}；你补充的资料按已核实使用，向议员提问在大家背靠背作答之后处理。</span>
          </div>
          <div v-if="interveneError" class="v2-solo-error">{{ interveneError }}</div>
        </div>
      </div>
    </section>

    <!-- 复议：带着新情况重开已结束会议的部分子问题，生成子会议 -->
    <section v-if="show('review') && (view.canReview || view.reviews.length)" ref="reviewSection" class="v2-section">
      <div class="v2-title">复议</div>
      <div v-for="item in view.reviews" :key="item.meetingId" class="v2-muted">
        <router-link :to="`/meetings/${item.meetingId}`">会议 #{{ item.meetingId }}</router-link>：{{ item.text }}
      </div>
      <div v-for="hint in view.reviewHints" :key="hint.text" class="v2-thin">
        <el-tag size="small" type="warning">建议复议 · {{ hint.label }}</el-tag> {{ hint.text }}
        <el-button v-if="view.canReview" size="small" link type="primary" @click="useHint(hint)">带入新情况</el-button>
      </div>
      <div v-if="view.canReview" class="v2-intervene-form">
        <div class="v2-muted">追踪项有了关键变化时，带着新情况重开选中的子问题。这场会议的结论原样保留，到期两场各自打分。</div>
        <el-checkbox-group v-model="reviewDraft.questionIds">
          <el-checkbox v-for="option in view.reviewOptions" :key="option.id" :value="option.id">{{ option.id }} {{ option.title }}</el-checkbox>
        </el-checkbox-group>
        <el-input v-model="reviewDraft.facts" type="textarea" :rows="3" placeholder="写下自这场会议以来的新情况，一行一条，例如：三季度新增订单同比下降 15%" />
        <el-input v-model="reviewDraft.source" size="small" placeholder="来源（可不填，默认记为用户提供）" />
        <div class="v2-intervene-actions">
          <el-button size="small" type="primary" plain :loading="reviewLoading" :disabled="!canSubmitReview" @click="submitReview">发起复议</el-button>
          <span class="v2-muted">{{ view.reviewEstimateText(askableMembers.length) }}</span>
        </div>
        <div v-if="reviewError" class="v2-solo-error">{{ reviewError }}</div>
      </div>
    </section>

    <!-- 单人对照：按需生成 -->
    <section v-if="show('solo') && (view.solo || view.canRequestSolo)" class="v2-section">
      <div class="v2-title">单人对照</div>
      <template v-if="view.solo">
        <div class="v2-muted v2-caption">
          同一模型（{{ view.solo.modelType }}）、同一问题卡和会前底稿，一个人一次答完。与圆桌不同的子问题 {{ view.solo.differentCount }} 道。
        </div>
        <div v-for="row in view.solo.rows" :key="row.questionId" class="v2-solo-row">
          <div class="v2-item-head">
            <el-tag size="small" effect="plain">{{ row.questionId }}</el-tag>
            <span class="v2-item-title">{{ row.title }}</span>
            <el-tag size="small" :type="relationType(row.relation)">{{ row.relationLabel }}</el-tag>
          </div>
          <div class="v2-solo-sides">
            <span>圆桌：{{ row.roundtableText }}</span>
            <span>单人：{{ row.soloText }}</span>
          </div>
          <div v-if="row.relation !== 'same' && row.soloReasons.length" class="v2-members">
            <div class="v2-member">
              <strong>单人理由：</strong>
              <template v-for="(reason, i) in row.soloReasons" :key="i">
                {{ reason.text }}<FactRefs :ids="reason.factIds" :facts="factById" />；
              </template>
            </div>
          </div>
        </div>
        <div v-if="view.solo.outcome" class="v2-solo-row">
          结果区间：圆桌最可能「{{ view.solo.outcome.roundtableModeLabel }}」，单人最可能「{{ view.solo.outcome.soloModeLabel }}」
          <el-tag size="small" :type="view.solo.outcome.same ? 'success' : 'warning'">{{ view.solo.outcome.same ? '一致' : '不同' }}</el-tag>
        </div>
      </template>
      <template v-else>
        <div class="v2-muted v2-caption">用同一模型、同一问题卡和会前底稿让一个人一次答完，看圆桌改变了什么；到期时一起打分。约 1–2 次模型调用。</div>
        <el-button size="small" type="primary" plain :loading="soloLoading" @click="emit('request-solo')">生成单人对照</el-button>
        <div v-if="soloError" class="v2-solo-error">{{ soloError }}</div>
      </template>
    </section>

    <!-- 事实底稿与消耗 -->
    <el-collapse v-if="show('facts') || show('usage')" class="v2-collapse">
      <el-collapse-item v-if="show('facts')" name="facts">
        <template #title>
          事实底稿 · 已核实 {{ view.factCounts.F }} · 低置信 {{ view.factCounts.L }} · 缺口 {{ view.factCounts.G }}
        </template>
        <div v-if="factTally" class="v2-muted">
          公司类数据验证期：累计核对 {{ factTally.checked }} 条，错 {{ factTally.wrong }} 条 · {{ trialLabel(factTally.decision) }}
        </div>
        <div v-for="fact in view.facts" :key="fact.id" class="v2-fact">
          <el-tag size="small" :type="tierType(fact.tier)" class="v2-fact-id">{{ fact.id }}</el-tag>
          <div class="v2-fact-body">
            <div>
              {{ fact.text }}
              <el-tag v-for="badge in fact.badges" :key="badge" size="small" :type="badgeType(badge)" effect="plain" class="v2-badge">{{ badge }}</el-tag>
            </div>
            <div v-if="fact.checkable" class="v2-ledger-mark">
              <el-tag size="small" effect="plain" :type="fact.handCheck ? (fact.handCheck.verdict === 'WRONG' ? 'danger' : 'success') : 'info'">
                {{ fact.handCheck ? fact.handCheck.label : '待核对' }}
              </el-tag>
              <span v-if="fact.handCheck?.note" class="v2-muted">{{ fact.handCheck.note }}</span>
              <el-input v-model="checkNotes[fact.id]" size="small" maxlength="1000" placeholder="备注（可选）：核对了哪份原文" class="v2-ledger-note" />
              <el-checkbox v-model="checkTurned[fact.id]" size="small">错了且改变了结论方向</el-checkbox>
              <el-button size="small" type="success" plain :loading="factCheckLoadingId === fact.id"
                :disabled="Boolean(factCheckLoadingId) && factCheckLoadingId !== fact.id" @click="submitFactCheck(fact, 'CORRECT')">对</el-button>
              <el-button size="small" type="danger" plain :loading="factCheckLoadingId === fact.id"
                :disabled="Boolean(factCheckLoadingId) && factCheckLoadingId !== fact.id" @click="submitFactCheck(fact, 'WRONG')">错</el-button>
              <span v-if="factCheckError?.factId === fact.id" class="v2-solo-error">{{ factCheckError.text }}</span>
            </div>
            <div class="v2-muted">
              <template v-if="fact.periodText">{{ fact.periodText }}<template v-if="fact.sourceText || fact.note"> · </template></template>
              <template v-if="fact.sourceUrl">来源 <a :href="fact.sourceUrl" target="_blank" rel="noopener noreferrer">{{ fact.sourceText }}</a></template>
              <template v-else-if="fact.sourceText">来源 {{ fact.sourceText }}</template>
              <template v-if="fact.note"><template v-if="fact.sourceText"> · </template>{{ fact.note }}</template>
            </div>
          </div>
        </div>
        <div v-if="view.openQuestions.length" class="v2-open">
          仍缺资料：{{ view.openQuestions.join('；') }}
        </div>
      </el-collapse-item>
      <el-collapse-item v-if="show('usage') && view.usage" name="usage">
        <template #title>消耗 · {{ view.usage.totalText }}</template>
        <el-table :data="view.usage.stages" size="small">
          <el-table-column prop="stageLabel" label="环节" />
          <el-table-column prop="calls" label="调用次数" width="100" />
          <el-table-column prop="tokensText" label="tokens" />
          <el-table-column prop="durationText" label="耗时" width="120" />
        </el-table>
      </el-collapse-item>
    </el-collapse>
    </el-tab-pane>

    <!-- 被否定账本：会中被否定或没被采用的证据和论点，同一事实或论点一行，供会后人工核对 -->
    <el-tab-pane v-if="show('ledger') && ledger" name="ledger">
      <template #label>被否定账本 <span class="v2-count">{{ ledger.rows.length }}</span></template>
      <div class="v2-ledger-head">
        <span class="v2-muted">
          证据 {{ ledger.counts.evidence }} 条、论点 {{ ledger.counts.argument }} 条。同一事实或论点合并为一行，按发生顺序列出每一步，最后一步为结论。
          人工核对：已确认否定 {{ ledger.counts.marks.confirmed }}，已恢复 {{ ledger.counts.marks.restored }}，待核对 {{ ledger.counts.marks.unmarked }}<template v-if="!view.finished">（会议结束后才能核对）</template>。
        </span>
        <span class="v2-ledger-actions">
          <el-button size="small" :disabled="!ledger.rows.length" @click="exportLedger('md')">导出 Markdown</el-button>
          <el-button size="small" :disabled="!ledger.rows.length" @click="exportLedger('csv')">导出 CSV</el-button>
        </span>
      </div>
      <el-alert v-if="view.canReview && restoredPrefill" type="warning" :closable="false" class="v2-skipped">
        <div class="v2-ledger-head">
          <span>已恢复 {{ restoredPrefill.count }} 条：可以带着它们发起复议，重开相关子问题。</span>
          <el-button size="small" type="warning" plain @click="useRestored">用已恢复的 {{ restoredPrefill.count }} 条发起复议</el-button>
        </div>
      </el-alert>
      <div v-if="!ledger.rows.length" class="v2-muted">本场会议没有被否定的证据或论点。</div>
      <section v-for="group in ledgerGroups" :key="group.kind" class="v2-section">
        <div class="v2-title">{{ group.kind }} <span class="v2-count">{{ group.rows.length }}</span></div>
        <div v-for="row in group.rows" :key="row.key" class="v2-ledger-row">
          <div class="v2-item-head">
            <el-tag size="small" effect="plain">{{ row.subject }}</el-tag>
            <el-tag size="small" :type="ledgerType(row.by)">{{ row.verdict }}</el-tag>
            <span class="v2-muted">
              {{ row.by }}<template v-if="row.who"> · {{ row.who }}</template>
              <template v-if="row.questionIds.length"> · 影响 {{ row.questionIds.join('、') }}</template>
            </span>
          </div>
          <div v-if="row.claim">{{ row.claim }}</div>
          <div v-if="row.detail" class="v2-muted">{{ row.detail }}</div>
          <div v-if="row.quote" class="v2-quote">原文<template v-if="row.publishedAt">（{{ row.publishedAt }}）</template>：“{{ row.quote }}”</div>
          <div v-if="row.sourceUrl" class="v2-muted">
            出处 <a :href="row.sourceUrl" target="_blank" rel="noopener noreferrer">{{ row.sourceUrl }}</a>
          </div>
          <div class="v2-ledger-mark">
            <el-tag size="small" effect="plain" :type="row.mark ? (row.mark.status === 'RESTORED' ? 'warning' : 'success') : 'info'">
              {{ row.mark ? row.mark.label : '待核对' }}
            </el-tag>
            <span v-if="row.mark?.note" class="v2-muted">{{ row.mark.note }}</span>
            <span v-if="row.markHistory.length > 1" class="v2-muted">（共标记 {{ row.markHistory.length }} 次）</span>
          </div>
          <div v-if="view.finished" class="v2-ledger-mark">
            <el-input v-model="markNotes[row.key]" size="small" maxlength="1000" placeholder="备注（可选）：为什么确认或恢复" class="v2-ledger-note" />
            <el-button size="small" :loading="markLoadingKey === row.key" :disabled="Boolean(markLoadingKey) && markLoadingKey !== row.key"
              @click="submitMark(row, 'CONFIRMED')">确认否定</el-button>
            <el-button size="small" type="warning" plain :loading="markLoadingKey === row.key"
              :disabled="Boolean(markLoadingKey) && markLoadingKey !== row.key" @click="submitMark(row, 'RESTORED')">恢复</el-button>
            <span v-if="markError?.key === row.key" class="v2-solo-error">{{ markError.text }}</span>
          </div>
        </div>
      </section>
      <section v-if="ledger.orphanMarks.length" class="v2-section">
        <div class="v2-title">账本里已没有对应行的核对记录 <span class="v2-count">{{ ledger.orphanMarks.length }}</span></div>
        <div v-for="mark in ledger.orphanMarks" :key="mark.key" class="v2-ledger-row">
          <div class="v2-item-head">
            <el-tag size="small" effect="plain">{{ mark.snapshot?.subject || mark.key }}</el-tag>
            <el-tag size="small" effect="plain" :type="mark.status === 'RESTORED' ? 'warning' : 'success'">{{ mark.label }}</el-tag>
          </div>
          <div v-if="mark.snapshot?.claim">当时内容：{{ mark.snapshot.claim }}</div>
          <div v-if="mark.note" class="v2-muted">{{ mark.note }}</div>
        </div>
      </section>
    </el-tab-pane>
    </el-tabs>
  </el-card>
</template>

<script setup>
import { computed, defineComponent, h, nextTick, reactive, ref, watch } from 'vue'
import { ElTooltip } from 'element-plus'
import { CHALLENGE_TIMING, INTERVENTION_TIMING } from '@/modules/roundtable-v2/runtime/roundtableV2View.mjs'
import { ledgerToCsv, ledgerToMarkdown, reviewPrefill } from '@/modules/roundtable-v2/runtime/rejectedLedger.mjs'

const props = defineProps({
  view: { type: Object, required: true },
  ledger: { type: Object, default: null },
  soloLoading: { type: Boolean, default: false },
  soloError: { type: String, default: '' },
  members: { type: Array, default: () => [] },
  challengeTarget: { type: Object, default: null },
  interveneLoading: { type: Boolean, default: false },
  interveneError: { type: String, default: '' },
  // Bumped by the parent after a successful submission, so the draft is cleared only then.
  interveneVersion: { type: Number, default: 0 },
  reviewLoading: { type: Boolean, default: false },
  reviewError: { type: String, default: '' },
  // The ledger row whose mark is being saved, and the last failure as { key, text }.
  markLoadingKey: { type: String, default: '' },
  markError: { type: Object, default: null },
  factCheckLoadingId: { type: String, default: '' },
  factCheckError: { type: Object, default: null },
  factTally: { type: Object, default: null },
  // Embedded views select parts ('main', 'intervention', 'outcome', 'review', 'solo', 'facts', 'usage', 'ledger').
  // Null shows everything; embedded hides the card header and tab bar.
  parts: { type: Array, default: null },
  embedded: { type: Boolean, default: false }
})
const show = part => !props.parts || props.parts.includes(part)
const emit = defineEmits(['request-solo', 'intervene', 'review', 'ledger-mark', 'fact-check'])

const checkNotes = reactive({})
const checkTurned = reactive({})
watch(() => props.factCheckLoadingId, (now, before) => {
  if (before && !now && props.factCheckError?.factId !== before) {
    delete checkNotes[before]
    delete checkTurned[before]
  }
})

function submitFactCheck(fact, verdict) {
  emit('fact-check', {
    factId: fact.id,
    verdict,
    turnedConclusion: verdict === 'WRONG' && Boolean(checkTurned[fact.id]),
    note: (checkNotes[fact.id] || '').trim()
  })
}

const TRIAL_LABELS = {
  CONTINUE: '继续核对',
  ACCEPT: '已达采纳线，可以关掉验证期',
  STOP: '已达关闭线，公司类数据保持只作线索',
  CAPPED: '到了上限仍未采纳，公司类数据保持只作线索'
}
function trialLabel(decision) {
  return TRIAL_LABELS[decision] || decision
}

// A row's note draft is cleared once its mark saved without an error.
const markNotes = reactive({})
watch(() => props.markLoadingKey, (now, before) => {
  if (before && !now && props.markError?.key !== before) delete markNotes[before]
})

function submitMark(row, status) {
  emit('ledger-mark', {
    key: row.key,
    status,
    note: (markNotes[row.key] || '').trim(),
    snapshot: { kind: row.kind, subject: row.subject, by: row.by, verdict: row.verdict, claim: row.claim }
  })
}

const activeTab = ref(props.parts && props.parts.every(part => part === 'ledger') ? 'ledger' : 'result')
const ledgerGroups = computed(() => ['证据', '论点']
  .map(kind => ({ kind, rows: (props.ledger?.rows || []).filter(row => row.kind === kind) }))
  .filter(group => group.rows.length))

function ledgerType(by) {
  return { 原文核对: 'danger', 审核搜索: 'warning', 质询: 'warning', 议员改选: 'warning', 红队: 'info', 程序: 'info' }[by] || ''
}

// The CSV starts with a byte-order mark so spreadsheet apps read the Chinese text as UTF-8.
function exportLedger(format) {
  const topic = props.view.header?.topic || '会议'
  const text = format === 'csv' ? '﻿' + ledgerToCsv(props.ledger) : ledgerToMarkdown(props.ledger, topic)
  const type = format === 'csv' ? 'text/csv;charset=utf-8' : 'text/markdown;charset=utf-8'
  const link = document.createElement('a')
  link.href = URL.createObjectURL(new Blob([text], { type }))
  link.download = `被否定账本-${topic}.${format}`
  link.click()
  URL.revokeObjectURL(link.href)
}

const reviewDraft = reactive({ questionIds: [], facts: '', source: '' })
watch(() => props.view.reviewOptions, options => {
  if (!reviewDraft.questionIds.length) reviewDraft.questionIds = (options || []).map(option => option.id)
}, { immediate: true })
const canSubmitReview = computed(() => reviewDraft.facts.trim() && reviewDraft.questionIds.length)

function useHint(hint) {
  reviewDraft.facts = reviewDraft.facts.trim() ? `${reviewDraft.facts.trim()}\n${hint.text}` : hint.text
}

const reviewSection = ref(null)
const restoredPrefill = computed(() => reviewPrefill(props.ledger, (props.view.reviewOptions || []).map(option => option.id)))

// Fills the review form from the restored rows (lines already there are not added twice), then shows the form;
// starting the review is still the person's click.
async function useRestored() {
  const prefill = restoredPrefill.value
  const lines = reviewDraft.facts.split('\n').map(line => line.trim()).filter(Boolean)
  reviewDraft.facts = [...lines, ...prefill.facts.filter(line => !lines.includes(line))].join('\n')
  if (prefill.questionIds.length) reviewDraft.questionIds = prefill.questionIds
  if (!reviewDraft.source.trim()) reviewDraft.source = prefill.source
  activeTab.value = 'result'
  await nextTick()
  reviewSection.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

function submitReview() {
  const source = reviewDraft.source.trim()
  emit('review', {
    questionIds: reviewDraft.questionIds,
    facts: reviewDraft.facts.split('\n').map(line => line.trim()).filter(Boolean)
      .map(content => (source ? { content, source } : { content }))
  })
}

const draft = reactive({ type: 'FACT', content: '', source: '', targetMemberId: null })
watch(() => props.challengeTarget, target => {
  if (target) draft.type = 'CHALLENGE'
}, { immediate: true })
const canShowForm = computed(() => props.view.canIntervene || props.challengeTarget?.type === 'CHALLENGE_FACT')
const challengeTargetLabel = computed(() => {
  const selected = props.challengeTarget
  if (!selected) return ''
  if (selected.type === 'CHALLENGE_FACT') return `事实 ${selected.factId}`
  const name = selected.targetName || props.members.find(m => m.id === selected.targetMemberId)?.memberName || '议员'
  const target = selected.target || {}
  const stage = { blind: '盲答', informed: '对照上一版', r1: '第一轮再估', r2: '第二轮再估', 'cross-exam': '质询回应' }[target.stage] || ''
  return `${name} · ${stage}${target.round ? ` · 第 ${target.round} 轮` : ''} · ${target.questionId || ''}`
})
const askableMembers = computed(() => props.members.filter(member => member.role !== 1))
const canSubmit = computed(() => draft.content.trim() && (draft.type !== 'ASK' || draft.targetMemberId)
  && (draft.type !== 'CHALLENGE' || (props.challengeTarget?.type === 'CHALLENGE_FACT' && props.challengeTarget.factId)
    || (props.view.canIntervene && props.challengeTarget?.targetMemberId && props.challengeTarget.target?.quote)))
const placeholder = computed(() => ({
  FACT: '写一条你确认可靠的资料，例如：公司三季度营收同比增长 37%',
  SEARCH: '写一个需要查证的问题，系统会走审核搜索，例如：最新季度出货同比增速是多少？',
  ASK: '写你想问这位议员的问题或质疑，他必须正面回应',
  CHALLENGE: '写明你质疑的理由，例如：这里把框架协议当成了已签订单'
})[draft.type])

function submit() {
  if (!canSubmit.value) return
  const payload = { type: draft.type, content: draft.content.trim() }
  if (draft.type === 'FACT' && draft.source.trim()) payload.source = draft.source.trim()
  if (draft.type === 'ASK') payload.targetMemberId = draft.targetMemberId
  if (draft.type === 'CHALLENGE') {
    const selected = props.challengeTarget
    payload.type = selected.type
    if (selected.type === 'CHALLENGE_FACT') payload.factId = selected.factId
    else {
      payload.targetMemberId = selected.targetMemberId
      payload.target = { ...selected.target }
    }
  }
  emit('intervene', payload)
}

watch(() => props.interveneVersion, () => {
  draft.content = ''
  draft.source = ''
})

function relationType(relation) {
  return ({ same: 'success', different: 'danger', disputed: 'warning', open: 'info' })[relation] || 'info'
}

const factById = computed(() => new Map(props.view.facts.map(fact => [fact.id, fact])))

function tierType(tier) {
  return ({ F: 'success', L: 'warning', G: 'info' })[tier] || 'info'
}

function badgeType(badge) {
  return ({ 低置信: 'warning', 东财单源: 'info', 补证: 'primary', 参照类: 'info', 原文核实: 'success', 原文不支持: 'danger', 事件未找到: 'danger', 核对有争议: 'warning' })[badge] || 'info'
}

// Fact ids in a reason; hovering shows the fact itself so every claim can be checked against the base.
const FactRefs = defineComponent({
  props: { ids: { type: Array, default: () => [] }, facts: { type: Map, required: true } },
  setup(refProps) {
    return () => refProps.ids.map(id => {
      const fact = refProps.facts.get(id)
      return h(ElTooltip, { content: fact ? fact.text : '底稿中没有这条事实', placement: 'top' }, {
        default: () => h('span', { class: ['v2-ref', fact ? 'tier-' + fact.tier : 'missing'] }, id)
      })
    })
  }
})

const MemberReasons = defineComponent({
  props: { members: { type: Array, default: () => [] }, facts: { type: Map, required: true } },
  setup(reasonProps) {
    return () => h('div', { class: 'v2-members' }, reasonProps.members.map(member =>
      h('div', { class: 'v2-member' }, [
        h('strong', `${member.memberName}：`),
        ...member.reasons.flatMap(reason => [
          h('span', reason.text),
          h(FactRefs, { ids: reason.factIds, facts: reasonProps.facts }),
          h('span', '；')
        ]),
        member.falsifier ? h('span', { class: 'v2-muted' }, `证伪信号：${member.falsifier}`) : null
      ])
    ))
  }
})
</script>

<style scoped>
.v2-card { border-radius: 12px; }
.v2-embedded { border: 0; border-radius: 0; }
.v2-embedded :deep(.el-card__body) { padding: 0; }
.v2-embedded :deep(.v2-tabs > .el-tabs__header) { display: none; }
.v2-ledger-head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 8px; }
.v2-ledger-actions { display: flex; gap: 8px; }
.v2-ledger-row { display: flex; flex-direction: column; gap: 4px; padding: 8px 0; border-top: 1px dashed #eef1f6; font-size: 13px; }
.v2-ledger-row:first-of-type { border-top: none; }
.v2-ledger-mark { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; }
.v2-ledger-note { flex: 1 1 220px; max-width: 420px; }
.v2-head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.v2-muted { color: #8492a6; font-size: 12px; }
.v2-skipped { margin-bottom: 12px; }
.v2-progress { display: flex; flex-wrap: wrap; gap: 8px 16px; margin-bottom: 14px; font-size: 13px; color: #8492a6; }
.v2-step.done { color: #3a8f3a; }
.v2-section { padding: 12px 0; border-top: 1px solid #eef1f6; }
.v2-section:first-of-type { border-top: none; padding-top: 0; }
.v2-title { font-weight: 700; color: #1f2d3d; margin-bottom: 8px; }
.v2-count { display: inline-block; min-width: 18px; padding: 0 6px; margin-left: 4px; border-radius: 9px; background: #f0f2f5; color: #606266; font-size: 12px; text-align: center; }
.v2-caption { margin-bottom: 8px; }
.v2-issue { display: flex; flex-wrap: wrap; align-items: baseline; gap: 10px; margin-bottom: 6px; }
.v2-sub-questions { margin: 0; padding-left: 0; list-style: none; display: flex; flex-direction: column; gap: 4px; font-size: 13px; }
.v2-bar-row { display: grid; grid-template-columns: 120px minmax(80px, 1fr) 56px 96px; align-items: center; gap: 8px; font-size: 13px; padding: 2px 0; }
.v2-bar-track { height: 10px; background: #f0f2f5; border-radius: 5px; overflow: hidden; }
.v2-bar-fill { display: block; height: 100%; background: #a0cfff; border-radius: 5px; }
.v2-bar-row.mode .v2-bar-fill { background: #409eff; }
.v2-bar-row.mode .v2-bar-label, .v2-bar-row.mode .v2-bar-value { font-weight: 700; }
.v2-bar-value { text-align: right; }
.v2-pending { margin-top: 8px; }
.v2-intervene { margin-top: 8px; padding-top: 10px; border-top: 1px dashed #eef1f6; display: flex; flex-direction: column; gap: 8px; }
.v2-intervention { font-size: 13px; display: flex; flex-direction: column; gap: 4px; }
.v2-intervene-form { display: flex; flex-direction: column; gap: 8px; }
.v2-intervene-target { width: 200px; }
.v2-intervene-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.v2-timeline { padding-left: 2px; margin-top: 4px; }
.v2-step-title { font-weight: 600; color: #1f2d3d; display: flex; align-items: center; gap: 8px; }
.v2-running { font-size: 12px; font-weight: 400; color: #409eff; }
.v2-process-member { font-size: 13px; margin-top: 6px; }
.v2-process-member summary { cursor: pointer; line-height: 1.7; }
.v2-process-choice { margin: 4px 0 4px 12px; }
.v2-solo-row { padding: 6px 0; font-size: 13px; display: flex; flex-direction: column; align-items: flex-start; gap: 4px; }
.v2-solo-row + .v2-solo-row { border-top: 1px dashed #eef1f6; }
.v2-solo-sides { display: flex; flex-wrap: wrap; gap: 4px 24px; }
.v2-solo-error { margin-top: 6px; font-size: 13px; color: #c45656; }
.v2-judge-head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 4px; }
.v2-judge-table { margin-top: 8px; }
.v2-minority { margin-top: 10px; padding: 8px 12px; background: #fdf6ec; border-radius: 8px; font-size: 13px; }
.v2-minority-head { font-weight: 600; color: #b88230; margin-bottom: 4px; }
.v2-item { padding: 8px 0; display: flex; flex-direction: column; gap: 6px; }
.v2-item + .v2-item { border-top: 1px dashed #eef1f6; }
.v2-item-head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.v2-item-title { font-weight: 600; }
.v2-thin { font-size: 13px; color: #b88230; background: #fdf6ec; border-radius: 6px; padding: 4px 10px; }
.v2-crux { font-size: 13px; background: #f4f4f5; border-radius: 6px; padding: 4px 10px; }
.v2-topup { font-size: 13px; }
.v2-topup-fact { margin-left: 4px; }
.v2-positions { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 280px), 1fr)); gap: 10px; }
.v2-position { border: 1px solid #eef1f6; border-radius: 8px; padding: 8px 10px; }
.v2-position-head { font-weight: 600; margin-bottom: 4px; }
.v2-members { display: flex; flex-direction: column; gap: 4px; font-size: 13px; line-height: 1.6; }
.v2-quote { font-size: 13px; line-height: 1.6; padding: 6px 10px; border-left: 3px solid #a0cfff; background: #f7faff; border-radius: 0 6px 6px 0; white-space: pre-wrap; }
.v2-quote.reply { border-left-color: #c0c4cc; background: #fafafa; }
.v2-red-team .v2-quote { border-left-color: #f89898; background: #fef6f6; }
.v2-change { font-size: 13px; line-height: 1.8; }
.v2-empty, .v2-insufficient, .v2-open { font-size: 13px; color: #8492a6; }
.v2-collapse { margin-top: 8px; }
.v2-fact { display: flex; gap: 8px; padding: 6px 0; font-size: 13px; line-height: 1.5; }
.v2-fact + .v2-fact { border-top: 1px dashed #eef1f6; }
.v2-fact-id { flex-shrink: 0; min-width: 44px; justify-content: center; }
.v2-fact-body { min-width: 0; overflow-wrap: anywhere; }
.v2-badge { margin-left: 4px; }
:deep(.v2-ref) { display: inline-block; margin: 0 2px; padding: 0 4px; border-radius: 4px; font-size: 11px; line-height: 16px; cursor: help; background: #f0f9eb; color: #529b2e; }
:deep(.v2-ref.tier-L) { background: #fdf6ec; color: #b88230; }
:deep(.v2-ref.tier-G), :deep(.v2-ref.missing) { background: #f4f4f5; color: #909399; }
@media (max-width: 640px) {
  .v2-bar-row { grid-template-columns: 96px minmax(60px, 1fr) 48px; }
  .v2-bar-range { display: none; }
}
</style>
