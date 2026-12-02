# Slice 2b tests phase round 2 报告

本轮只修改测试和 fixture 契约报告；按明确授权最小修改两个 slice 1 文件，其余冻结测试保持原文。未修改生产代码或其他会话文件，未执行改变 git 状态的命令。未加依赖、未联网、未启动服务器；运行使用 H2 与 fake models。

## 文件

- `src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java`：默认审查路由逐目标返回没问题，精确 diff 见下文。
- `src/test/java/com/aimeeting/room/service/RoundtableV2CruxFlowIntegrationTest.java`：仅两行阶段集合加入审查。
- `src/test/java/com/aimeeting/room/service/CruxSlice2bFixture.java`：创建字段改为 `externalReviewerModelTypes`。
- `src/test/java/com/aimeeting/room/service/CruxSlice2bReplayFixtureTest.java`：沿用 round 1，本轮未改。
- `src/test/java/com/aimeeting/room/service/RoundtableV2PeerReviewIntegrationTest.java`。
- `src/test/java/com/aimeeting/room/service/RoundtableV2PeerResponseIntegrationTest.java`。
- `src/test/java/com/aimeeting/room/service/RoundtableV2PeerReestimateIntegrationTest.java`。
- `src/test/java/com/aimeeting/room/service/RoundtableV2CritiqueLedgerIntegrationTest.java`。
- `src/test/resources/crux-slice2b/subtle-replay.json`：沿用 round 1 的实验原文与校验值，本轮未改。
- 同目录 `README.md`：来源与九项已确认契约；`TEST-REPORT.md`：本报告。

Round 2 实际更新 9 个文件：两个 slice 1 文件、2b fixture、review/response/reestimate/ledger 四个测试类、README 和本报告。

## 命令及相关原始输出

工作目录：仓库根目录。原指定集合覆盖所有本轮修改的测试类，另加 slice 0 调用存储与 slice 2a parser 回归：

```bash
mvn -o -q test -Dtest='CruxSlice2bReplayFixtureTest,RoundtableV2PeerReviewIntegrationTest,RoundtableV2PeerResponseIntegrationTest,RoundtableV2PeerReestimateIntegrationTest,RoundtableV2CritiqueLedgerIntegrationTest,RoundtableV2CruxFlowIntegrationTest,RoundtableV2CruxModeIntegrationTest,RoundtableV2CruxAnswerTextIntegrationTest,RoundtableV2ModelCallIntegrationTest,SectionedChineseAnswerParserBasisTest' > /private/tmp/crux-slice2b-round2-tests.log 2>&1
```

相关原始输出（退出码 1）：

```text
[ERROR] Tests run: 49, Failures: 2, Errors: 0, Skipped: 0, Time elapsed: 2.907 s <<< FAILURE! - in com.aimeeting.room.service.RoundtableV2CruxFlowIntegrationTest
[ERROR]   RoundtableV2CruxFlowIntegrationTest.nearIdenticalReplayFinishesWithoutCruxesAndKeepsPooledOutcomePageAndScoringContracts:402 expected: <[shadow-card-vote, crux-blind-answer, crux-peer-review, research_plan]> but was: <[research_plan, crux-blind-answer, shadow-card-vote]>
[ERROR]   RoundtableV2CruxFlowIntegrationTest.shadowVotesWaitForAllBlindAnswersStayPrivateAndCannotCreateDisputes:333 expected: <[shadow-card-vote, crux-blind-answer, crux-peer-review, research_plan]> but was: <[research_plan, crux-blind-answer, shadow-card-vote]>
[ERROR]   RoundtableV2PeerReestimateIntegrationTest.malformedResidualRewriteKeepsFirstValidEstimateAndMarksItsUnexplainedOutcome:44 expected: <1> but was: <0>
[ERROR]   RoundtableV2PeerResponseIntegrationTest.unansweredCritiqueTakesPrecedenceOverACleanReviewAndDiscardsTheInvalidResponse:139 expected: <2> but was: <0>
[ERROR] Tests run: 178, Failures: 75, Errors: 0, Skipped: 0
[ERROR] Failed to execute goal org.apache.maven.plugins:maven-surefire-plugin:2.22.2:test (default-test) on project ai-meeting-room: There are test failures.
```

