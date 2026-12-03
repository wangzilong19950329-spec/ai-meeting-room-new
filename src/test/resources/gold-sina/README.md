# 现货黄金新浪回退：测试契约

本轮只新增测试、夹具及说明，不修改生产代码、既有测试或依赖。测试调用真实 `GoldMeetingDomain`、数据解析和到期 judge；HTTP 由 OkHttp 应用拦截器直接返回，不调用 `chain.proceed`，DNS 也会直接报错。不启动服务器、不打开端口、不连接数据库，不请求实际行情或模型。

## 来源与夹具

按用户转述的 2026-12-03 核验结果采用新浪接口：

`https://stock2.finance.sina.com.cn/futures/api/jsonp.php/var%20x=/GlobalFuturesService.getGlobalFuturesDailyKLine?symbol=XAU&_=<anything>`

`sina-xau-daily.txt` 保留已核实的保护注释、`var x=([...]);` 包装和 2026-12-01 整行 OHLC（收盘 3606.410）。其余三行是合成数据；12-03 的 99999 专门用来检查运行中日线被剔除，不能解释为实际报价。数据解析测试设置东财同日收盘 3606.570，能区分实际采用了哪个来源。

较长样本由夹具生成，仅含升序工作日：

- 252 根至 2026-12-01，始于 2025-12-15；251 根为 100，末根为 103。滚动一天的 251 个收益中，250 个为 0、1 个为 +3%；末年日波动率舍入为 0.19%，区间边界 ±1/±2，historyBins 为 C=250/251、E=1/251，其余 0。F-2 中 P50=0.00%、上涨占比=0.40%、样本累计=+3.00%。这些期望不调用生产统计函数计算。
- 1320 根至 2026-12-03，最后一根为运行中价格。先剔除它再取 1300 根，应为 2021-12-09 至 2026-12-02，共 1299 个滚动一天收益。
- 判定日历采用用户核实的差异日期 2022-12-26：东财有该日，新浪没有。其他日期、价格为合成数据；12-23 起算两个交易日，新浪终点为 12-28、价格 103，东财终点为 12-27、价格 80。

不下载或仿造完整的 5186 根真实行情，不把用户给出的价格差异统计当作本次重新核验的结果。

## 待讨论（已按建议测试）

1. **“东财重试一次”有两层含义。** 当前 GoldMeetingDomain 有两次领域取数，底层 `getJson` 每次又最多尝试三次 HTTP。建议保留现有东财行为，避免影响股票路径：200 响应但 klines 为空时为两次 HTTP；连接异常或空回复体时最多六次 HTTP；耗尽后新浪只发一次 HTTP。新浪 401、断连、解析失败均不额外重试。测试分别覆盖这两种东财路径。
2. **坏数据的处理。** 建议新浪出现非正／非有限／缺失收盘价、非法日期、重复、逆序或周末日期时整次取数失败；不排序、去重或丢掉坏行，否则会改变交易日计数。空响应、空数组、错误包装和截断后没有任何已结算日线均按来源不可用处理；格式正常但样本不足仍保留收盘事实并给 HISTORY_TOO_SHORT。格式正常而太短的东财历史也保留当前行为，不额外回退。
3. **到期的未知来源。** 建议缺字段或 null 继续按旧东财逻辑；非空未知值、小写 `sina` 以及显式空串均返回 UNAVAILABLE，不猜来源、不发 HTTP。有效 SINA 只读新浪，EASTMONEY 只读东财；缺失起点也不借用另一来源。
4. **回退原因放在哪里。** 建议把简短中文回退说明及东财最后一次失败原因加入新浪收盘事实和参照事实的 `statement`，确保议员实际能读到；仅新增隐藏元数据不足以满足该要求。两条事实保留 F、singleSource，并标 source=新浪财经。东财路径的事实原文与领域提示词逐字不变，来源字段只加在结果题上。
5. **假 HTTP 的注入边界。** 当前 GoldMeetingDomain 只注入 EastmoneyMarketDataService，后者已承载腾讯备用数据访问。建议新浪访问也沿用该数据访问依赖及 HTTP client；夹具只替换其 HTTP 边界，不指定新增方法名，不 mock 领域选择、解析、统计或 session cut。没有新增 Spring 配置；无需扩展冻结夹具。

## 新测试及断言

