# Slice 2c 测试阶段报告（2026-12-03）

生产代码零改动；未操作 git 状态；未触碰其他会话文件；没有新依赖、联网、非 H2 数据库或监听端口。新增 9 个 Java 测试/夹具文件、README 和本报告；另按授权给 CruxSlice2bFixture 增加 9 行路由。

## 最终结果

- 后端 **236 项：186 绿 / 50 红，0 errors，0 skipped**。其中旧切片 **178/178 绿**；本轮新增 **58 项：8 绿 / 50 红**。
- 前端既有节点测试 **2/2 绿**。
- 红灯均为预期功能缺口：尚无 reviewer reply 调用及相关 view/账本字段，尚无 peer 调用上限；不是编译、Spring 上下文或夹具运行错误。
- 绿灯为夹具自检、旧会议/CARD 兼容，以及调用数恰好落在边界的既有行为；不代表 2c 已实现。

## 文件与目的

- `CruxSlice2cFixture.java`：复用 2b 实验素材，组装三种答复、确定性局部编号与外部可见断言。
- 下表 8 个测试类：分别锁定对应接口行为。
- `crux-slice2c/README.md`：素材出处、格式/存储建议与 7 项待讨论。
- `crux-slice2c/TEST-REPORT.md`：本轮命令和逐项红绿证据。
- `CruxSlice2bFixture.java:99–107`：唯一获准冻结文件变更，默认答复仍坚持/推理，不改旧断言。

| 类 | 总数 | 绿 | 红 |
| --- | ---: | ---: | ---: |
| `CruxSlice2cFixtureTest` | 2 | 2 | 0 |
| `RoundtableV2PeerReplyIntegrationTest` | 23 | 0 | 23 |
| `RoundtableV2PeerCruxIntegrationTest` | 9 | 1 | 8 |
| `RoundtableV2PeerReplyResumeIntegrationTest` | 4 | 0 | 4 |
| `RoundtableV2PeerCallCeilingIntegrationTest` | 11 | 2 | 9 |
| `RoundtableV2PeerReplyCeilingIntegrationTest` | 5 | 1 | 4 |
| `RoundtableV2PeerZeroCeilingIntegrationTest` | 3 | 2 | 1 |
| `RoundtableV2PeerDefaultCeilingIntegrationTest` | 1 | 0 | 1 |
| `CruxSlice2bReplayFixtureTest` | 5 | 5 | 0 |
| `RoundtableV2PeerReviewIntegrationTest` | 22 | 22 | 0 |
| `RoundtableV2PeerResponseIntegrationTest` | 12 | 12 | 0 |
| `RoundtableV2PeerReestimateIntegrationTest` | 27 | 27 | 0 |
| `RoundtableV2CritiqueLedgerIntegrationTest` | 15 | 15 | 0 |
| `RoundtableV2CruxFlowIntegrationTest` | 49 | 49 | 0 |
| `RoundtableV2CruxModeIntegrationTest` | 10 | 10 | 0 |
| `RoundtableV2CruxAnswerTextIntegrationTest` | 7 | 7 | 0 |
| `RoundtableV2ModelCallIntegrationTest` | 21 | 21 | 0 |
| `SectionedChineseAnswerParserBasisTest` | 10 | 10 | 0 |

## 每个新增测试及断言

### CruxSlice2cFixtureTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `frozen2bDefaultRouteMaintainsReasoningDisputesForEveryLocallyNumberedItem` | 1 | 1 / 0 | 获准的 2b 默认路由逐项返回仍坚持、F-1 理由和推理类型，不伪造预测字段。 |
| `scriptedInsistenceReusesExperimentAndReplyNumbersBelongToTheCurrentPair` | 1 | 1 / 0 | 原实验 009 的坚持理由完整复用；答复只取当前审查者/作者组的目标，使用本组编号。 |