| 类 | 运行 | 绿 | 红 | Errors |
|---|---:|---:|---:|---:|
| CruxSlice2bReplayFixtureTest | 5 | 5 | 0 | 0 |
| RoundtableV2PeerReviewIntegrationTest | 22 | 0 | 22 | 0 |
| RoundtableV2PeerResponseIntegrationTest | 12 | 0 | 12 | 0 |
| RoundtableV2PeerReestimateIntegrationTest | 27 | 0 | 27 | 0 |
| RoundtableV2CritiqueLedgerIntegrationTest | 15 | 3 | 12 | 0 |
| RoundtableV2CruxFlowIntegrationTest | 49 | 47 | 2 | 0 |
| RoundtableV2CruxModeIntegrationTest | 10 | 10 | 0 | 0 |
| RoundtableV2CruxAnswerTextIntegrationTest | 7 | 7 | 0 | 0 |
| RoundtableV2ModelCallIntegrationTest | 21 | 21 | 0 | 0 |
| SectionedChineseAnswerParserBasisTest | 10 | 10 | 0 | 0 |

**后端合计：178 次，103 绿、75 红、0 errors、0 skipped。** 2b 共 81 次，8 绿、73 红；授权修改的两条 slice 1 用例为红，其余后端冻结 95 次全绿。

原指定 8 类集合本轮为 147 次，72 绿、75 红；额外两个冻结类共 31 次全绿。

红因：创建字段未存储；现有 CRUX 在 shadow 后结束，新三阶段调用数为 0；view 缺 peerReviews/peerReestimates/critiqueLedger；RESULT 缺双 pooled。两条授权修改的 slice 1 测试明确要求审查阶段，当前因此为红，其他断言未弱化。新失败/恢复规则的后续断言仍被前面的功能缺失挡住，不能宣称未来实现已验证。

前端工作目录 `frontend/`，补跑 slice 1 冻结 view 契约：

```bash
node --test src/modules/roundtable-v2/runtime/cruxSlice1View.test.mjs
```

相关原始输出（退出码 0）：

```text
ok 1 - a completed CRUX slice 1 result displays the outcome without cross-exams or final answers
ok 2 - private shadow selections cannot become conclusions or visible blind card choices
# tests 2
# pass 2
# fail 0
# skipped 0
```

前者断言旧 CRUX view 的 pooled 展示、零 cross-exams/结论/争议、驱动与影子票输入不变；后者断言跳过作者正常展示、影子选票不泄露为公开答案或结论。

**前后端总计 180 次，105 绿、75 红；除两条已授权更新的 slice 1 用例外，其余冻结测试 97 次全部绿。**

## 每项测试及断言

参数化方法合并为一行，括号内为实际执行次数。

### CruxSlice2bReplayFixtureTest

| 测试 | 断言 | 结果 |
|---|---|---|
| `modifiedBlindFixturesPreserveReasoningAndParseWithTheFrozenBlindContract` (3) | 三份 modified blind 均可由原盲答 parser 解析，分布、reason、basis 不丢失，H1/H2 埋错保留。 | 3 绿 / 0 红 |
| `allTwelveExperimentCallsRetainTheirExactPromptsSystemsAndRawReplies` (1) | 001–012 的 system/prompt/raw_reply_text SHA-256 完整；保留部分承认、保留与坚持原文。 | 1 绿 / 0 红 |
| `scriptedRepliesExercisePartialAcceptanceInsistenceAndNonDuplicatedPointChanges` (1) | fake 回应含部分承认和坚持；影响去重合并；M2/M3 最终值为 4/25/42/24/5。 | 1 绿 / 0 红 |

### RoundtableV2PeerReviewIntegrationTest