`GoldSinaFallbackTest`（29 项）：

| 测试方法 | 项数 | 断言 |
| --- | ---: | --- |
| eastmoneySuccessIncludingItsRetryKeepsTodaysFactsAndStoresItsSource | 2 | 首次成功／一次领域重试成功都不请求新浪；东财事实原文不变，题目保存 EASTMONEY 和对应 priceCaliber。 |
| twoEmptyEastmoneyResponsesFallBackToSinaWithVisibleSourceAndFailureNotes | 1 | E→E→S；生成题目，新浪来源与口径、3606.41 收盘值、两条事实的可见失败原因正确。 |
| transportFailuresExhaustExistingEastmoneyRetriesBeforeTheSingleSinaRequest | 2 | 连接异常、200 空体各耗尽六次东财 HTTP 后只请求一次新浪，并保留对应原因。 |
| twoUnavailableProvidersLeaveOneGapContainingBothReasons | 1 | 新浪 401 时只留一个 G、无题目；reason 为两来源前缀和各自原因，以分号连接。 |
| invalidOrEmptySinaBodiesAreSourceFailuresRatherThanShortHistories | 8 | 空体、空数组、HTML、截断 JSONP、错误根类型、空行对象／null 行均为来源失败，没有伪造收盘事实。 |
| aCorruptRowRejectsTheSeriesWithoutSilentlyChangingItsCalendar | 11 | 非正／缺失／非法价格，非法／缺失／重复／逆序／周末日期整批失败，不静默删行。 |
| validButInsufficientEastmoneyHistoryDoesNotTriggerSina | 1 | 东财短历史仍是 HISTORY_TOO_SHORT，不触发回退。 |
| validButInsufficientSinaHistoryKeepsItsCloseAndReportsTheSampleGap | 1 | 合法新浪短历史保留 3610 收盘，切掉运行中日线后报告 3 bars，不误标来源错误。 |
| theGoldCardHintAndNonGoldDispatchStayUnchanged | 1 | 黄金领域卡提示原文和字段不变；无黄金、其他品种、有股票卡均不在黄金路径判定，不取数。 |
| stockExpiryStillUsesItsTencentFallbackAndNeverSina | 1 | 股票仍走 E→E→腾讯，判定口径为腾讯前复权，不请求新浪。 |

`GoldSinaSessionTest`（10 项）：

| 测试方法 | 项数 | 断言 |
| --- | ---: | --- |
| sinaUsesTheSameSevenAmSessionBoundaryIncludingWeekends | 6 | 06:59／07:00／09:00、周六边界、周一凌晨使用相同 session cut；收盘事实、题目起点与历史终点一致。 |
| theRunningBarIsRemovedBeforeTakingTheLast1300SettledBars | 1 | 先切运行中日线、再取 1300 根；首尾日期、1299 样本数和全 C 分布正确。 |
| historyBinsAndReferencePercentilesComeFromTheSelectedSinaSample | 1 | 新浪手算样本产生题目分布、sigma、样本范围和 F-2 统计，份额和为 1。 |
| theDocumentedJsonpGuardAndDecimalCloseAreReadWithoutExecutingJavascript | 1 | 保护注释及 JSONP 作为数据解析，采用 3606.410 而非东财 3606.570，不执行脚本或访问其他主机。 |
| anEntirelyUnsettledSeriesIsUnavailableRatherThanAnEmptyHistory | 1 | 仅有运行中日线时来源不可用，不把空历史当正常的短历史。 |

`GoldSinaOutcomeSourceTest`（17 项）：

