# Slice 3 tests phase 报告

仅新增前端测试和夹具，未改生产组件/模块、后端、冻结测试、配置或依赖。没有 git 写操作，没有启动服务器、联网、真实模型调用或数据库操作。

## 文件

| 新文件（相对 runtime/） | 用途 |
| --- | --- |
| `cruxPage.fixture.mjs` | 从冻结实验资源构造 API 形状数据；主体、失败、红队答复、旧 CRUX、CARD 变体 |
| `cruxPageFixture.test.mjs` | 实验来源、手算值、身份/编号/调用引用自检，4 项 |
| `cruxOverview.test.mjs` | 纯泳道模型契约，18 项 |
| `cruxDialogue.test.mjs` | 纯频道/消息模型契约，15 项 |
| `cruxPageSsr.fixture.mjs` | 真实 SFC＋Element Plus SSR 及按钮 handler 保留；导入尚不存在的页面组件 |
| `cruxPageSsr.test.mjs` | 可见内容、折叠/切换、禁用输入、旧页隔离，9 项 |
| `crux-slice3/README.md` | 设计来源、数据形状、公共接口、8 项待讨论建议及测试边界 |
| `crux-slice3/TEST-REPORT.md` | 本报告 |

## 逐项测试

下表顺序对应各文件中的 `test` 定义；效果参数正值/零各算一个测试。所有新功能测试红于待实现的导入，尚未执行到其行为断言；没有增加会假装实现成功的生产占位文件。

### cruxOverview.test.mjs：18 红

| 测试开头 | 锁定的行为 |
| --- | --- |
| lanes preserve member order… | 以成员 ID 顺序建列，七行中文阶段，冻结输入不能被修改 |
| research and blind cells… | 研究题数、F/L/G 编号、完整驱动推理与概率为人话 |
| response summary counts… | 5 条收到的意见计为 3 承认/1 部分承认/1 坚持，保留文字不丢 |
| Sonnet external review… | 同模型的外审和红队是不同身份，不伪造成员盲答/再估 |
| each critique has… | 13 条有向箭头准确到作者目标，偏离/居中不合并，标签含问题类型和回应 |
| only stored prediction cruxes… | 只为真实 crux 建答复行连接器，显示双方预测/判定数据，事实口径另列 |
| the result displays both… | 五档按题目顺序，盲答/最终百分数和百分点差距独立正确，不触发 15 点动作 |
| judged results expose… | pooled 双 RPS/Brier、三基准、讨论差值、成员最终/盲答分数与来源 |
| deliberation effect 0.0174… | 正差值显示 +0.0174，并解释为变差 |
| deliberation effect 0… | 零差值显示 0.0000，并解释为持平 |
| before maturity… | 未到期不造 0 分，缺历史基准显示后台中文原因 |
| target classes come… | 类别采用服务器 projection；撤回变成立，不用全票生成结论 |
| failed responses… | 外审 401、未回应、未答复、沿用盲答、未说明理由落入正确泳道 |
| a legacy crux result… | 旧完成会议仍有成员/旧 pooled，不虚构 peer 成功、crux 或双分布比较 |
| CARD and not-yet-identifiable… | CARD/空数据返回 null，不触碰 peer 字段；旧 CRUX 不靠虚构模式字段识别 |
| all overview display prose… | 展示字符串无 JSON/字段名，保留人类文本与事实编号 |
| no-opinion checkpoints… | 无意见检查点沿用盲答，未设红队为非失败说明 |
| a ceiling-skipped review… | 超限审查显示原因，空投诉不能把未审误判为成立 |

### cruxDialogue.test.mjs：15 红

| 测试开头 | 锁定的行为 |
| --- | --- |
| member channels retain… | 成员顺序和按 sequenceNumber 排序的全部自身调用，保留每次重写 |
| plain Chinese original… | 普通中文 system/prompt/reply 逐字保留空格换行与 F/L/G，提示词默认折叠，有说话者/中文阶段/时间 |
| structured responses preserve… | 意见编号、三值态度、理由、部分承认的保留写为中文句子 |
| structured re-estimates show… | 每个接受项的影响和有符号百分点；坚持项不造影响，重合项不丢说明 |
| a crux channel links… | 作者/审查者/目标与局部编号精确关联，质疑→回应→答复，不串入别人的答复 1 |
| outcome-target cruxes… | O 目标的作者预测对象按中文选项转成百分数，不能 stringify |
| external and red-team calls… | Sonnet 外审/红队调用分频道，不算成员调用 |
| host/program channel… | 题卡、事实底稿、来源核对写成人话，不虚构人工插话 |
| a red-team reviewer reply… | 红队自身答复归红队，红队 crux 对应正确作者和判定数据 |
| failures and ceiling skips… | 主持和相关频道有 401/上限/未回应/未答复/未说明理由；无实际调用不造 callId，无时间不造时间 |
| raw JSON research records… | 字节原文留在 original；上屏段落为中文并提示转换，保留事实编号 |
| no raw JSON or field names… | 普通/失败尝试均无字段转储，阶段为中文，失败解析不可冒充有效结构化回答 |
| a missing call history… | 旧会议调用历史缺失有说明，仍能看解析后的盲答，不冒充已有原始调用 |
| channel and connector identities… | 重排 API 数组、数字/字符串成员 ID 不导致频道/关联改变 |
| stored shadow vote calls… | 影子票原文可存档查看，标明不参与讨论/结论，不变成审查分类 |