| 测试 | 断言 | 结果 |
|---|---|---|
| `createDefaultsToNoExternalReviewersAndPersistsRequestedModelsWithoutAddingSeats` (1) | externalReviewerModelTypes 默认空；指定模型存入 MEETING_MODE，不增席位或提前调用模型。 | 0 绿 / 1 红 |
| `independentReviewerSuccessAnd401AreStoredWithoutSeatsAnswersVotesOrPause` (1) | 两个非议员分别审每位作者；成功意见送作者；401 失败逐次存储及展示原因，memberId=null，不暂停、不答题投票。 | 0 绿 / 1 红 |
| `allSixUnabridgedExperimentReviewsParseWithoutRewriteAndReachTheirAuthors` (1) | 六份完整实验审查首次解析通过；14 条质疑发给三位作者并进入账本；所有调用存储。 | 0 绿 / 1 红 |
| `oldAnswersWithoutRawTextAreRebuiltFromAvailableFieldsWithoutChangingStoredAnswers` (1) | 无 rawText 的旧答案按已存字段重建，缺 basis 不杜撰，原 ANSWER 不变且无重做盲答。 | 0 绿 / 1 红 |
| `everyAllowedProblemTypeIsAcceptedAndCleanTargetsNeedNoExplanation` (6) | 六种问题类型全部接受；没问题项可省说明；不触发重写。 | 0 绿 / 6 红 |
| `reviewUsesWholeAcceptedRawTextAndAuthorsVisibleFactsInsteadOfReviewersPrivateFacts` (1) | 全文含 CRLF 原样入 prompt；审查者看到作者私有事实，不看到自己的额外事实；保留实验指令；非议员系统提示无 persona。 | 0 绿 / 1 红 |
| `oneRewriteReportsEveryMissingDuplicateUnknownTargetAndBadConclusionAndType` (1) | 一次重写同时列出缺失、重复、未知目标及坏结论/类型，成功采纳并链接原始调用。 | 0 绿 / 1 红 |
| `everyAuthorGetsAllPeersOrExactlyTheNextTwoRingReviewersAfterShadowVotes` (4) | 2/3 人全互审、4/5 人 i+1/i+2 环形；不自审、不重复；所有 shadow 之后才审查；每次调用存储。 | 0 绿 / 4 红 |
| `invalidReviewAfterOneRewriteIsVisibleSkippedAndCannotClassifyOrEnterTheLedger` (6) | 六类审查缺陷二次失败后可见原因和原文，跳过整份审查；无成功审查的目标为未审；不造账本。 | 0 绿 / 6 红 |

### RoundtableV2PeerResponseIntegrationTest

| 测试 | 断言 | 结果 |
|---|---|---|
| `failedResponsesLeaveEveryItemUnansweredButStillRequireReestimate` (8) | 缺失/重复/未知编号、坏选项、缺理由/事实、部分承认缺保留或空保留共八种；二次失败全标未回应，仍必须再估且无影响。 | 0 绿 / 8 红 |
| `unansweredCritiqueTakesPrecedenceOverACleanReviewAndDiscardsTheInvalidResponse` (1) | 同一目标一份有问题、一份没问题，整份回应二次失败后仍为未回应；无效原文中的承认/坚持不参与分类，其他正常目标仍成立。 | 0 绿 / 1 红 |
| `onlyInsistedItemsStillTriggerReestimateWithoutAnyImpactBlocks` (1) | 全部坚持也调用再估；不能有影响块；原概率保留，目标最终分歧。 | 0 绿 / 1 红 |
| `authorsReceiveAllProblemsAnonymouslyAndKeepPartialAcceptanceAndInsistenceVerbatim` (1) | 议员/非议员全部质疑各送一次，仅同事意见编号与 target；不泄露来源；部分承认的保留/理由和坚持原文入账本。 | 0 绿 / 1 红 |
| `missingResponseItemGetsOneNamedRewriteAndAcceptedRawReplyIsPublished` (1) | 漏第 2 条回应只重写一次、点名编号、存接受原文及完整 items，父调用正确。 | 0 绿 / 1 红 |

### RoundtableV2PeerReestimateIntegrationTest

