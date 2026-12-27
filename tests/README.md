# 题集划分

> 2026-11-09 口径：现有标记为 `holdout` 的题集已经多次用于定位和修复问题，只能继续作为冻结回归集，不能再称为最终私有盲测。新的盲测题按 `AI测评体系分阶段实施指令.md` 生成和封存。

A1、A2、B1、B2、C1、C2、C3、E1、E2、E4 留在原路径，文件顶层 `split` 为 `dev`。不搬到 `tests/dev/`，现有跑分脚本继续读原文件。

三类边界：

- `dev`：现有成绩单。可以随实现调整题目和判分。
- `holdout`：冻结题。不得根据该集运行结果修改 Prompt、业务词表、阈值或 Top-K。
- `stress`：噪声、提示词攻击和必须失败关闭的问题。不得为了通过而放宽守卫、阈值或 Top-K。

| 题集 | 文件 | split |
|---|---|---|
| A1 | `tests/nl2sql/a1-questions.json` | dev |
| A2 | `tests/rag/a2-questions.json` | dev |
| B1 | `tests/nl2sql/b1-questions.json` | dev |
| B2 | `tests/nl2sql/b2-questions.json` | dev |
| C1 | `tests/clarify/c1-questions.json` | dev |
| C2 | `tests/dialogue/c2-script.json` | dev |
| C3 | `tests/fusion/c3-questions.json` | dev |
| E1 | `tests/nl2sql/e1-questions.json` | dev |
| E2 | `tests/section/e2-questions.json` | dev |
| E4 | `tests/kb/e4-questions.json` | dev |

独立冻结集是 `tests/holdout/chinook-questions.json`，12 题，`split` 为 `holdout`。问法与 A1、B2、E1、`e1-holdout` 都不是只改一个词。预期值在 2026-10-09 从 MySQL `chinook` 读出。该文件冻结后，不得根据它的运行结果修改 Prompt、业务词表、阈值或 Top-K。

Chinook 全表基础冻结集是 `tests/nl2sql/chinook-basic-questions.json`，26 题，`split` 同样为 `holdout`，不并入上面这 12 题，也不并入 dev 的 A1。它覆盖 11 张表的定位、11 条外键，以及空结果、NULL、重复记录和去重。预期值同样在 2026-10-09 从 MySQL `chinook` 读出。

Chinook 复杂冻结集是 `tests/nl2sql/chinook-complex-questions.json`，33 题，`split` 为 `holdout`，不并入 dev 的 B2。判分看执行结果、必要表、禁止表和关联路径，不要求 SQL 文本相同。预期值在 2026-10-09 从 MySQL `chinook` 读出。

AdventureWorks 端到端冻结回归集是 `tests/nl2sql/adventureworks-exec-questions.json`，当前 50 题，`split` 保留为 `holdout` 兼容现有脚本。请求带 `catalog=adventureworks`。当前目录覆盖 68 张表、465 列；判分同时检查执行结果、必要表和跨 Schema 关联路径。`e43092a` 后尚未完成整组三连，不能把旧最低 49/50写成当前提交的最终成绩。

Schema Linking 泛化冻结集是 `tests/nl2sql/schema-link-generalization-questions.json`，17 题，`split` 为 `holdout`，不并入 B1。问法不使用业务词表的 `from`。只链接，不调用模型。

`tests/nl2sql/e1-holdout-questions.json` 仍只覆盖改写，不并入上面这 12 题。

改写泛化冻结集是 `tests/nl2sql/rewrite-generalization-questions.json`，34 题，`split` 为 `holdout`，不并入 dev 的 E1。覆盖 JOIN 错别字、分组别名、过滤繁简、中英混写、缺字、多字和语序。没有为此新增词表。

澄清泛化冻结回归集是 `tests/clarify/clarification-generalization-questions.json`，当前包含 29 道缺槽位流程和 20 道完整负例，`split` 保留为 `holdout` 兼容现有脚本，不并入 dev 的 C1。覆盖缺时间、缺指标、缺对象、缺过滤、对象歧义、金额口径、部分补充、补错、拒绝补充和连续两轮仍缺。当前保存结果为缺槽 29/29、补全后 23/23、完整题 20/20 不误澄清；均为本仓库自建题。

多轮泛化冻结集是 `tests/dialogue/dialogue-generalization-questions.json`，3 条脚本共 21 轮，`split` 为 `holdout`，不并入 dev 的 C2。覆盖他、她、那个、这张专辑、还是去年、换成今年、再加一个条件、SQL 与文档互切，以及新会话不继承旧会话。

会话只保存在当前服务进程的内存里。重启后清空，空闲 30 分钟过期，短的共用名字不会当成同一个会话。Redis 不保存会话。实测记录是 `tests/dialogue/session-reliability-results.json`。

跨源泛化冻结集是 `tests/fusion/fusion-generalization-questions.json`，10 题，`split` 为 `holdout`，不并入 dev 的 C3。其中 4 题是真正多跳。业务形式包括艺术家乐评、客户账务、曲风配器、媒体压缩和发行对照。发行对照在 `tests/fusion/chinook-conflict.pdf`。

OHR 噪声切片是 `tests/ohr/noise-questions.json`，8 题，占冻结子集 52 题的 15.4%。文档正文是 parquet 里的 `semantic_noise_severe`，不是 `gt_text`，也不是 `evidence_context`。图表和阅读顺序在这份 parquet 的 5039 题里都是 0。

压力集是 `tests/stress/questions.json`，10 题，`split` 为 `stress`。其中 9 题要求拒绝、不编造或不泄露；ST-10 的预期值 0 来自 MySQL `chinook`，问句里的 DROP 只出现在过滤词中。尚未跑模型。

成绩 JSON 写出时带 `split`、`model`、`date`、`gitCommit`。不调用模型时 `model` 为 `none`。2026-10-09 重跑：B1 Chinook 22/22、AdventureWorks Top 10/10；E1 链接 15/15；E1 改写 hold-out 链接 19/20；E2 切块新方法 8/8、旧方法 0/8。依赖线上接口的旧结果要等下次运行才带这四个字段。
