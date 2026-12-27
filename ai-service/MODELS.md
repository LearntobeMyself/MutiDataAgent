# BGE 本地权重说明

目标目录：`ai-service/models/bge-large-zh-v1.5/`（需含 `config.json`）。

准备命令（在仓库根目录）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\download-bge.ps1
```

- 已存在权重：直接跳过
- 本机已有同款 hub 缓存：创建 junction，不重复下载
- 否则：通过 hf-mirror 下载开源模型 `BAAI/bge-large-zh-v1.5`

运行时由 `app/bge_embedder.py` 离线加载；不要在业务进程里联网拉模型。
