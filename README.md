# MutiDataAgent

> 多模态数据驱动的可解释精准问数 / 问答智能体

MutiDataAgent 面向“自然语言问数”和“文档问答”两类任务：用户可以用自然语言查询业务数据库，也可以对已入库的多模态文档提问。项目重点解决两个工程问题：**问数结果如何判定正确、如何复现**，以及**模型输出如何受控、可追溯、可运维**。

名称沿用了项目题目；当前公开版本实现的是 **单 Agent 外层路由 + 多工具调用**，没有宣称实现 Multi-Agent 或 Planner。

## 核心能力

- **SQL Tool**：自然语言转 SQL，支持 Chinook（MySQL）与 AdventureWorks（PostgreSQL）两套目录，按问题做 Schema Linking，只把命中的表描述交给模型。
- **RAG Tool**：基于 PostgreSQL + pgvector 的文档检索与问答，覆盖 PDF、扫描件和常见办公文档；扫描页文字不足时调用 PaddleOCR，使用 BGE 做向量化。
- **Tool Calling**：`/api/ask` 与流式 `/api/ask/stream`，模型可选择 SQL 或 RAG，并支持连续工具调用、多轮澄清与会话记忆。
- **安全与可解释**：入口写意图拒绝、只读 SQL Guard、只读数据库账号三层防护；SQL / RAG 内部保留推理与依据 Trace，回答可展示来源。
- **评测与复现**：测试集按 dev / holdout / stress 分层，保留冻结基线与消融结果；结果记录模型、数据集哈希和指标口径，避免把一次性输出当成结论。
- **工程化交付**：Docker Compose 编排数据库、向量库、缓存与模型服务；前端提供问答、模型配置、文档入库和系统状态页面。

## 技术栈

| 层次 | 技术 |
|---|---|
| 后端 | Java 21、Spring Boot、Maven 多模块、MyBatis-Plus |
| 前端 | Vue 3、Vite、Element Plus、ECharts |
| AI 服务 | Python、FastAPI、BGE、PaddleOCR |
| 数据与检索 | MySQL、PostgreSQL、pgvector、Redis |
| 部署与测试 | Docker Compose、JUnit 5、接口/评测脚本、压测与消融实验 |

## 目录结构

```text
.
├── backend/                 # Spring Boot 后端、SQL 防护、路由与测试
├── frontend/                # Vue 3 前端
├── ai-service/              # FastAPI 检索、向量化与 OCR 服务
├── docker/                  # 数据库与向量库初始化脚本
├── scripts/                 # 环境检查、启动、入库与校验脚本
├── tests/                   # NL2SQL、RAG、安全、稳定性等评测脚本与文本结果
├── docker-compose.yml
├── .env.example             # 无真实密钥的配置模板
└── README.md
```

## 本地运行（概览）

本仓库是**公开源码快照**，用于代码展示与复现实验思路，不是包含全部运行资产的比赛提交包。真实 `.env`、模型权重、图数据库、第三方文档、大型数据集、构建产物和日志均未上传。

如需在本地运行，至少需要准备：

1. Java 21、Maven 3.9+、Node.js 22+、npm、Python 3.11+、Docker；
2. 复制 `.env.example` 为 `.env`，填写自己的 `LLM_API_KEY`，并将配置与初始化 SQL 中所有 `change_me` 密码替换为一致的本地随机口令；
3. 准备 MySQL / PostgreSQL + pgvector / Redis，以及 BGE 模型权重；OCR 依赖按 `ai-service/requirements.txt` 安装；
4. 参考 `scripts/` 中的环境检查、数据库初始化和服务启动脚本，按本机环境调整后运行。

后端测试位于 `backend/src/test`，评测脚本位于 `tests/`。涉及外部模型、数据库或私有数据的测试需要先配置环境，不能默认保证开箱即用。

## AI 协作说明

本项目由我独立开发。开发过程中主动使用 AI 编程助手参与代码生成、重构、测试补充、问题定位与文档整理；需求定义、技术选型、架构与数据设计、结果验证和最终交付由我负责。

AI 输出不是“生成即完成”：关键改动通过编译、自动化测试、接口实测、消融或结果复现进行复核。本项目保留的问题定义、测试脚本、评测口径与问题定位记录，用于说明**我负责什么、AI 参与什么、如何验收**。

## 公开范围说明

- 本仓库为清理后的**全新快照**，不包含原始开发历史，避免历史配置泄露。
- 未包含 `.env`、真实 API Key、数据库密码、私有数据、模型权重与第三方受版权保护材料。
- 仅保留项目自主编写的代码、配置模板、测试与脱敏后的文档。
- 自测结果只代表项目自测口径，不代表赛事主办方成绩。

## 相关链接

- 作者 GitHub：[LearntobeMyself](https://github.com/LearntobeMyself)
- 其他项目：[RiskLendPro](https://github.com/LearntobeMyself/RiskLendPro) · [学屿后端](https://github.com/LearntobeMyself/xueyu-backend)