| 测试 | 断言 | 结果 |
|---|---|---|
| `changedOutcomeLabelsAreUsedForBothProbabilitiesAndDeclaredChanges` (1) | 改为 7/22 档位后 prompt、概率和变化均使用当前中文标签，非写死 10/31。 | 0 绿 / 1 红 |
| `residualUsesEachBinRatherThanTheOldCumulativeShiftRule` (1) | 各档残差仅 ±3、累计达 6 时不重写，锁定本轮逐档算法。 | 0 绿 / 1 红 |
| `impactForAnInsistedItemIsRejectedEvenIfItsDeclaredChangesAreZero` (1) | 坚持项即使全零也不得写影响块，重写失败回退。 | 0 绿 / 1 红 |
| `reusesBlindProbabilityToleranceAndNormalization` (2) | 99/101 合计容差首次接受，并归一化为总和 1。 | 0 绿 / 2 红 |
| `residualThresholdIsInclusiveAndMeasuredInPoints` (2) | 4.999 不触发、5 触发；按百分点而非概率单位。 | 0 绿 / 2 红 |
| `malformedFirstEstimateCanBeRewrittenToAValidDistributionAndImpact` (1) | 首答缺档、重写有效后采用新分布与影响原文，不回退，调用父链正确。 | 0 绿 / 1 红 |
| `residualAtLeastFiveNamesTheBinsOnceAndEitherClearsOrKeepsTheUnexplainedForecast` (2) | 残差 ±6 的档位被点名；重写补齐变化后清标；仍不齐保留新分布并标 OUTCOME/未说明理由。 | 0 绿 / 2 红 |
| `malformedResidualRewriteKeepsFirstValidEstimateAndMarksItsUnexplainedOutcome` (1) | 首答可解析但残差超限、重写不可解析时保留首答 10/25/36/24/5、原文及影响/声明变化，标 OUTCOME/未说明理由，不回退；账本保留变化，最终 pooled A=6%，调用重写链正确。 | 0 绿 / 1 红 |
| `parseFailureAfterOneRewriteKeepsBlindOutcomeAndPublishesFailure` (15) | 15 类结果题/影响/变化缺陷二次失败后沿用盲答，展示原因和原文，不把废弃变化放入账本。 | 0 绿 / 15 红 |
| `reestimateIncludesOwnAnswerAllOpinionsResponsesAndExactlyAcceptedImpactBlocks` (1) | 输入含自身答案、全部意见及回应；恰好覆盖承认/部分承认影响，无坚持影响；无意见作者不调用并记录沿用盲答。 | 0 绿 / 1 红 |

### RoundtableV2CritiqueLedgerIntegrationTest

| 测试 | 断言 | 结果 |
|---|---|---|
| `aLargeCumulativeGapIsRecordedWithoutStartingAnyAdditionalStage` (1) | 56 点 gap 只记录，审查结束，不因此增添阶段或暂停。 | 0 绿 / 1 红 |
| `anInsistenceTakesPrecedenceOverAnotherReviewersAcceptedCritiqueOnTheSameTarget` (1) | 同一目标既承认又坚持时最终分歧优先。 | 0 绿 / 1 红 |
| `aPreChangeCompletedCruxMeetingStillViewsWithoutInventingDeliberationSections` (1) | 变更前已结束 CRUX 正常 view，原结果保留，不伪造新阶段/双池。 | 1 绿 / 0 红 |
| `coldResumeNeverRepeatsSuccessfulCallsAndMatchesUninterruptedShuffleAndLedger` (6) | review/response/reestimate × 暂停/模型失败六场景；同 ID 对照冷恢复不重复成功调用，输入和乱序稳定，账本/结果与不中断一致，再运行幂等。 | 0 绿 / 6 红 |
| `failedReestimateContributesItsBlindDistributionToTheFinalPool` (1) | 失败作者用盲答参与最终等权池；其他作者用有效再估；gap 仍正确。 | 0 绿 / 1 红 |
| `ledgerPreservesEachCritiqueAndItsResponseAndCountsOverlappingImpactsOnlyOnce` (1) | 每条质疑一行、归属/类型/说明/三值回应/保留/理由/变化完整；重复影响全零且指向前项；所有 O/D 分类。 | 0 绿 / 1 红 |
| `blindAndFinalPoolsUseEqualMemberWeightsAndRecordLargestPairwiseCumulativeGaps` (1) | 双 pooled 等权平均，盲答/最终 gap 分别 1/4 点；result.outcome 指向最终；原盲答不变。 | 0 绿 / 1 红 |
| `cardMeetingsIgnoreExternalReviewerOptionsAndRetainTheirExactPrompts` (2) | 省略模式/显式 CARD 均忽略新字段，原 research/divergence prompts 与 system 逐字不变，不进入新阶段。 | 2 绿 / 0 红 |
| `coldApiViewRetainsReviewsResponsesImpactsLedgerClassesAndBothPoolsWithoutCallHistory` (1) | 删除测试会议模型调用历史后，新 service 和 API 仍能展示全部原文、影响、账本、分类与双池，无模型调用。 | 0 绿 / 1 红 |

## 授权修改的 slice 1 文件：精确 diff

