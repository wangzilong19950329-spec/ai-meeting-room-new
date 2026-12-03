# Slice 3b：显式讨论模式与早期页面测试

本轮只新增测试、夹具和本说明，不修改生产代码、依赖或既有测试。后端复用 `CruxSlice1Fixture` 的 H2、MockMvc 和假模型；前端复用现有纯 builder 与真实 SFC/Element Plus SSR 夹具，不启动服务、不访问外网。

## 夹具来源与边界

`paused-research.json` 按用户描述的会议 108 状态重建，不是实际会议导出。问题卡裁自既有 `crux-slice1/issue-card.json`；日期、成员编号和价格缺口为合成数据。包含 MEETING_MODE CRUX、已确认 CARD_GATE、ISSUE_CARD、FACT_BASE 的 G-1 价格缺口、待审查红队和会议详情的暂停原因。

暂停原因采用当前 `RoundtableV2Service.requirePriceOutcome` 的原文：

> CRUX 模式需要可按价格序列判定的结果题 OUTCOME，请确认议题和价格资料后继续

该检查在共享取证后、成员自主研究前发生，主夹具没有 OUTCOME_Q、RESEARCH、ANSWER、RESULT 或调用记录。前端夹具另派生未生成卡、待确认卡、具有已完成及待查问题的研究检查点三种场景。后端读取 JSON 中的记录写入 H2，再通过实际 GET 控制器查看；前端把同一记录投影成 API 的 `{meeting, v2, calls}` 形状。

## 待讨论（已按以下建议写测试）

1. **“字段缺失”与无效字段值。** 建议只有字段不存在时才用旧记录识别；字段存在且不等于精确的 `CRUX`（含 CARD、null、空串、小写、未知值）均不走 CRUX。后端也只认可保存记录中精确的 CRUX，其他情况返回 CARD；显式模式优先于遗留的 drivers/shadowVotes 形状。这样不会把明确 CARD 的会议因残留记录再次误判。
2. **108 的“研究中暂停”。** 当前价格缺口会阻止进入成员自主研究，建议保留这个真实流程位置，不为了展示进度伪造研究记录。主夹具展示问题卡、G-1 和完整暂停原因；另一个有真实 API 形状的研究检查点变体展示已查问题、引用事实和待查问题。
3. **早期状态的提示位置和含义。** 建议复用概览 `notices` 与主持／程序消息展示待确认、暂停和价格缺口，成员研究格及成员频道展示其研究进度；红队“待审查”不是失败。没有答案时不补造未回应、未答复、最终分歧或零分；恢复进行中后忽略残留的 blockedReason。

## 逐项断言与本轮结果

后端 `RoundtableV2DiscussionModeViewIntegrationTest` 共 14 项，全部红；均仅因 GET 缺少 `discussionMode`，没有环境、编译或运行错误。

| 测试方法 | 项数 | 断言 |
| --- | ---: | --- |
| `cruxModeIsVisibleBeforeTheCardInEveryRoomStatus` | 4 | 未开始、进行中、暂停、完成状态，即使没有卡、答案、结果，GET 仍返回 CRUX；不发起模型调用或任务。 |
| `pendingCardGateExposesCruxBeforeEvidenceOrAnswers` | 1 | 待确认问题卡时返回 CRUX，保留卡和 pending gate，未伪造事实或答案。 |
| `pausedPriceGapKeepsCruxModeAndPendingRedTeamOnEveryRead` | 1 | 108 形状暂停状态连续读取仍为 CRUX；G-1、已确认卡、待审查红队不变；没有研究、答案、结果或隐式调用。 |
| `omittedAndExplicitCardRequestsExposeCardWithoutAnOptInRecord` | 2 | 默认创建及显式 CARD 均通过 GET 返回 CARD。 |
| `anyStoredModeOtherThanExactCruxExposesCard` | 5 | 保存模式为 null、CARD、小写 crux、未知值或空串时返回 CARD。 |
| `savedModeWinsOverLegacyCruxShapedResults` | 1 | 同一份旧 CRUX 形状结果不能替代模式记录；无记录时 CARD，写入 CRUX 记录后 CRUX，结果内容不变。 |

前端 `cruxModeView.test.mjs` 共 14 项，2 绿、12 红。下表名称对应文件内的 `test` 名称前缀。