### cruxPageSsr.test.mjs：9 红

| 测试开头 | 锁定的行为 |
| --- | --- |
| SSR overview renders… | 真实组件显示七行、箭头/连接器、双 pooled/评分/类别及中文标签 |
| SSR each member collapses… | 单列能折叠再展开，其他成员与结果不丢 |
| SSR raw view has working… | 总览↔对话、成员频道、原文↔结构化、逐条提示词展开可操作 |
| SSR raw mode escapes… | 模型文字按文本转义；展开含 JSON 提示词仍不泄漏字段，明确中文转换 |
| SSR composer is visibly… | 人工插话标为以后开放，输入/发送禁用，无当前介入动作 |
| SSR selecting a crux… | 可选 crux 频道显示双方预测和判定数据，三段对话顺序正确 |
| SSR host channel… | 主持频道显示所有失败/跳过类别，不显示程序字段 |
| SSR a completed pre-peer… | 旧完成会议两个视图都可用，缺历史诚实说明，不造未答复或 0 分 |
| SSR CARD delegates… | 当前真实 Report 的可见全文不变，并拒绝读取 CRUX peer 字段 |

### cruxPageFixture.test.mjs：4 绿

| 测试开头 | 锁定的行为 |
| --- | --- |
| page fixtures retain… | 三份实验盲答、basis/prediction 及实验质疑/坚持文字未被替换成假摘要 |
| red-team and score fixture… | 红队原文来自 2d，13 条意见、手算最终分布、-.0393 差值、第三成员回退 |
| fixture references use… | 成员/目标 ID 有效、调用与序号唯一、rewrite 父调用在前、reply 局部编号指向正确意见 |
| legacy and CARD fixtures… | 不添加 API 不存在的 discussionMode，旧 CRUX 有 shadowVotes，CARD 不假装有 peer 数据 |

## 命令及结果

在 `frontend/` 执行，覆盖全部既有 runtime 测试和本轮新文件：

```bash
node --test src/modules/roundtable-v2/runtime/*.test.mjs > /private/tmp/crux-slice3-runtime-tests.log 2>&1
```

最后一次运行退出码 **1（预期红）**，输出：

```text
1..221
# tests 221
# suites 0
# pass 179
# fail 42
# cancelled 0
# skipped 0
# todo 0
```

| 范围 | 绿 | 红 | 原因 |
| --- | ---: | ---: | --- |
| 新概览测试 | 0 | 18 | `ERR_MODULE_NOT_FOUND: cruxPageView.mjs` |
| 新频道测试 | 0 | 15 | `ERR_MODULE_NOT_FOUND: cruxPageView.mjs` |
| 新 SSR 测试 | 0 | 9 | `ENOENT: RoundtableV2CruxPage.vue` |
| 新夹具自检 | 4 | 0 | 实验来源/引用与 API 形状通过 |
| 既有 runtime 测试 | 175 | 0 | 全部保持绿色 |
| 合计 | 179 | 42 | 33 个缺模块、9 个缺组件，其他错误 0 |

单独运行过夹具自检（退出码 0，4 通过）：

```bash
node --test src/modules/roundtable-v2/runtime/cruxPageFixture.test.mjs
```

在仓库根目录运行冻结校验，前后两次退出码均为 0：

```bash
shasum -a 256 -c /Users/wangzilong/.aimeeting-room/experiments/astra-dev/logs/score-tests.sha > /private/tmp/crux-slice3-frozen-before.log
shasum -a 256 -c /Users/wangzilong/.aimeeting-room/experiments/astra-dev/logs/score-tests.sha > /private/tmp/crux-slice3-frozen-after.log
```

两次均 **61 项 `OK`**。未运行后端测试，因为本轮只涉及前端测试且后端由用户另跑。

待讨论建议、接口形状及 SSR 无法证明的边界详见 `README.md`。本轮没有页面实现，也没有实际请求 model-calls API；不把预期导入失败宣称为对未来实现的运行验证。
