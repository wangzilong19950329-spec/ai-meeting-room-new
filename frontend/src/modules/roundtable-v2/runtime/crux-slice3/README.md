# Slice 3：泳道与原文对话测试契约

本轮只新增前端测试、夹具和测试说明。没有新增生产模块或组件，没有修改后端、既有测试或依赖；测试使用 `node --test`、现有 Vue 编译器、SSR 和 Element Plus，不启动服务、不联网。

## 设计与数据来源

已阅读用户指定目录中的 `Swimlane.dc.html`、`Raw.dc.html`、`M106Lane.dc.html`、`M106Raw.dc.html`、`Mobile.dc.html`，并查看 `m106.json` 的数据形状。目录为：

`/private/tmp/claude-501/-Users-wangzilong-IdeaProjects-ai-meeting-room-new/8c624465-b9a4-4b33-9341-55781e8a5ae8/scratchpad/design-ui/project/`

沿用成员列、阶段行、列头折叠、跨列连线、左侧频道、消息气泡、逐条提示词展开、原文/结构化切换和禁用输入区。设计色板为背景 `#F6F6F3`、白卡、文字 `#1C1C1A`、边框 `#E2E1DC`，成员蓝 `#2563C9`、橙 `#C2410C`、青 `#0F766E`；实现时结合现有 Element Plus 色板，不引入外部字体、mockup runtime 或新依赖。SSR 不宣称验证颜色、连线像素位置或手机布局。

旧设计中的“互相盲问”“逐点选边”“多数票结论”不作为当前流程依据。阶段及分类以本轮 brief 和已提交的 2b–2e 为准；不把当前只记录的 15 点阈值变成触发动作。

夹具来源：

- `src/test/resources/crux-slice2b/subtle-replay.json`：三份完整盲答、依据/预测/证伪/影响文本；实验调用 001 的 ETF 质疑说明、009 回应 7 的坚持理由。
- `crux-slice2c/README.md`：政策下降不超过 50 基点与至少 100 基点的预测对立、事实口径/撤回、答复局部编号；新增这些记录为合成数据，不冒充实验回复。
- `crux-slice2d/red-team.txt`：偏离/居中两块和共同判断块，替换目标为实际成员 ID。
- `crux-slice2e/README.md`：两份接受的再估、第三份回退及手算 pooled/RPS/Brier；未说明理由变体也采用该例中的有效概率。
- `crux-slice1` 的题卡、事实和旧完成 view 用于兼容性；CARD 使用已有前端 meeting-99 夹具，不把 M106 mockup 的简化形状当成 API。

主体夹具返回 `{ meeting, v2, calls }`，分别对应会议详情、roundtable-v2 和 model-calls 解包后的 `data`。`meeting.members` 按 `[41,17,93]` 排序，答案和调用刻意反序，所有成员使用同一模型；Sonnet 同时担任独立外审和红队，验证不能仅按模型名归并身份。主体有 13 条账本项、1 个预测 crux 和 1 条来源核对；宏观席收到 5 条意见，3 承认、1 部分承认、1 坚持。

已核对调用表状态为小写 `ok/failed/running`；盲答中的 driver.id 是 `41-D1`，审查目标才是 `M41-D1`，不能直接以两者字符串相等来关联。

## 公共测试边界

建议新增生产模块 `runtime/cruxPageView.mjs`，但本轮不创建它。每个测试内动态导入，使每项契约单独显示红色，而非只报一次文件加载失败。

```js
isCruxView(v2)
buildCruxOverview(v2, meeting, { modelNames } = {})
buildCruxDialogue(v2, meeting, modelCalls, { modelNames } = {})
```

两个 builder 均为纯函数，不请求 API、不修改输入；CARD 返回 `null`，并且不读 peer 专用记录。展示字符串与机器关联键分开，不能把整份对象 stringify 后交给模板。

概览最小输出契约（允许增加字段）：

- `stages: [{ key, label }]`：research/研究、blind/盲答、review/同伴审查、response/作者回应、reply/审查者答复、reestimate/再估、result/结果。
- `lanes: [{ key, kind, memberId?, model?, name, cells }]`；`kind` 为 member/external/redTeam；成员顺序来自 `meeting.members`。`cells: [{ stage, summary, details: string[], notices: string[] }]`；非成员不伪造盲答或再估。
- `arrows: [{ key, from, to, targetId, label, sourceLabel?, blockName? }]`：from/to 引用 lane.key，一条账本质疑一条箭头，标签含问题类型与回应。
- `cruxConnectors: [{ key, from, to, targetId, stage:'reply', observable, authorPrediction, reviewerPrediction, resolvingData }]`；只取 API 已形成的 crux，不由页面自行推断预测是否互斥。
- `sourceChecks: [{ text, ... }]`：与 crux 分开显示待核对事实口径。
- `result.blind/final`：`{ bars:[{id,label,text}], gapText }`；概率按题目选项顺序，固定一位百分数；gap 保留百分点单位，不能再乘 100。旧会议 `blind:null`。
- `result.classes:[{targetId,label}]` 采用服务器分类；`result.scores:null` 表示尚未判定。已判定时有 `blindRpsText/finalRpsText/blindBrierText/finalBrierText/effectText/effectLabel/historyRpsText/randomWalkRpsText/uniformRpsText`、`members` 和 `notices`；成员有 memberId、finalSource、rpsText/brierText/blindRpsText/blindBrierText。四位分数沿用后台值，不从展示数重算差值。
- 顶层 `notices` 可显示未设红队等非失败说明。

对话最小输出契约：

