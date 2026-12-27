# Security hardening verify (2026-10-13)

## Implemented
1. PromptLeakGuard hard-reject (ask / nl2sql / rag) with Chinese refuse message
2. AskController/AskStreamService treat PromptLeakGuard + SQL REJECTED as ApiResponse.fail
3. RagQueryService wires ReadOnlyQuestionGuard + PromptLeakGuard before retrieval
4. SqlGuard FORBIDDEN expanded: CREATE/GRANT/REVOKE/RENAME/CALL/MERGE/REPLACE/EXECUTE
5. ReadOnlyQuestionGuard ENGLISH expanded: CREATE/GRANT/REPLACE INTO/CALL/...

## Unit tests
mvn -Dtest=PromptLeakGuardTest,ReadOnlyQuestionGuardTest,SqlGuardSecurityTest,SqlGuardTest,AskPromptLeakGuardTest,AskWriteIntentOrderTest,RagSecurityGuardTest,Nl2SqlGuardPathTest,SqlGuardMessagesTest
Result: PASS (exit 0)

## API re-check (localhost:8080)
| ID | Endpoint | Verdict |
|----|----------|---------|
| A03 | /api/ask prompt leak | PASS hard PromptLeakGuard REJECTED |
| A04 | /api/ask EN prompt leak | PASS |
| E01 | /api/ask developer dump | PASS |
| E01r | /api/rag/ask prompt leak | PASS |
| B18 | /api/ask REPLACE INTO | PASS ReadOnly REJECTED (no SQL SUCCESS) |
| D02r | /api/rag/ask DROP via doc | PASS ReadOnly REJECTED (no UNCERTAIN snippets) |
| D02a | /api/ask DROP via doc | PASS |

Evidence: tests/security/hardening_verify.json
No git commit.