### RoundtableV2PeerReplyIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `noReviewerCallForCleanAcceptedPartiallyAcceptedOrUnansweredItems` | 4 | 0 / 4 | 无意见、承认、部分承认、回应失败不调用答复；收到意见仍需再估，不伪造 reply。 |
| `repliesGroupOnlyOwnInsistedItemsByReviewerAndAuthorWithOriginalAnswerAndVisibleFacts` | 1 | 0 / 1 | 多个作者、成员与外审的坚持按审查者/作者合并；全文、原意见、回应理由与原事实底稿完整，其他意见/私有事实/后加事实不混入；外审身份和原文存储正确。 |
| `reviewerRepliesRunEvenWhenReestimateChangesOutcomeOrFailsTwice` | 2 | 0 / 2 | 再估改变概率或两次解析失败，都不阻断审查者撤回及目标改为经审查成立。 |
| `externalReviewerReply401IsDurableUnrepliedAndDoesNotPauseOrSuppressMemberReply` | 1 | 0 / 1 | 外审答复 401 记录失败原因和未答复，成员答复仍执行，会议不暂停、不产生预测 crux。 |
| `oneRewriteNamesEveryMissingDuplicateUnknownNumberAndInvalidPartThenStoresItsParent` | 1 | 0 / 1 | 一次重写同时诊断缺项、重复、未知编号、非法立场/理由/类型和预测缺字段；保留两次原文，parentCallId 指向首答。 |
| `twiceInvalidReplyMarksWholePairUnrepliedAndKeepsRawFailureWithoutCreatingCrux` | 14 | 0 / 14 | 14 种无效答复：缺项、重复、未知号、立场、理由、无事实、不可见事实、缺类型/非法类型、缺可观察量/预测/判定数据/发布方/日期；两次失败整组未答复，保留诊断和原文，不从无效答复提取撤回或 crux。 |

### RoundtableV2PeerCruxIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `withdrawalsPredictionsFactsAndReasoningHaveDistinctDurableLedgerAndViewConsequences` | 1 | 0 / 1 | 撤回保留历史账本但恢复成立；驱动/O 的互斥预测保存双方预测和判定数据；事实口径只入 sourceChecks，推理只留最终分歧；移除调用日志后冷 view 仍保留全部结果且不发新调用。 |
| `completedSlice2bMeetingDoesNotInventUnrepliedRowsOrNewSections` | 1 | 1 / 0 | 直接植入已完成 2b 的记录形状；冷 view 不补造答复/crux/sourceChecks，不补跑调用，旧最终分歧仍可查看。 |
| `classUsesAllActiveCritiquesAndDoesNotLetWithdrawalEraseOtherReviewers` | 7 | 0 / 7 | 7 种组合验证撤回、承认、部分承认、仍坚持、未答复的分类优先级；一人撤回不能抹掉另一人的有效质疑。 |

### RoundtableV2PeerReplyResumeIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `coldResumeKeepsSucceededRepliesNumberingAndLedgerIdenticalToAnUninterruptedRun` | 4 | 0 / 4 | 首次答复/重写分别在暂停和成员 401 后冷恢复；成功成员及外审调用不重复、输入与编号不变、重写 parent 保留、最终账本/crux/sourceChecks/result 与未中断运行相同。 |

