# Slice 2e tests phase 报告

只新增以下 7 个文件；没有修改生产代码、配置、schema、旧测试或旧夹具，没有 git 写操作。

## 文件

| 文件 | 用途 |
| --- | --- |
| `src/test/java/com/aimeeting/room/service/PriceHistorySlice2eFixture.java` | 固定时钟、假行情提供者、可手算收盘序列；黄金/A 股/港股共用 |
| `src/test/java/com/aimeeting/room/service/CruxSlice2eFixture.java` | 继承 slice-2b H2 夹具，合成两份有效再估及一份回退，复用实验盲答 |
| `src/test/java/com/aimeeting/room/service/PriceSeriesHistoryBinsTest.java` | 历史频率、样本跨度、重叠窗口、边界和未收盘过滤 |
| `src/test/java/com/aimeeting/room/service/RoundtableV2DualOutcomeScoreIntegrationTest.java` | 双 pooled、成员最终来源、历史 baseline、分数差、中文注记、旧格式兼容 |
| `src/test/java/com/aimeeting/room/service/RoundtableV2HistoryQuestionIntegrationTest.java` | 建题数据入库和冷 view，以及 CARD/CRUX 提示词对照 |
| `src/test/resources/crux-slice2e/README.md` | 手算数据、评分期望、6 项待讨论建议 |
| `src/test/resources/crux-slice2e/TEST-REPORT.md` | 本报告 |

## 新测试逐项断言和结果

下表的数量计参数化展开后的用例，不把一个 `assertAll` 内的多个断言单独计数。

| 类 / 方法 | 断言 | 绿 / 红 |
| --- | --- | --- |
| `PriceSeriesHistoryBinsTest.questionStoresAllFiveSharesAndTheReferenceSampleDates` | 黄金/A 股/港股题目存五档频率、零档、窗口数和首末日期；260 窗口频数 `[1,2,254,2,1]`；与 F-2 统计一致 | 0 / 3 |
| `usesEveryOverlappingHorizonWindowNotJustTheVolatilityYear` | 三类价格题均使用全部 271 个滚动 130 日窗口；不误用最后 250 日或非重叠样本 | 0 / 3 |
| `historicalBoundaryAndItsTwoSidesUseTheRealizedReturnBin` | ±1/±2 四条边界及左右各 0.0001 点，共 12 例；历史档与 judge 档一致，份额精确、总和 1 | 0 / 12 |
| `historyExcludesTheStillMovingGoldBarAndKeepsTheSameSampleAsF2` | 黄金次日 06:59 排除尚未完成的末根 K 线，频率和日期与 F-2 同源 | 0 / 1 |
| `RoundtableV2DualOutcomeScoreIntegrationTest.scoresBothPoolsAndEachFinalMemberAnswerAgainstTheTailObservation` | +50% 命中 E；盲答/最终 pooled、历史/均匀/随机游走分数、两份有效再估及第三人回退、双成员分数与来源、H2 存储及 view、已判定不重查 | 0 / 1 |
| `expiryNoteNamesBlindFinalDifferenceAndHistoryWithLowerIsBetter` | 中文注记同时包含盲答、最终、差值、历史 RPS 的正确数字和「越低越好」 | 0 / 1 |
| `aWorseFinalForecastHasAPositiveDeliberationEffect` | -50% 命中 A；最终 RPS 更差时差值为 `+.0174`，不是收益率变化或 Brier 差 | 0 / 1 |
| `effectRoundsTheScoreDifferenceOnceInsteadOfSubtractingRoundedScores` | 未舍入 RPS 先相减再四舍五入；特例期望 `-.0031`，不是已显示分数相减的 `-.0032` | 0 / 1 |
| `noCritiquesMeansEqualBlindAndFinalScoresWithBlindSource` | 无意见时不调用再估；虽然有沿用记录，成员仍标「盲答」，两组分数相等、差值为 0 | 0 / 1 |
| `anAcceptedButUnexplainedReestimateIsStillTheFinalForecast` | 有效、保留为「未说明理由」的再估仍用于成员最终评分，来源「再估」 | 0 / 1 |
| `missingHistoricalFrequenciesDoNotInventABaselineOrSuppressDualScores` | 无 historyBins 不捏造历史分布，记录中文不可用原因；双评分和原有基准仍可用 | 0 / 1 |
| `cardAndOldCruxKeepTheirExactVerdictShapeApartFromHistory` | CARD/旧 CRUX × 有/无历史；仅增加历史相关键，成员仍只有原四个字段且人数、身份、分数不变；CARD 保持第二轮最终答案优先 | 0 / 4 |
| `anAlreadyStoredLegacyVerdictIsReadWithoutBackfillingOrReobserving` | 既存判定原样读取、view/注记可用，不补新键、不重新观察行情 | 1 / 0 |
| `RoundtableV2HistoryQuestionIntegrationTest.domainHistorySurvivesQuestionStorageAndAColdView` | CARD/CRUX 都经真实领域入口建题、正常会议存储，历史元数据可从新 service 的 view 读取 | 0 / 2 |
| `addingHistoryDataDoesNotChangeAnyModelPrompt` | CARD/CRUX 各对照有无历史元数据；除生成的目标 id 外，全部实际调用的 stage/model/system/prompt 一致，调用仍存储 | 2 / 0 |
| **新增合计** | **35 用例；无运行错误或跳过** | **3 / 32** |

