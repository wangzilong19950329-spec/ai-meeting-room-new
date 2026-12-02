# Slice 2c 测试契约与待讨论

本轮只新增测试、测试夹具与测试说明；生产代码不变。所有调用由现有 `CruxSlice1Fixture` 的假模型提供，使用 H2 和进程内 MockMvc，不启动服务器、不绑定端口、不联网。

## 来源与边界

- 已先读 `~/.aimeeting-room/experiments/crux-replay/roundtable-1203-verdict.md` 的决定 1、5 和「分歧与处理」。调用上限采用本轮明确的“记录并继续”，不采用早期结论中的暂停建议。
- 盲答、审查/回应素材复用 `../crux-slice2b/subtle-replay.json`；真实实验的 M3-D3 坚持理由来自调用 009 的回应 7。新增审查者答复是按本轮指定格式编写的假模型数据，不冒充实验原文。
- 概率分歧的驱动实例：原作者预测联邦基金目标区间上限下降不超过 50 个基点；审查者预测同一窗口下降至少 100 个基点，列出可观察量、发布方和可判定日期。结果题实例专门将作者五档设为 `[0,0,100,0,0]`，审查者设为 `[0,0,0,0,100]`，避免把普通概率差异冒充互斥预测。
- 不测试新的辩论、红队、评分、页面或实际来源核对。`sourceChecks` 与 `cruxes` 只入账和展示，不引发下一次模型或搜索调用。
- 冻结文件唯一获准改动：`CruxSlice2bFixture.java` 第 **99–107 行**，新增 `crux-peer-reply` 和 `crux-peer-reply-rewrite` 路由，提取本次答复编号，逐项返回 `仍坚持 / 分歧类型：推理`。没有修改任何旧断言。

## 待讨论（本轮测试采用的建议）

1. **自由文本怎样判定“互斥”。** 本轮第 3 条要求每个字段齐全的“仍坚持＋预测”形成 crux，但原结论要求双方预测互斥，给出的格式没有独立的机器可判定区间。建议本刀在答复提示明确要求同一可观察量、互斥预测、同一窗口及判定数据，按第 3 条存储完整预测条目，不另加模型调用或猜测自然语言。测试锁定提示要求及明确互斥的正例，**不声称程序已经能验证任意自由文本预测是否互斥**。若要机器强验证，需要另定结构化区间/概率比较规则。
2. **阶段、JSON 字段和局部编号。** 建议阶段为 `crux-peer-reply`，重写加 `-rewrite`。输入每组使用 `答复 n（M<memberId>-O/Dn）`，从 1 连续编号；它不是作者匿名回应中的全局意见编号。保存对应关系，恢复时输入和编号逐字不变。View 的 `peerReplies` 延续 2b 的 `authorId / reviewerMemberId / reviewerModel / failed / reason / rawText / items`；重写保留 `firstRawReply / rewriteRawReply`。账本按要求增加 `reply / replyReason / disputeType / observable / reviewerPrediction / resolvingData`；只给确实收到坚持的项填写 reply，承认、部分承认、未回应不伪造未答复。
3. **crux 与来源核对条目的形状。** `cruxes` 每条含 `authorId / reviewerMemberId / reviewerModel / targetId / observable / authorPrediction / reviewerPrediction / resolvingData`。驱动 `authorPrediction` 是原盲答 `prediction` 全文；O 的 `authorPrediction` 是原盲答五档 `{A:0..1,...,E:0..1}`，不覆盖为再估。`sourceChecks` 复用该条账本的信息，至少保留身份、目标、原质疑、`disputeType:事实口径` 和答复理由；不复用现有单数 `sourceCheck` 字段。
4. **整组失败和判定数据。** 建议沿用 2b 的整份校验：同一审查者/作者的一份答复两次仍不合格，则整组未答复，不从无效原文捞出撤回。理由须引用可见事实；预测必须具备可观察量、预测和包含数据名称、发布方、可判定日期的判定数据。测试包含空字段、重复/未知编号、未知类型、不可见事实和缺发布方/日期；测试数据用一行中文文字，不引入模型 JSON 回复格式。
5. **上限与重试/恢复。** 建议按单场会议累计所有 peer provider attempts，包含失败、自动瞬时重试、格式重写和旧 runEpoch；盲答、影子投票、研究不计入。0 表示零预算。预算用尽不建立虚假的模型调用行，但每项未完成工作须有失败记录和 `超出调用上限`。即使最后一次遇到 503，也不能让自动重试越界或因无法重试而暂停。测试通过 `@TestPropertySource` 注入 0 / 7 / 12，并单独验证未设置时 60；不使用实现字段反射。
6. **再估首次有效、重写被上限拦截。** 建议延续 2b 已确认的“保留首次可解析答案”规则：首次有效但残差过大，预算只挡住重写时保留首次答案及影响，标 `unexplainedOutcome:["OUTCOME"] / 未说明理由`，并保留超限原因、计入最终 pooled。完全没调用或从未解析成功才回盲答。两种分支都有测试，避免将上限处理变成隐式撤销有效再估。
7. **阶段先后与历史会议。** 不锁定答复与再估的相对顺序；要求答复在作者回应之后，且再估失败/改变概率都不抑制答复。上限测试专门安排足够的答复组，保证两种顺序都在答复阶段中途耗尽。旧已完成 2b 会议没有答复检查点时，不补造未答复、crux 或来源核对条目，不补跑模型；旧最终分歧保持原含义。

## 测试类

| 类 | 范围 |
| --- | --- |
| `CruxSlice2cFixtureTest` | 实验素材复用、局部编号与获准的 2b 默认路由自检 |
| `RoundtableV2PeerReplyIntegrationTest` | 调用分组/全文/事实/身份、仅坚持触发、独立再估、聚合诊断重写、逐项格式失败、外审 401 |
| `RoundtableV2PeerCruxIntegrationTest` | 撤回、预测、事实口径、推理四种后果；分类优先级；驱动/O crux；无调用历史的冷 view；旧 2b view |
| `RoundtableV2PeerReplyResumeIntegrationTest` | 首次答复和重写各自的暂停/成员 401 冷恢复，保持成功调用、编号和最终账本 |
| `RoundtableV2PeerCallCeilingIntegrationTest` | 7 次预算；回应阶段中途耗尽；三个既有阶段的重写；失败与自动重试；旧 epoch 计数；会议之间独立 |
| `RoundtableV2PeerReplyCeilingIntegrationTest` | 12 次预算；答复阶段中途耗尽；答复重写；恰好最后一次成功；首次有效再估的保留/回退 |
| `RoundtableV2PeerZeroCeilingIntegrationTest` | 零预算审查全部未审；CARD 精确提示与流程不受影响 |
| `RoundtableV2PeerDefaultCeilingIntegrationTest` | 5 人环形加 4 个非成员审查模型，未配置时第 60 次后停止，含答复重写 |

完整命令、逐项断言和红绿结果见 `TEST-REPORT.md`。