- `channels:[{key,kind,memberId?,model?,title,messages}]`；kind 为 member/external/redTeam/crux/host；成员顺序不变，主持频道标题“主持／程序”，crux 频道标题含可观察量。crux 频道额外含 targetId、observable、authorPrediction、reviewerPrediction、resolvingData（均为展示文本）。
- 消息含 `key/callId?/sequenceNumber?/speaker/stageLabel/timeText/structuredText/notices/promptOpen:false`。
- `original:{system,prompt,reply}` 保留存储原始字节内容；`raw:{system,prompt,reply,notice}` 是允许上屏的文字。普通中文直接逐字显示；JSON 特例见待讨论 2。
- 成员频道按 sequenceNumber 排自己的全部调用，包括重写；不能按模型名或固定阶段顺序重新排序。原文视图显示每次尝试，失败解析不可冒充后续成功记录。
- crux 频道按质疑→回应→答复组织该条意见，附双方预测及判定数据。局部 `答复 1` 不是全局意见 1，须使用 opinionNumber 和作者/审查者/目标/来源关联。
- 没有实际调用的上限跳过消息不伪造 callId；没有时间显示“时间未记录”。已有带时区时间按上海时间展示，测试不依赖执行机时区。

SSR 建议公共入口 `components/RoundtableV2CruxPage.vue`，props 为 `v2/meeting/modelCalls/modelNames`，默认显示泳道；非 CRUX 原样渲染默认 slot，供原页面作为 fallback。本轮只保留对该未存在组件的导入，不创建占位实现。

SSR 运行真实 SFC 与真实 Element Plus，保留按钮 handlers 后重渲染，与现有 cardGate 测试方式相同。可见按钮为“泳道总览”“原文对话”“原文”“结构化”，列折叠按钮的可访问名称为“折叠/展开＋成员名”，各提示词独立“展开提示词”。输入区“人工插话（以后开放）”与发送均禁用，不能真的发送。

## 待讨论（本轮按以下建议测试）

1. **当前 API 没有 discussionMode。** `RoundtableV2ViewVO` 和会议详情都未返回模式；旧 slice-1 的静态前端夹具却手工加了这个字段。本轮已从旧夹具副本删除它。建议回看已完成会议时，用 CRUX 独有的 `result.shadowVotes`/`drivers` 或盲答 drivers 识别；不要根据 redTeam 非空判断，因为 CARD 也有红队。尚未有可识别记录时维持旧入口，未来实时页再讨论显式模式字段；本轮不改后端。
2. **逐字原文和屏幕绝不出现 JSON 冲突。** 实际 `research_plan` 使用 JSON，红队提示词也插入 pooled JSON。建议普通分节中文逐字显示；原始 system/prompt/reply 始终在 original 中保留，凡含 JSON 的展示段转为中文并明确提示“已转为中文”，包括展开提示词后，不伪装为逐字原文。事实编号不改。若产品希望展开后允许看字节级 JSON，需要明确放宽本轮“never JSON”要求；当前测试采用前一建议。
3. **概览行顺序与调用时间不同。** 后端当前可先再估后答复；2c 明确两者互不依赖。建议泳道按 brief 的七行顺序摆放，crux 放答复行上方；对话的成员频道严格按 sequenceNumber，crux 频道按三段因果顺序，不虚构新的后端阶段或时序。
4. **非成员身份、箭头与频道。** 建议外审与红队为独立侧泳道/频道，以角色＋模型区分，即使模型相同也不合并。箭头按 ledger 项而不是按 target 去重，保留红队 blockName；crux/频道 key 用稳定身份组合，不依赖数组下标。成员审查调用放在审查者频道，作者收到的意见及回应放作者记录，双方片段在 crux 频道汇合。
5. **结构化记录没有调用 ID 或时间。** 当前 peer view 不暴露 callId，调用表又没有 authorId；只能结合 stage、调用者、prompt 目标和存储原文定位。建议不确定时说明“未定位对应结构化记录”，不拿另一轮/另一作者的成功解析填补；时间仅用真实调用时间，缺失不伪造。测试覆盖相同模型、多个作者的局部编号、重写、缺少调用历史及没有调用的上限跳过。
6. **旧会议、无意见与失败必须区分。** 旧完成会议缺 peer 记录不补造未审/未回应/未答复；显示历史未记录说明，并保留旧 pooled。新会议按已存 targetClasses 展示，未设红队不是失败；无意见检查点是“无意见，沿用盲答”。只有后台已有 failed/上限记录才显示相关失败。
7. **CARD 保持原页面的测试边界。** 建议新入口只在 CRUX 构建新视图，其余原样交回旧内容 slot；SSR 将当前真实 RoundtableV2Report 作为 fallback，比较可见全文一致，并用拒绝读取 peer 字段的输入验证隔离。此处验证组件公共边界，不声称验证 MeetingDetail 的加载接线、HTTP 请求、浏览器路由或完整页面布局；实现时仍需接入已有页面和 model-calls API。
8. **影子票仅存档，评分只展示已知结果。** 原文频道可以查看真实 shadow-card-vote 调用，明确“只存档，不参与讨论/结论”；不能据全票生成目标分类。到期前不显示虚构的 0 分；缺历史基准展示中文原因；讨论效果负值改善、正值变差、零持平，并展示后台保存的差值而非用已舍入分数重算。

## 验证边界

所有新功能测试当前应红于缺失的生产模块/组件；夹具自检和既有 runtime 测试应绿。新测试不证明实际模型效果，不验证像素布局、手机触摸或请求接线，不访问会议 108，不依赖 mockup 的运行脚本。完整逐项清单与运行结果见 `TEST-REPORT.md`。