- `CruxSlice1Fixture.java` 当前第 **42、48、49** 行：三个导入；第 **277–284** 行：默认审查回复分支。按 prompt 中的稳定 targetId 去重，逐目标恰好返回一次“没问题”，没有回应或再估默认路由。
- `RoundtableV2CruxFlowIntegrationTest.java` 当前第 **333、402** 行：仅在两个精确阶段集合加 `crux-peer-review`，其余断言逐字未动。第一条仍检查 shadow 等待盲答、隐私和不能制造争议；第二条仍检查零 crux、原 pooled/page/scoring 契约。

```diff
diff --git a/src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java b/src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java
index fcbf548..68e17f2 100644
--- a/src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java
+++ b/src/test/java/com/aimeeting/room/service/CruxSlice1Fixture.java
@@ -39,11 +39,14 @@ import java.io.InputStream;
 import java.nio.charset.StandardCharsets;
 import java.util.ArrayDeque;
 import java.util.ArrayList;
+import java.util.LinkedHashSet;
 import java.util.List;
 import java.util.concurrent.CompletableFuture;
 import java.util.concurrent.ExecutorService;
 import java.util.function.Consumer;
 import java.util.function.Function;
+import java.util.regex.Matcher;
+import java.util.regex.Pattern;
 import java.util.stream.Collectors;
 
 import static org.junit.jupiter.api.Assertions.*;
@@ -271,6 +274,14 @@ abstract class CruxSlice1Fixture {
             case BLIND:
             case REWRITE: return resource("part1b/blind-M1-attempt1.txt");
             case SHADOW: return shadow(call.memberId);
+            case "crux-peer-review": {
+                LinkedHashSet<String> targets = new LinkedHashSet<>();
+                Matcher target = Pattern.compile("M\\d+-(?:O|D\\d+)").matcher(call.prompt);
+                while (target.find()) targets.add(target.group());
+                assertFalse(targets.isEmpty(), "review prompt must name its targets");
+                return targets.stream().map(id -> "【审查 " + id + "】结论：没问题")
+                        .collect(Collectors.joining("\n\n"));
+            }
             case "divergence":
             case "divergence_rewrite":
                 return chinese ? resource("part1b/blind-M1-attempt1.txt") : legacyAnswer();
diff --git a/src/test/java/com/aimeeting/room/service/RoundtableV2CruxFlowIntegrationTest.java b/src/test/java/com/aimeeting/room/service/RoundtableV2CruxFlowIntegrationTest.java
index 7675a62..716f8e5 100644
--- a/src/test/java/com/aimeeting/room/service/RoundtableV2CruxFlowIntegrationTest.java
+++ b/src/test/java/com/aimeeting/room/service/RoundtableV2CruxFlowIntegrationTest.java
@@ -330,7 +330,7 @@ class RoundtableV2CruxFlowIntegrationTest extends CruxSlice1Fixture {
             JSONObject vote = (JSONObject) raw;
             assertEquals(record(id, CARD_ANSWER, vote.getLongValue("memberId")), vote);
         }
-        assertEquals(Set.of("research_plan", BLIND, SHADOW), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
+        assertEquals(Set.of("research_plan", BLIND, SHADOW, "crux-peer-review"), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
         assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
         assertStoredCalls(id);
     }
@@ -399,7 +399,7 @@ class RoundtableV2CruxFlowIntegrationTest extends CruxSlice1Fixture {
             assertEquals(scores[i][0], score.getDoubleValue("rps"), .000001);
             assertEquals(scores[i][1], score.getDoubleValue("brier"), .000001);
         }
-        assertEquals(Set.of("research_plan", BLIND, SHADOW), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
+        assertEquals(Set.of("research_plan", BLIND, SHADOW, "crux-peer-review"), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
         assertStoredCalls(id);
     }
 
```

## 待讨论

本轮九项均按用户决定更新，无新增待讨论项。已确认分类顺序为 `最终分歧 > 未回应 > 经审查修正 > 经审查成立`；`未审` 仅用于无成功审查。整份回应失败时，其所有条目都为未回应，不从无效原文提取三值判断。

## 范围核对

以本轮开始时 757 个已跟踪文件的 SHA-256 为基线，结束时只有授权的两个 slice 1 文件变化；生产文件、其他冻结测试及已跟踪的其他会话文件未变。round 1 的实验原文 fixture 未改。没有 git 状态变更操作。

会话索引/claude-mem 写入未执行：硬约束禁止访问 H2 测试 profile 以外的数据库，不能写 conversations.db 或触发外部摘要存储。
