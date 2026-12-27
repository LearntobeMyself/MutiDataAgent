# R8 复测结果记录

本目录只提供统一、可复现的结果格式，不包含缺失的评委私有 17 道 RAG 题，也不表示 R8 已完成。

## 校验格式

```powershell
python tests/judge-r8/run_r8.py validate tests/judge-r8/results/raw-example.json
```

## 调用真实接口并保留一条结果

```powershell
python tests/judge-r8/run_r8.py capture `
  --endpoint /api/rag/ask `
  --question-id R8-PROBE-01 `
  --request '{"question":"待复测问题"}' `
  --expected-evidence '{"documentName":"预期文档名","page":1}' `
  --failed
```

`--passed` 或 `--failed` 必须显式指定。失败响应同样保存，不能只保留成功记录。若设置了 `API_TOKEN` 环境变量，脚本会自动附带 Bearer 令牌。

每条记录包含完整 Git SHA、工作树状态、模型、机器信息、完整请求响应、证据块 ID、Embedding/检索/LLM 分段耗时和墙钟耗时。

## 单元测试

```powershell
python -m unittest discover -s tests/judge-r8 -p "test_*.py" -v
```