| 测试方法 | 项数 | 断言 |
| --- | ---: | --- |
| aSinaQuestionCountsOnlySinaTradingDaysEvenWhenEastmoneyIsHealthy | 1 | 东财已恢复也只读新浪，按新浪日历计数终点、价格和判定口径。 |
| explicitEastmoneyAndLegacyQuestionsKeepTheExistingCalendar | 3 | EASTMONEY、字段缺失、null 都保留旧东财日历。 |
| aFailedPinnedSinaObservationNeverFallsBackToHealthyEastmoney | 4 | 新浪 401、断连、空数组、格式错误均 UNAVAILABLE，记录原因且只调用新浪一次。 |
| aFailedPinnedOrLegacyEastmoneyObservationNeverUsesHealthySina | 2 | 显式东财及旧题在东财失败后不可判定，不换用正常新浪。 |
| aMissingSinaBaseDateDoesNotBorrowOneFromEastmoney | 1 | 新浪没有起点日期时不可判定，不借东财的日线。 |
| aPinnedSinaQuestionWaitsUntilItsExpiryBarIsSettled | 1 | 到期日线 07:00 前仍 NOT_DUE，07:00 后 DUE。 |
| anUnknownStoredSourceIsUnavailableInsteadOfSilentlyChangingCalendars | 3 | 未知、小写、空串来源不猜测、不请求行情。 |
| aSerializedSinaQuestionStaysOnSinaWhenEastmoneyRecovers | 1 | 回退生成的题目经 JSON 存取后仍使用新浪；判定不改题目内容。 |
| theJudgeRetriesAnUnavailableSinaSourceWithoutStoringAWrongVerdict | 1 | 真实 judge 首次不可用时不写判定；新浪恢复后写正确终点和来源，再读缓存不重复取数／写入。 |

## 验证范围

本轮测试的是领域公共接口、真实 HTTP 数据解析和 judge 对来源失败的处理。数据库存取边界仅用内存 Map 和 mapper mock，JSON 往返保留题目来源；不声称验证数据库迁移、真实供应商可用率、完整会议流程或复盘会议继承父会议期限时跨来源日历的处理。本轮不新增表字段、不运行服务器或模型。

## 本轮运行结果

在仓库根目录执行：

```bash
mvn -o -q test -Dtest='GoldSinaFallbackTest,GoldSinaSessionTest,GoldSinaOutcomeSourceTest,GoldMeetingDomainTest,EastmoneyMarketDataServiceTest,OutcomePriceCaliberTest,StockMeetingDomainHongKongTest,StockMeetingDomainIntradayTest,PriceSeriesHistoryBinsTest' > /private/tmp/gold-sina-tests-final.log 2>&1
```

退出码 1，关键输出：

```text
[ERROR] Tests run: 110, Failures: 48, Errors: 0, Skipped: 0
expected: <EASTMONEY> but was: <null>
expected: <2022-12-28> but was: <2022-12-27>
expected: <UNAVAILABLE> but was: <JUDGED>
```

| 测试类 | 总数 | 绿 | 红 | 原因 |
| --- | ---: | ---: | ---: | --- |
| GoldSinaFallbackTest | 29 | 3 | 26 | 当前不请求新浪、不记录题目来源；空体、解析和数据校验分支需实现回退后继续验证。绿项为东财短历史、卡提示／非黄金分派、股票腾讯回退。 |
| GoldSinaSessionTest | 10 | 0 | 10 | 当前没有新浪路径；显式 SINA 的观察仍拿到东财 3606.57。 |
| GoldSinaOutcomeSourceTest | 17 | 5 | 12 | 当前忽略 priceSource，错误采用东财日历并能写入错误判定。绿项为旧题／显式东财读数及其失败不换源。 |
| GoldMeetingDomainTest | 20 | 20 | 0 | 现有黄金卡、事实、session cut、重试、复盘和判定契约不变。 |
| EastmoneyMarketDataServiceTest | 4 | 4 | 0 | 现有指标与日线校验。 |
| OutcomePriceCaliberTest | 4 | 4 | 0 | 现有价格口径与旧判定说明。 |
| StockMeetingDomainHongKongTest | 5 | 5 | 0 | 港股领域事实和腾讯回退。 |
| StockMeetingDomainIntradayTest | 2 | 2 | 0 | 股票盘中日线截断。 |
| PriceSeriesHistoryBinsTest | 19 | 19 | 0 | 既有历史分布、样本范围和区间边界。 |

合计新增 56 项（8 绿、48 红），既有 54 项全部绿。没有编译或环境错误。首轮命令曾包含不存在的 StockMeetingDomainTest，实际运行了其余 7 类；上述最终命令已用存在的两个股票领域类补齐，并包含新增的空 HTTP 回复用例。

冻结清单在开始和结束均核对成功，92/92 OK：

```bash
shasum -a 256 -c /Users/wangzilong/.aimeeting-room/experiments/astra-dev/logs/mode-tests.sha > /private/tmp/gold-sina-frozen-after.log
```

未修改生产代码、冻结测试或其他会话文件，未执行 git 写操作。
