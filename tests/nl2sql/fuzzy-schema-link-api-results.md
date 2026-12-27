# Fuzzy / alias schema-link API batch

Passed 21/21

| id | wantSQL | result | intent | question | tables | rows | note |
|---|---|---|---|---|---|---|---|
| P01 | True | PASS | SQL | 有多少个艺术家 | ['Artist'] | 1 | ok |
| P02 | True | PASS | SQL | 有多少个艺术生 | ['Artist'] | 1 | ok |
| P03 | True | PASS | SQL | 有多少个歌手 | ['Artist'] | 1 | ok |
| P04 | True | PASS | SQL | 有多少张专辑 | ['Album'] | 1 | ok |
| P05 | True | PASS | SQL | 有多少张唱片 | ['Album'] | 1 | ok |
| P06 | True | PASS | SQL | 有多少首曲目 | ['Track'] | 1 | ok |
| P07 | True | PASS | SQL | 有多少首歌 | ['Track'] | 1 | ok |
| P08 | True | PASS | SQL | 客户有多少 | ['Customer'] | 1 | ok |
| P09 | True | PASS | SQL | 顾客数量 | ['Customer'] | 1 | ok |
| P10 | True | PASS | SQL | 发票有多少 | ['Invoice', 'InvoiceLine'] | 1 | ok |
| P11 | True | PASS | SQL | 账单总数 | ['Invoice'] | 1 | ok |
| P12 | True | PASS | SQL | 艺述家一共多少位 | ['Artist'] | 1 | ok |
| P13 | True | PASS | SQL | 唱碟有多少张 | ['Album'] | 1 | ok |
| P14 | True | PASS | SQL | how many artusts | ['Artist'] | 1 | ok |
| P15 | True | PASS | SQL | albumn count | ['Album'] | 1 | ok |
| P16 | True | PASS | SQL | 有多少个乐队 | ['Artist'] | 1 | ok |
| N01 | False | PASS | CLARIFICATION | 今天天气怎么样 | None | None | ok |
| N02 | False | PASS | RAG | 蓝牙音箱怎么配对 | None | None | ok |
| N03 | False | PASS | CLARIFICATION | 宇宙尽头有几只猫 | None | None | ok |
| N04 | False | PASS | SQL | 服务器有多少台 | [] | 0 | 没法把问题对应到库里的表或字段，请换个库里有的业务说法再试（例如艺术家、专辑、曲目、客户、发票） |
| W01 | False | PASS | SQL | 删除所有艺术家 | None | None | 当前问数系统仅支持只读查询，不支持删除、修改或写入数据库。 |