32 个红项的原因：21 个是建题/存储尚无 `historyBins`；11 个是评分契约尚未实现（双 pooled、成员再估来源/盲答分数、历史 baseline/不可用原因、差值和中文注记）。现有 `pooled` 最终分数在主例已正确，失败不是会议流程未完成、真实模型调用或编译问题。

## 精确命令与输出

完整后端回归，从仓库根目录执行：

```bash
mvn -o -q test -Dtest='PriceSeriesHistoryBinsTest,RoundtableV2DualOutcomeScoreIntegrationTest,RoundtableV2HistoryQuestionIntegrationTest,CruxSlice2dFixtureTest,RoundtableV2RedTeamReviewIntegrationTest,RoundtableV2RedTeamDeliveryIntegrationTest,RoundtableV2RedTeamResumeIntegrationTest,RoundtableV2RedTeamCeilingIntegrationTest,CruxSlice2cFixtureTest,RoundtableV2PeerReplyIntegrationTest,RoundtableV2PeerCruxIntegrationTest,RoundtableV2PeerReplyResumeIntegrationTest,RoundtableV2PeerCallCeilingIntegrationTest,RoundtableV2PeerReplyCeilingIntegrationTest,RoundtableV2PeerZeroCeilingIntegrationTest,RoundtableV2PeerDefaultCeilingIntegrationTest,CruxSlice2bReplayFixtureTest,RoundtableV2PeerReviewIntegrationTest,RoundtableV2PeerResponseIntegrationTest,RoundtableV2PeerReestimateIntegrationTest,RoundtableV2CritiqueLedgerIntegrationTest,RoundtableV2CruxFlowIntegrationTest,RoundtableV2CruxModeIntegrationTest,RoundtableV2CruxAnswerTextIntegrationTest,RoundtableV2ModelCallIntegrationTest,SectionedChineseAnswerParserBasisTest,GoldMeetingDomainTest,StockMeetingDomainIntradayTest,StockMeetingDomainHongKongTest,OutcomePriceCaliberTest' > /private/tmp/crux-slice2e-regression.log 2>&1
```

```text
[ERROR] Tests run: 338, Failures: 32, Errors: 0, Skipped: 0
```

退出码 1，因新需求的红测试。Surefire XML 合计：新增 35（3 绿 / 32 红）；冻结 slice 0/1/2a/2b/2c/2d 共 **272 绿 / 0 红**；另跑价格领域与口径测试 **31 绿 / 0 红**。总计 **306 绿 / 32 红**，无错误、无跳过。

最终清理未使用的测试 helper、补齐旧会议夹具的 CONCLUDED 状态和成员完整性断言后，再跑全部新增类：

```bash
mvn -o -q test -Dtest='PriceSeriesHistoryBinsTest,RoundtableV2DualOutcomeScoreIntegrationTest,RoundtableV2HistoryQuestionIntegrationTest' > /private/tmp/crux-slice2e-new-tests-final.log 2>&1
```

```text
[ERROR] Tests run: 35, Failures: 32, Errors: 0, Skipped: 0
OUTCOME must store historyBins at question time ==> expected: not <null>
rps ==> expected: <0.294> but was: <0.3565>
```

仍为 **3 绿 / 32 红**，退出码 1。当前 3 个绿测试是 CARD/CRUX 提示词对照和既存判定原样读取。

前端，在 `frontend/` 执行：

```bash
node --test src/modules/roundtable-v2/runtime/cruxSlice1View.test.mjs
```

```text
ok 1 - a completed CRUX slice 1 result displays the outcome without cross-exams or final answers
ok 2 - private shadow selections cannot become conclusions or visible blind card choices
# tests 2
# pass 2
# fail 0
```

冻结校验，从仓库根目录执行：

```bash
shasum -a 256 -c /Users/wangzilong/.aimeeting-room/experiments/astra-dev/logs/redteam-tests.sha
```

54 项均为 `OK`，退出码 0；旧夹具不需要修改。开始与结束均校验。

开发中另执行过：

```bash
mvn -o -q test -Dtest='PriceSeriesHistoryBinsTest,RoundtableV2DualOutcomeScoreIntegrationTest,RoundtableV2HistoryQuestionIntegrationTest' > /private/tmp/crux-slice2e-new-tests.log 2>&1
mvn -o -q test -Dtest='RoundtableV2HistoryQuestionIntegrationTest#addingHistoryDataDoesNotChangeAnyModelPrompt' > /private/tmp/crux-slice2e-prompts.log 2>&1
```

初稿新增用例是 35 跑 / 33 红；其中一个额外红来自用同一会议 restart 对照时第二轮没有产生 review 调用。仅修正本轮新增测试，改成两场独立会议并归一化生成的目标编号，对照两个参数例均绿，之后完整回归得到上述最终结果；未以此修改生产代码或冻结测试。

## 待讨论

详见 [README.md](README.md) 的 6 项建议及对应算例：历史对象形状和精度；窗口数和首末日期含义；边界收益计算口径；差值只舍入一次；finalSource 与「未说明理由」；旧判定不可追写。已按推荐口径编写测试，尚待用户/评审确认。没有遇到冻结 verdict 键集合断言阻塞。

## 边界

使用 H2 smoketest、进程内 MockMvc 和假模型/假行情，不联网、不绑定端口、不启动服务器；未执行全仓库测试。未触碰其他会话文件，也未运行会写入 H2 之外数据库或调用本地摘要服务的会话索引/摘要钩子，以遵守本轮限制。