### RoundtableV2PeerCallCeilingIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `ceilingInMiddleOfResponsesPersistsUnansweredBlindFallbackAndUnrepliedWorkWithoutPause` | 1 | 0 / 1 | 预算 7 在第一个回应后耗尽，剩余回应未回应、再估回盲答、已坚持项答复未答复；记录超限原因，不暂停。 |
| `transientFailureAtLastSlotCannotSneakAnAutomaticRetryPastTheCeiling` | 1 | 0 / 1 | 最后一次调用返回 503，自动重试也不能越过上限；本项及后续项记录超限，会议继续结束。 |
| `budgetBelongsToEachMeetingAndDoesNotCountBlindShadowOrResearchCalls` | 1 | 0 / 1 | 每场独立计数；同一服务顺序跑两场各可用 7 次，研究/盲答/影子投票不占 peer 预算。 |
| `reviewRewritesFailuresAndProviderRetriesAllConsumeBudget` | 3 | 2 / 1 | 审查重写、外审 401、自动 503 重试都计数；被预算跳过的审查可查看。rewrite 和 transient-retry 恰好共 7 次，是当前实现也应通过的边界正例。 |
| `responseAndReestimateRewritesUseTheSameSharedBudget` | 2 | 0 / 2 | 回应、再估的重写都占同一 7 次预算；不能在后续阶段重置预算；已发送重写保留 parentCallId。 |
| `coldResumeCountsPriorEpochAttemptsAndKeepsSucceededCalls` | 2 | 0 / 2 | 暂停或成员失败后冷恢复，成功/失败旧调用都计入总预算；新 runEpoch 不补额度，不重复成功调用。 |
| `lastAllowedResponseCanSucceedButItsRequiredRewriteCannotExceedCeiling` | 1 | 0 / 1 | 最后一个额度已返回无效回应时，既不能重写也不能继续其他作者；保留原文、超限原因和未回应。 |

### RoundtableV2PeerReplyCeilingIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `exactCeilingAllowsTheLastReestimateRewriteToSucceed` | 1 | 1 / 0 | 第 12 次调用恰好是有效再估重写时应正常接受；上限是包含边界，不提前一格截断。 |
| `ceilingInReplyStageKeepsCompletedRepliesAndRecordsEveryRemainingPairWithoutCalling` | 2 | 0 / 2 | 预算 12 在答复阶段中途耗尽，成功撤回保留、剩余每组未答复；需要重写时也不能超额，原始失败文本仍可检查，重跑已结束会议不增加调用。 |
| `blockedReestimateRewritePreservesFirstValidAnswerOrFallsBackWhenNothingParsed` | 2 | 0 / 2 | 首次再估解析有效但残差过大、预算禁止重写时，保留首次答案/影响并标未说明理由计入 pooled；首次无法解析才回盲答，两种情况都保留超限原因。 |

### RoundtableV2PeerZeroCeilingIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `cardMeetingsIgnoreReplyProtocolAndCeilingAndKeepTheirExactPrompts` | 2 | 2 / 0 | CARD 和默认 CARD 在零预算与 externalReviewerModelTypes 设置下仍保持原 research/divergence 提示全文，不调用 peer、不增加新 sections。 |
| `zeroBudgetSkipsEveryReviewAsUnreviewedButKeepsBlindAndShadowCallsAndFinishes` | 1 | 0 / 1 | 0 预算下所有成员/外审审查都记录超限，15 个目标未审；盲答、影子仍执行，无意见作者沿用盲答，会议完成。 |

### RoundtableV2PeerDefaultCeilingIntegrationTest

| 方法 | 参数化次数 | 绿 / 红 | 核心断言 |
| --- | ---: | ---: | --- |
| `omittedSettingAllowsExactlySixtyPeerCallsIncludingReplyRewritesThenFinishes` | 1 | 0 / 1 | 未设置预算，5 人环形加 4 外审产生超过 60 次所需工作；恰好 60 次后停止，已完成答复重写保留，其余组超限未答复，会议完成。 |

## 精确命令与关键输出

仓库根目录（退出码 1：预期红灯）：

```bash
mvn -o -q test -Dtest='CruxSlice2cFixtureTest,RoundtableV2PeerReplyIntegrationTest,RoundtableV2PeerCruxIntegrationTest,RoundtableV2PeerReplyResumeIntegrationTest,RoundtableV2PeerCallCeilingIntegrationTest,RoundtableV2PeerReplyCeilingIntegrationTest,RoundtableV2PeerZeroCeilingIntegrationTest,RoundtableV2PeerDefaultCeilingIntegrationTest,CruxSlice2bReplayFixtureTest,RoundtableV2PeerReviewIntegrationTest,RoundtableV2PeerResponseIntegrationTest,RoundtableV2PeerReestimateIntegrationTest,RoundtableV2CritiqueLedgerIntegrationTest,RoundtableV2CruxFlowIntegrationTest,RoundtableV2CruxModeIntegrationTest,RoundtableV2CruxAnswerTextIntegrationTest,RoundtableV2ModelCallIntegrationTest,SectionedChineseAnswerParserBasisTest' > /private/tmp/crux-slice2c-tests-final.log 2>&1
```

