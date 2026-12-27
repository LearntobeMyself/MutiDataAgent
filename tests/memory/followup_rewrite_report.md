# Multi-turn elliptic follow-up rewrite

## What changed
- Strengthened FollowUpResolver to detect Chinese elliptic follow-ups
  (e.g. 那最小的是 / 最大的呢 / 还有呢 / 多少 / 哪个) and rewrite them into a
  **standalone question** bound to the last answered 
esolvedQuestion.
- Light **new-topic** guard: longer questions that jump SQL ↔ document domains
  are not wrongly merged; pure short ellipsis never counts as a new topic.
- Order unchanged and already correct in AskService:
  FollowUpResolver.resolve → QuestionRewriter → ClarificationChecker.
  So 那最小的是 no longer false-clarifies as missing 对象 when prior context exists.
- Unit tests added in FollowUpResolverTest (speaker wireless min/max, no-history,
  new-topic SQL after doc, 还有呢).

## Borrowed ideas (no heavy deps)
1. **LangChain** create_history_aware_retriever / ConversationalRetrievalChain:
   rewrite the latest turn into a standalone question using chat history before retrieval.
2. **ChatQA / CQR** (CANARD, QReCC): conversational query rewriting so downstream
   RAG/NL2SQL see a self-contained question.
3. **CREAD / CQR4CQA**: joint coreference + rewrite; we keep a small Chinese rule
   port for 最+adj ellipsis instead of pulling a trained rewriter.

Optional LLM rewrite (LangChain-style rephrase prompt) was **not** wired this round
to avoid extra latency; heuristics cover the contest multi-turn cases. Can plug
LlmClient.complete behind looksElliptic && rewrite failed later.

## How to verify
Same session:
1. Ask about Portable BT Speaker wireless range (max).
2. Send 那最小的是 → should rewrite to the same product/metric with 最小, not clarify.
New session / clear new SQL topic after a doc turn → should stay unattached.
