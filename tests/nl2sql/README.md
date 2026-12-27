# 问数实验记录

成绩以本目录的 JSON 为准。`赛题对照与冲奖清单.md` 只引用这些文件。

按仓库 `README.md` 的「推荐启动顺序」启动。不要执行 `docker compose down -v`。

## A1 统一入口

- 题目：`a1-questions.json`（`split` 为 `dev`）
- `/api/ask` 结果：`a1-ask-results.json`
- 运行：`python tests/nl2sql/run_a1_ask.py`
- 2026-10-09：SQL 行 10/10，回答 10/10。这不是 `/api/nl2sql` 的子系统成绩。

## B2 统一入口

- 题目：`b2-questions.json`（`split` 为 `dev`）
- `/api/ask` 结果：`b2-ask-results.json`
- 运行：`python tests/nl2sql/run_b2_ask.py`
- 判分与 `run_b2.py` 相同：结果一致，且 `FROM`/`JOIN` 含 `requiredTables`、不含 `forbiddenTables`。
- 2026-10-09：20/20。这不是 `/api/nl2sql` 的子系统成绩。

## E1 统一入口

- 题目：`e1-questions.json`（`split` 为 `dev`）
- `/api/ask` 结果：`e1-ask-results.json`
- 运行：`python tests/nl2sql/run_e1_ask.py`
- 判分与 `run_e1_sql.py` 相同：链接表包含 `expectTable`，执行结果等于 `expectValue`。
- 2026-10-09：链接 15/15，执行 15/15。这不是 `/api/nl2sql` 的子系统成绩。

## 改写泛化

- 题目：`rewrite-generalization-questions.json`（`split` 为 `holdout`，不并入 E1）
- `/api/ask` 结果：`rewrite-generalization-results.json`
- 运行：`python tests/nl2sql/run_rewrite_generalization.py`
- 2026-10-10：34 题，链接 34/34，执行 34/34。没有新增词表。

## B1 Schema Linking

- 题目：`b1-questions.json`
- 结果：`b1-results.json`
- 不调用模型，不执行 SQL。AdventureWorks 只用 `backend/src/main/resources/schema/adventureworks-schema.json` 里的表和字段。
- 2026-10-08 另有 1 题在线执行，结果在 `adventureworks-results.json`。请求 `/api/nl2sql`，正文带 `"catalog": "adventureworks"`。不带该字段时仍查 Chinook。这 1 题不改写 `b1-results.json`。2026-10-09 起 `/api/ask` 使用同一个 `catalog` 字段，默认仍是 Chinook。

在 `backend` 目录执行：

```bash
mvn -q "-Dtest=B1LinkScorecardTest" test
```

PowerShell 里 `-Dtest` 必须加引号。测试读 `b1-questions.json`，通过后覆盖 `b1-results.json`。从仓库根目录或 `backend` 目录运行都可以。

## Schema Linking 泛化

- 题目：`schema-link-generalization-questions.json`（`split` 为 `holdout`，不并入 B1）
- 结果：`schema-link-generalization-results.json`
- 问法不包含 `business-words.json` 的 `from`。只链接，不调用模型，不执行 SQL。

在 `backend` 目录执行：

```bash
mvn -q "-Dtest=SchemaLinkGeneralizationTest" test
```

2026-10-10：17 题，表级 17/17，字段级 17/17，错误关联路径 0。没有改 Prompt、词表、阈值或 Top-K。

同一天验证新增表只改元数据：`NewTableMetadataTest` 在内存目录追加 `Venue`，问句「有多少个场馆？」只链接该表。Prompt 源码不含场馆。结果 `schema-link-metadata-only-results.json`。Chinook 正式目录没有改。

消融：`python tests/nl2sql/run_schema_link_ablation.py`。B2 20 题各跑一次 `schemaScope=linked` 和 `schemaScope=full`，结果 `schema-link-ablation-results.json`。2026-10-10：两边正确 20/20，错误表 0，平均输入 Token 363.9 对 1042.7。

AdventureWorks 同一对照：`python tests/nl2sql/run_adventureworks_ablation.py`。冻结的 50 题，`catalog=adventureworks`，结果 `adventureworks-ablation-results.json`。2026-11-08：linked 50/50，full 48/50，平均输入 Token 770.2 对 6906.8。

## B2 复杂 NL2SQL

- 题目：`b2-questions.json`
- 结果：`b2-results.json`
- 运行脚本：`run_b2.py`

先按 README 启动 Docker 和 Spring Boot，并保证项目根目录 `.env` 里有 LLM 配置。Spring Boot 要从仓库根目录或 `backend` 目录启动。在仓库根目录执行：

```bash
python tests/nl2sql/run_b2.py
```

每题请求 `POST http://localhost:8080/api/nl2sql`。算对需要两件事同时成立：查询结果与预期标量或文本一致；SQL 的 `FROM`/`JOIN` 包含该题 `requiredTables`，且不包含 `forbiddenTables`。结果对但关联表不对，记为失败。

脚本会覆盖 `b2-results.json`。准确率低于 90% 时退出码为 1。模型输出不稳定，新一次运行的正确数可以和上次不同，以新写出的 JSON 为准。
