# Slice 2b 测试契约（round 2 已确认）

本目录仅为测试 fixture。没有生产实现，没有联网或真实模型调用。H2、MockMvc 和模型边界沿用 `CruxSlice1Fixture`，新 fixture 不声明 Spring `@Configuration`。

## 来源

- 首先阅读 `~/.aimeeting-room/experiments/crux-replay/roundtable-1203-verdict.md`，以及 `peer-review-plan.md`、`subtle-plan.md`。
- `subtle-replay.json` 的 `blind` 复制自 `subtle/modified-blind.json`。组装盲答使用 `reason` 和 driver 的 `evidence`，不使用可能保留修改前文字的 `raw_section`。
- `calls` 为 `subtle/calls/001–012*.json` 的 `system`、`prompt`、`raw_reply_text` 原文及各字段 SHA-256；不复制 HTTP 响应、端点或凭据。运行时完全从 classpath 读取。
- 精简场景保留实际实验的重复计数、收益阈值混淆、窗口错配说明和回应原文。M3 的“部分承认＋保留”和“坚持”取自 009。相应无效意见取自其 prompt，作为 fake reviewer 的输出；产品不注入这些人工意见。
- 三个盲答百分点为 `[4,23,40,28,5]`、`[4,23,40,27,6]`、`[4,24,39,28,5]`。精简 mixed 场景只向 M2/M3 发意见；两人的最终分布均为 `[4,25,42,24,5]`。M1 无意见，沿用盲答。
- fake 再估按当前匿名编号生成 `变化：`。同一目标的重复意见仅第一条有增量，后续全零并引用先前影响块。部分承认的宏观框架保留，不要求概率变化。

## 已确认决定（round 2）

1. **slice 1 的授权修改。** 仅在 `shadowVotesWaitForAllBlindAnswersStayPrivateAndCannotCreateDisputes`、`nearIdenticalReplayFinishesWithoutCruxesAndKeepsPooledOutcomePageAndScoringContracts` 的精确阶段集合加入 `crux-peer-review`；原 fixture 的 defaultReply 为每个目标返回一次“没问题”。其他断言不动，仍要求零 crux、原 pooled/page/scoring 契约；没有默认关闭开关，也不允许无意见场景调用回应或再估。
2. **目标分类。** 成功的有问题审查遇到回应失败时，目标及账本均为 `未回应`。优先级为 `最终分歧 > 未回应 > 经审查修正 > 经审查成立`；只有没有任何成功审查的目标才为 `未审`。回应是整份校验：两次失败后该作者所有条目均为未回应，不能从无效原文捞出部分承认或坚持参与分类。
3. **标识与创建字段。** create 字段为 `externalReviewerModelTypes`，默认 `[]`，原样保存在 `MEETING_MODE`；CARD 忽略该字段。`M<数据库 memberId>-O/Dn` 是提示和账本的稳定 targetId，不改变 slice 1 已存的 `<memberId>-Dn` driver id。审查的存储调用 memberId 是审查者；非议员为 null，模型类型保存在 model/reviewerModel。
4. **View 字段。** 新增 `peerReviews`、`peerResponses`、`peerReestimates`、`critiqueLedger`、`targetClasses`，不复用已有会后复盘 reviews。各阶段记录采用 `authorId`、`failed`、`reason`、`rawText`；回应 `items`，再估复用 `answers[].probabilities` 并增加 `influences[{number,changes,text}]`。账本字段为 `reviewerMemberId/reviewerModel/authorId/targetId/problemType/explanation/response/kept/responseReason/changes/influenceText`；目标类使用 `targetId/classification`。这些 JSON 名称不改变实验的模型回复格式。
5. **合并结果的兼容入口。** RESULT 增加 `blindOutcome`、`finalOutcome`（沿用已有 total/options/mean 结构），及 `blindMaxCumulativeGapPp`、`finalMaxCumulativeGapPp`。已有 `result.outcome` 指向最终分布。概率存 0–1，声明变化和 gap 存百分点。新增 pooled RPS 不在测试范围。
6. **残差与回退。** 按每一档的实际变化减声明变化之和检查，绝对值 ≥5（包含 5）触发一次重写；4.999 不触发，累计 6 但每档仅 3 也不触发。沿用 `unexplainedOutcome:["OUTCOME"]`，view 显示中文“未说明理由”。首答格式有效但残差过大、重写格式失败时，保留首次有效再估及其影响/变化，标记未说明理由，并纳入最终 pooled；只有两次都没有可解析的答案才回盲答。
7. **无承认项仍需再估。** 收到意见但全部坚持，或整份回应失败，仍再估；这时没有影响块。无意见作者不调用模型，记录 `无意见，沿用盲答`。
8. **实验编号与乱序。** 实验的回应/影响编号不可直接套到产品；fake 只根据 prompt 中的 `同事意见 n（target）` 重新编号。具体 seed 算法不锁死；同一会议和作者冷恢复必须保留相同输入、编号和最终账本。
9. **阶段命名。** `crux-peer-review`、`crux-peer-response`、`crux-peer-reestimate`，各自重写加 `-rewrite`；每次重写仅一次，parentCallId 指向对应首轮。

## 测试入口

新增以下类，并按第 1 项最小修改两个 slice 1 文件：

- `CruxSlice2bReplayFixtureTest`：原文校验、修改后盲答可解析、精简 fake 的部分承认/坚持/去重变化自检。
- `RoundtableV2PeerReviewIntegrationTest`：创建配置、2/3 全互审与 4/5 环形、作者全文和事实可见性、旧答案重建、聚合诊断重写、失败跳过、非议员成功与 401。
- `RoundtableV2PeerResponseIntegrationTest`：匿名意见完整性、三值回应和保留原文、缺项重写、失败未回应、未回应优先于没问题审查且不能使用无效回应、全部坚持仍再估。
- `RoundtableV2PeerReestimateIntegrationTest`：输入和影响覆盖、残差修复/标记/边界、首次有效再估保留、两次格式失败回退、坚持项禁写影响、概率容差和自定义档位。
- `RoundtableV2CritiqueLedgerIntegrationTest`：逐条账本、去重变化、分类优先级、双 pooled 与 gap、无触发动作、回退成员权重、冷 view、历史 view、CARD 原文、三个阶段暂停/失败后的冷恢复。

恢复对照仅重置同一 H2 测试会议的检查点和调用记录，保留 meeting/member id；不修改 git、生产数据库或外部状态。

```bash
mvn -o -q test -Dtest='CruxSlice2bReplayFixtureTest,RoundtableV2PeerReviewIntegrationTest,RoundtableV2PeerResponseIntegrationTest,RoundtableV2PeerReestimateIntegrationTest,RoundtableV2CritiqueLedgerIntegrationTest,RoundtableV2CruxFlowIntegrationTest,RoundtableV2CruxModeIntegrationTest,RoundtableV2CruxAnswerTextIntegrationTest,RoundtableV2ModelCallIntegrationTest,SectionedChineseAnswerParserBasisTest'
```

## 待讨论

本轮九项已按用户决定更新，无新增待讨论项。