| 测试 | 项数／结果 | 断言 |
| --- | --- | --- |
| `explicit CRUX selects the crux builders on first load` | 4 红 | 无卡、卡确认、研究中、价格缺口暂停四种首次加载都选 CRUX；成员顺序不变，没有伪造箭头、crux 或最终评分。 |
| `explicit CARD is authoritative` | 1 红 | 显式 CARD 压过遗留 CRUX 记录，两 builder 返回 null，不访问 peer 字段。 |
| `a present non-CRUX mode does not invoke the older-backend heuristic` | 4 红 | null、空串、小写、未知值不触发旧启发式。 |
| `only an absent mode retains the legacy answer/result heuristic` | 1 绿 | 旧后端完成 CRUX 仍可识别；旧 CARD 不误判；只有 pending redTeam 不作为 CRUX 证据；null 安全。 |
| `paused overview and host notices retain the card` | 1 红 | 概览和主持频道展示暂停原因、价格缺口与问题卡，红队待审查不冒充失败，无 CARD 残文或 JSON。 |
| `a research checkpoint shows completed evidence` | 1 红 | 成员研究格及结构化频道展示未完成状态、已查问题、F-1 和待查问题。 |
| `a pending card has a gate notice` | 1 红 | 待确认提示可读；恢复运行后不展示过期的暂停原因。 |
| `the pause fixture reconstructs saved mode/gate/card/facts` | 1 绿 | 共享夹具具备所需模式、卡、G-1、待审查红队及暂停原因，不含答案、调用或价格结果题。 |

前端 `cruxModePage.test.mjs` 共 9 项，2 绿、7 红。使用真实 `RoundtableV2CruxPage.vue`；CRUX 场景的 CARD slot 一旦被执行即抛错。

| 测试 | 项数／结果 | 断言 |
| --- | --- | --- |
| `SSR first load chooses CRUX and never evaluates the CARD fallback` | 4 红 | 四种早期场景显示泳道总览和原文对话，绝不执行旧 CARD 内容，也不显示坏掉的红队文字。 |
| `SSR the paused page and host channel explain the price gap` | 1 红 | 页面及切换后的主持频道展示暂停原因、G-1、卡、待审查提示，没有伪造下游失败或评分。 |
| `SSR pending gate and unfinished research are readable` | 1 红 | 待确认提示、成员研究中状态、F-1 和待查问题在页面及对应成员频道可读。 |
| `SSR before a card exists shows a waiting notice` | 1 红 | 尚无问题卡时显示等待／未开始提示。 |
| `SSR explicit CARD preserves the real existing report` | 1 绿 | 显式 CARD 的真实旧报告可见全文不变，且不读取 peer 字段。 |
| `SSR older backends without a mode still render a completed crux` | 1 绿 | 无模式字段的历史 CRUX 仍显示现有 CRUX 页面。 |

## 命令与输出

仓库根目录：

```bash
mvn -o -q test -Dtest='RoundtableV2DiscussionModeViewIntegrationTest,RoundtableV2CruxModeIntegrationTest' > /private/tmp/crux-slice3b-backend-tests.log 2>&1
```

退出码 1，关键输出及 Surefire 类报告：

```text
Tests run: 14, Failures: 14, Errors: 0, Skipped: 0 - RoundtableV2DiscussionModeViewIntegrationTest
expected: <CRUX> but was: <null>
expected: <CARD> but was: <null>
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 - RoundtableV2CruxModeIntegrationTest
[ERROR] Tests run: 24, Failures: 14, Errors: 0, Skipped: 0
```

`frontend/`：

```bash
node --test src/modules/roundtable-v2/runtime/*.test.mjs > /private/tmp/crux-slice3b-frontend-tests.log 2>&1
```

退出码 1，关键输出：

```text
error: 'CRUX must never render the CARD page or its red-team panel'
# tests 244
# pass 225
# fail 19
# cancelled 0
# skipped 0
```

原有前端 221 项和后端模式回归 10 项全部绿。新增 37 项为 4 绿、33 红：后端尚未输出模式字段；前端忽略显式模式、仍按答案／结果识别，导致首次加载退回 CARD。提示内容断言在这个入口错误之后，需实现模式选择后继续验证。没有修改或运行全后端套件。

## 验证边界

SSR 验证真实 CRUX 组件的公开入口与 CARD slot 隔离；纯函数测试覆盖 MeetingDetail 正在调用的 `isCruxView`。本轮不启动浏览器或服务器，不声称验证整页请求时序、实际 108 数据、卡确认按钮操作或像素布局。冻结文件以 `page-tests.sha` 在开始与结束核对，不改动它们。

```bash
shasum -a 256 -c /Users/wangzilong/.aimeeting-room/experiments/astra-dev/logs/page-tests.sha > /private/tmp/crux-slice3b-frozen-after.log
```

开始、结束两次核对均为 86/86 OK，退出码 0。未执行 git 写操作，未修改其他会话文件。
