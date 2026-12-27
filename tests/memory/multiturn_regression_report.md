# Multi-turn memory regression

## Root cause
`FollowUpResolver.looksBareTotal` only matched patterns like `总共有多少个` / leading `总数…`,
so elliptical follow-ups such as **「我要的是总数」** / **「要汇总」** / **「加总一下」** were NOT rewritten.
They went to schema linking as-is and failed with 「没法把问题对应到库里的表或字段」.
`AskService` also skipped the clarification bypass for bare-total follow-ups
(`followUpRewrite` lacked `looksBareTotal`).

## Fix
1. Expand `looksBareTotal` for 我要的是总数 / 汇总 / 合计 / 加总 / 总共有多少…
2. `rewriteBareTotal` scans recent history (resolved + user + sqlSummary) for countable topic → `所有{专辑|曲目|…}的总数`
3. `AskService.followUpRewrite` includes `looksBareTotal` so clarification/entity-confirm cannot swallow a rewritten total
4. Unit tests for elliptical totals; live suite A–G

## Files
- `backend/src/main/java/com/mutidataagent/ask/FollowUpResolver.java`
- `backend/src/main/java/com/mutidataagent/ask/AskService.java`
- `backend/src/test/java/com/mutidataagent/ask/FollowUpResolverTest.java`
- `tests/memory/multiturn_regression.py`
- `tests/memory/multiturn_regression_report.md`

## Unit tests
FollowUpResolverTest: **37/37** (incl. bareTotalAfterArtistWorksRewritesToAlbumTotal,
bareTotalRecoversAfterGroupedAlbumBreakdown, bareTotalWithoutHistoryStaysUnchanged,
bareTotalAfterArtistHeadcountUsesArtistTotal)

## Live suite (same-session API :8080)
| Case | Result |
|---|---|
| A. 艺术家有多少人 → 他们有多少作品 → 我要的是总数 (~347) | PASS |
| B. 所有艺术家的专辑总数 (~347) | PASS |
| C. 找出10个艺术家 → 刚找的那10个共有多少作品 (IN-set) | PASS |
| D. BT max range → 那最小的范围是 (display original + rewrite) | PASS |
| E. 有多少个艺术生 → confirm → 275 | PASS |
| F. 增长率是多少 clarify path | PASS |
| G. NEW session bare「总数」 soft fail (not write-DB msg) | PASS |

**Live: 7/7 PASS**

## Health
`/api/health` → **UP** (mysql/postgres/redis/python UP)

Not committed.
