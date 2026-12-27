# Entity confirm API tests

Passed **8/8**

## Policy

- Fuzzy edit-distance (SchemaLinker): **ask confirm**, never silent link
- business-words `近音错别字` / `英文错拼`: **ask confirm**, not auto-rewrite
- Curated `别名` / `错别字` / `简繁` + schema exact aliases (歌手/顾客): **auto**

## Results

| id | pass | intent | detail |
|---|---|---|---|
| T1_fuzzy_confirm | PASS | CLARIFICATION | 库里没有「艺术生」；您是不是指「艺术家」？例如：有多少个艺术家。你可以这样补充，例如：是的，指艺术家；有多少个艺术家。 |
| T2_after_confirm | PASS | SQL | 数据库中共有 **275** 位艺术家。 |
| T3_exact_artist | PASS | SQL | 数据库中共有 **275** 位艺术家。 |
| T4_customer_alias | PASS | SQL | 数据库中共有 **59** 位顾客。 |
| T5_fragment_confirm_not_metric | PASS |  | 库里没有「艺术生」；您是不是指「艺术家」？例如：我说的艺术家。你可以这样补充，例如：是的，指艺术家；我说的艺术家。 |
| T6_singer_exact_alias | PASS | SQL | 数据库中共有 **275** 位歌手。 |
| T7_chip_full_question | PASS | SQL | 数据库中共有 **275 位**艺术家。 |
| T8_single_confirm_route | PASS | CLARIFICATION | route_names=['EntityConfirm'] |