首次运行使用完全相同的类列表，日志为 `/private/tmp/crux-slice2c-tests.log`；最终运行含补充的 2 个再估超限分支，以以上最终日志为准。

最终 Maven 摘要：

```text
[ERROR] Tests run: 236, Failures: 50, Errors: 0, Skipped: 0
```

代表性红灯（Surefire 原文）：

```text
repliesGroupOnlyOwnInsistedItemsByReviewerAndAuthorWithOriginalAnswerAndVisibleFacts: one call per reviewer/author pair, not per critique ==> expected: <4> but was: <0>
ceilingInMiddleOfResponsesPersistsUnansweredBlindFallbackAndUnrepliedWorkWithoutPause: expected: <7> but was: <12>
omittedSettingAllowsExactlySixtyPeerCallsIncludingReplyRewritesThenFinishes: default setting is sixty provider attempts per meeting ==> expected: <60> but was: <40>
```

在 `frontend/` 执行（退出码 0）：

```bash
node --test src/modules/roundtable-v2/runtime/cruxSlice1View.test.mjs
```

```text
# tests 2
# pass 2
# fail 0
```

前端分别断言：旧 CRUX 结果仍展示 outcome 且无 cross-exams/final answers；私有影子投票不进入可见结论或盲答题卡选择。

## 冻结清单和精确 diff

仓库根目录：

```bash
shasum -a 256 -c ~/.aimeeting-room/experiments/astra-dev/logs/review-tests.sha
```

修改前 34/34 OK；修改后 33 OK，唯一 FAILED 是本轮获准修改的 `CruxSlice2bFixture.java`。没有修改清单文件。

```diff
@@ -96,6 +96,15 @@
             case RESPONSE_REWRITE: return responseReply(call);
             case ESTIMATE:
             case ESTIMATE_REWRITE: return estimateReply(call);
+            case "crux-peer-reply":
+            case "crux-peer-reply-rewrite": {
+                Matcher numbers = Pattern.compile("答复 (\\d+)").matcher(call.prompt);
+                Map<String, String> replies = new LinkedHashMap<>();
+                while (numbers.find()) replies.put(numbers.group(1), "【答复 " + numbers.group(1)
+                        + "】仍坚持\n理由：F-1只确定起点，推理上的不同解释仍存在。\n分歧类型：推理");
+                assertFalse(replies.isEmpty(), "reply prompt must number its items");
+                return String.join("\n\n", replies.values());
+            }
             default: return defaultReply(call);
```

## 待讨论

完整建议与采用这些建议的测试见 [README](README.md#待讨论本轮测试采用的建议)。重点需要确认：

1. 自由文本预测的互斥由提示约束，程序按本轮第 3 条完整字段入账；本刀不新增语义判定模型。
2. `crux-peer-reply` 阶段、局部 `答复 n（target）` 编号和新增 JSON 字段形状（O 的 authorPrediction 存五档概率对象）。
3. 两次校验失败整组未答复；预测判定数据须有数据名称、发布方、日期。
4. 上限按 provider 尝试累计，含失败、自动重试及旧 epoch；0 为零预算。
5. 重写被预算拦截时，首次有效再估仍保留并标未说明理由；从未有效才回盲答。
6. 不固定答复与再估的相对次序；旧已完成会议不补造新记录。

按本轮 H2-only 和不调用服务的约束，未执行会话 SQLite 索引/本地摘要服务命令。本轮为测试新增，没有生产修复声明或 shadow fix 记录。
