# Slice 2d 测试阶段报告

仅新增 `src/test/java/.../service/` 下 6 个 Java 文件和 `src/test/resources/crux-slice2d/` 下 3 个文件。文件及用途见 [README](README.md#新文件与测试入口)。生产代码、冻结测试和其他会话文件未修改；旧夹具改动 **0 行**；无 git 写操作。

## 最终结果

- 后端：272 项，**240 绿 / 32 红 / 0 error / 0 skip**，退出码 1。
- 新增 2d：36 项，**4 绿 / 32 红**。通过的是两项夹具自检和两个 CARD 参数例。
- 冻结后端：**236 / 236 绿**（slice 0/1/2a/2b/2c）。
- 前端：**2 / 2 绿**。
- `reply-tests.sha`：**45 / 45 OK**，退出码 0。

红例均为尚未实现的行为断言：创建字段未保存、红队 stage 调用数为 0、无红队账本项、redTeam view 为空。没有编译错误、夹具运行错误或冻结回归失败。大多数红例停在入口断言，后续断言是实现阶段需要满足的契约，不声称本轮已经验证通过。

## 新测试逐项断言

| 类 / 方法 | 断言 | 绿 / 红 |
| --- | --- | --- |
| `CruxSlice2dFixtureTest` / `ordinaryReviewScriptDoesNotAccidentallyEmitRedTeamCritiques` | 同模型普通外审仍返回五个没问题，夹具不把红队质疑混入外审。 | 1 / 0 |
| `CruxSlice2dFixtureTest` / `fixtureReusesBlindPredictionsAndKeepsTwoSameTargetOpinionsDistinct` | 复用实验盲答；同一 O 的双意见保持独立；承认／部分承认保留／坚持；影响只覆盖接受项；答复重新编号。 | 1 / 0 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `nonMember401IsRecordedAndOrdinaryPeerDeliberationStillFinishes` | 红队 401 作为非成员失败入账、不重写、不暂停；普通成员质疑继续回应与再估。 | 0 / 1 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `reviewSeesWholeBlindAnswersBlindPoolAndSharedFactsAndChallengesBothDirections` | 一次整组红队在既有审查后、回应前；完整盲答、真实目标、共享 F/L/G 和盲答 pooled；中性身份、双向提示；排除额外私有研究；原文与解析块持久化。 | 0 / 1 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `rewriteNamesAllProblemsAndTwoInvalidAttemptsAreFailedWithoutSalvagingCritiques` | 同时缺居中、只有一位议员、坏类型；一次列全诊断；二次失败不投递任何局部有效意见，保留两次原文和原因，会议结束。 | 0 / 1 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `omittedOrBlankModelRecordsUnconfiguredAndMakesNoNewCalls` | 省略、空串、空白归一为空；view 标未设红队；只有原来的 6 次审查。 | 0 / 3 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `twoCleanOutcomeBlocksAndNoSharedJudgmentsAreValidWithoutDownstreamCalls` | 允许前言、CRLF、两个没问题块和零共同块；不重写、不回应、不再估、不答复。 | 0 / 1 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `invalidBlocksAreDiagnosedAndRewrittenOnceWithLinkedStoredAttempts` | 10 种缺失／重复／未知／无效情形各重写一次：缺居中、重复结果块、重复共同块、未知块、单成员、未知目标、重复目标、坏结论、坏类型、缺说明；诊断必须在纠错正文中；双原文和 parentCallId 保留。 | 0 / 10 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `cardIgnoresConfigurationAndPreservesLegacyPrompts` | 省略模式及 CARD 均忽略红队字段；逐字核对原研究和分歧提示；不调用红队模型。 | 2 / 0 |
| `RoundtableV2RedTeamReviewIntegrationTest` / `configurationPersistsWithoutAddingASeatOrReplacingAnExternalReviewer` | 创建字段持久化到 MEETING_MODE；允许与外审同模型；席位、盲答和影子投票仍各 3；普通外审不被替换。 | 0 / 1 |
| `RoundtableV2RedTeamDeliveryIntegrationTest` / `sameProviderKeepsExternalAndRedTeamRolesSeparateForTheSameAuthorAndTarget` | 同一模型、同一作者和目标的普通外审与红队各答复一次且只见自己的质疑；普通撤回不能撤销红队预测分歧。 | 0 / 1 |
| `RoundtableV2RedTeamDeliveryIntegrationTest` / `onlyProblemBlocksAreDeliveredAndAcceptedChangesEnterFinalPool` | 只有有问题块投递；接受意见使每位 C 减 3 点、D 加 3 点；盲答 pooled 保持，final/outcome 更新。 | 0 / 1 |
| `RoundtableV2RedTeamDeliveryIntegrationTest` / `redTeamRepliesUseExistingWithdrawalSourceCheckAndFailureRules` | 4 分支：撤回→成立；事实口径→sourceChecks；两次缺可观察量→未答复；答复 401→未答复且继续；来源块可追溯。 | 0 / 4 |
| `RoundtableV2RedTeamDeliveryIntegrationTest` / `expandedCritiquesStayAnonymousAndDistinctThroughResponsesEstimatesLedgerAndPredictionCrux` | 三人获得 8 条意见、3 次回应和再估；双 O 不合并；匿名编号、保留、变化、分类和来源；红队答复仅坚持项；预测 crux 全字段；删原始调用历史后冷 view 仍一致。 | 0 / 1 |
| `RoundtableV2RedTeamDeliveryIntegrationTest` / `multipleSharedBlocksMayReferenceExistingOutcomeAndDriverTargetsAcrossMembers` | 两个共同判断块可指向跨议员的已有 O/D；各目标独立投递、形成四行账本；未涉及的 O 不被质疑。 | 0 / 1 |
| `RoundtableV2RedTeamResumeIntegrationTest` / `coldResumeReusesSuccessfulRedAttemptsAndPreservesDeliveryNumbersAndFinalLedger` | 分别暂停在红队首答、红队重写、红队答复；冷服务恢复不重复成功调用，prompt/编号/raw 完全一致，旧调用行不变，新 epoch 正确，账本／分类／crux／结果与不中断同场回放一致，结束重跑幂等。 | 0 / 3 |
| `RoundtableV2RedTeamCeilingIntegrationTest` / `blockedRedRewriteKeepsFirstRawTextAndDoesNotDeliverPartialBlocks` | 第 7 次红队缺居中；重写被上限挡住，保留首原文及超限原因，不捞取局部意见。 | 0 / 1 |
| `RoundtableV2RedTeamCeilingIntegrationTest` / `redCallConsumesTheLastSlotAndAllExpandedResponsesBecomeUnanswered` | 第 7 次为成功红队；8 条意见仍入账；回应未调用而标未回应，再估全部回盲答，继续结束。 | 0 / 1 |
| `RoundtableV2RedTeamCeilingIntegrationTest` / `ceilingBeforeRedCallRecordsSkippedWorkWithoutAPhantomProviderAttempt` | 6 次审查加 1 次普通重写先耗尽 7 次；红队不调用但记录超限，无虚假调用行，既有成立分类保持。 | 0 / 1 |

## 冻结类结果

| 类 | 通过 / 总数 |
| --- | --- |
| `CruxSlice2cFixtureTest` | 2 / 2 |
| `RoundtableV2PeerReplyIntegrationTest` | 23 / 23 |
| `RoundtableV2PeerCruxIntegrationTest` | 9 / 9 |
| `RoundtableV2PeerReplyResumeIntegrationTest` | 4 / 4 |
| `RoundtableV2PeerCallCeilingIntegrationTest` | 11 / 11 |
| `RoundtableV2PeerReplyCeilingIntegrationTest` | 5 / 5 |
| `RoundtableV2PeerZeroCeilingIntegrationTest` | 3 / 3 |
| `RoundtableV2PeerDefaultCeilingIntegrationTest` | 1 / 1 |
| `CruxSlice2bReplayFixtureTest` | 5 / 5 |
| `RoundtableV2PeerReviewIntegrationTest` | 22 / 22 |
| `RoundtableV2PeerResponseIntegrationTest` | 12 / 12 |
| `RoundtableV2PeerReestimateIntegrationTest` | 27 / 27 |
| `RoundtableV2CritiqueLedgerIntegrationTest` | 15 / 15 |
| `RoundtableV2CruxFlowIntegrationTest` | 49 / 49 |
| `RoundtableV2CruxModeIntegrationTest` | 10 / 10 |
| `RoundtableV2CruxAnswerTextIntegrationTest` | 7 / 7 |
| `RoundtableV2ModelCallIntegrationTest` | 21 / 21 |
| `SectionedChineseAnswerParserBasisTest` | 10 / 10 |

## 实际运行的命令与输出

最终后端组合，在仓库根目录：

```bash
mvn -o -q test -Dtest='CruxSlice2dFixtureTest,RoundtableV2RedTeamReviewIntegrationTest,RoundtableV2RedTeamDeliveryIntegrationTest,RoundtableV2RedTeamResumeIntegrationTest,RoundtableV2RedTeamCeilingIntegrationTest,CruxSlice2cFixtureTest,RoundtableV2PeerReplyIntegrationTest,RoundtableV2PeerCruxIntegrationTest,RoundtableV2PeerReplyResumeIntegrationTest,RoundtableV2PeerCallCeilingIntegrationTest,RoundtableV2PeerReplyCeilingIntegrationTest,RoundtableV2PeerZeroCeilingIntegrationTest,RoundtableV2PeerDefaultCeilingIntegrationTest,CruxSlice2bReplayFixtureTest,RoundtableV2PeerReviewIntegrationTest,RoundtableV2PeerResponseIntegrationTest,RoundtableV2PeerReestimateIntegrationTest,RoundtableV2CritiqueLedgerIntegrationTest,RoundtableV2CruxFlowIntegrationTest,RoundtableV2CruxModeIntegrationTest,RoundtableV2CruxAnswerTextIntegrationTest,RoundtableV2ModelCallIntegrationTest,SectionedChineseAnswerParserBasisTest' > /private/tmp/crux-slice2d-tests.log 2>&1
```

```text
[ERROR] Tests run: 272, Failures: 32, Errors: 0, Skipped: 0
```

首次新增类检查命令（补充重复共同块和 O/D 范围两个用例前，34 项，4 绿 / 30 红 / 0 error）：

```bash
mvn -o -q test -Dtest='CruxSlice2dFixtureTest,RoundtableV2RedTeamReviewIntegrationTest,RoundtableV2RedTeamDeliveryIntegrationTest,RoundtableV2RedTeamResumeIntegrationTest,RoundtableV2RedTeamCeilingIntegrationTest' > /private/tmp/crux-slice2d-new-tests.log 2>&1
```

同一最终组合命令另跑过一次补充前的版本，270 项、240 绿 / 30 红；上面的最终日志是补充后的重跑结果。

前端，在 `frontend/`：

```bash
node --test src/modules/roundtable-v2/runtime/cruxSlice1View.test.mjs
```

```text
# tests 2
# pass 2
# fail 0
```

冻结校验，在仓库根目录：

```bash
shasum -a 256 -c ~/.aimeeting-room/experiments/astra-dev/logs/reply-tests.sha
```

45 行均为 `OK`，其中包括：

```text
src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java: OK
src/test/java/com/aimeeting/room/service/CruxSlice2bFixture.java: OK
src/test/java/com/aimeeting/room/service/CruxSlice2cFixture.java: OK
src/test/java/com/aimeeting/room/service/RoundtableV2PeerReplyIntegrationTest.java: OK
src/test/resources/crux-slice2c/TEST-REPORT.md: OK
```

还运行了只读 `git diff --check`，退出码 0。没有启动完整应用或调用真实模型；测试使用 H2、进程内 MockMvc 和受控假模型，不绑定端口。

## 待讨论与边界

[README 的八项建议](README.md#待讨论本轮按以下建议编写测试)覆盖阶段次序、view/输入形状、同模型双角色、块来源传播、整份失败规则、共享事实边界、语义判定边界，以及共同目标允许已有 O/D。建议均已写成测试，等待审核者确认，未修改生产实现迁就这些建议。

会话索引／摘要钩子未执行：它会写 H2 之外的 SQLite 并访问本地摘要服务，与本轮数据库／服务限制冲突。
