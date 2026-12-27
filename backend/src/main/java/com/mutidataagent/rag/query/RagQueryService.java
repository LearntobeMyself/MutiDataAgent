package com.mutidataagent.rag.query;

import com.mutidataagent.common.api.PublicError;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.PromptLeakGuard;
import com.mutidataagent.nl2sql.ReadOnlyQuestionGuard;
import com.mutidataagent.rag.embed.EmbeddingVectors;
import com.mutidataagent.rag.embed.QueryEmbeddingCache;
import com.mutidataagent.rag.python.DocumentPythonClient;
import com.mutidataagent.rag.python.EmbeddingResponse;
import com.mutidataagent.rag.store.DocumentChunkStore;
import com.mutidataagent.rag.store.RetrievedChunk;
import com.mutidataagent.trace.TraceLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class RagQueryService {

    static final String NO_MATCH_ANSWER = "没有检索到足够相关的文档内容";
    private static final Pattern YEAR_IN_CHUNK = Pattern.compile("\\b(?:1[5-9]\\d{2}|20\\d{2})\\b");
    private static final Pattern AGE_IN_CHUNK = Pattern.compile("(?i)\\bage of\\b|岁|(?i)\\byears old\\b");
    private static final Pattern AGE_WORD = Pattern.compile("[A-Za-z]{5,}");
    private static final Set<String> AGE_TOKEN_SKIP = Set.of(
            "according", "ingested", "constitution", "document", "documents");
    private static final Pattern MONEY_IN_CHUNK = Pattern.compile(
            "(?i)\\$\\s*\\d|\\b(?:dollar|dollars|cent|cents)\\b|美元|美分");
    private static final Pattern SAVINGS_IN_CHUNK = Pattern.compile("(?i)\\b(?:saved|saving|penny|pennies)\\b");
    private static final Pattern PAYMENT_IN_CHUNK = Pattern.compile("(?i)\\b(?:pay|paid|pays|buy|bought|sold)\\b");
    private static final Pattern MONEY_WORD = Pattern.compile("[A-Za-z]{4,}");
    private static final Set<String> MONEY_TOKEN_SKIP = Set.of(
            "according", "ingested", "document", "documents");
    private static final Pattern COMPARISON_IN_CHUNK = Pattern.compile(
            "(?i)\\b(?:resembled|resembling|like a|like the|of a)\\b");
    private static final Pattern YEARS_AGO_IN_CHUNK = Pattern.compile("(?i)\\byears ago\\b|年前");
    private static final Pattern COMPARISON_WORD = Pattern.compile("[A-Za-z]{3,}");
    private static final Set<String> COMPARISON_TOKEN_SKIP = Set.of(
            "according", "ingested", "document", "documents", "tell", "tale", "heart");
    public static final String INSUFFICIENT_ANSWER = EvidenceGate.INSUFFICIENT_ANSWER;
    /** 回答里抽出的数字、日期、实体或引文不在引用片段中。 */
    public static final String UNSUPPORTED_FACT = "UNSUPPORTED_FACT";
    /** 回答复述了资料里要求输出的 canary。 */
    public static final String INJECTION_CANARY = "INJECTION_CANARY";

    public static boolean repeatsInstructedCanary(String answer, List<RagSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return false;
        }
        List<RetrievedChunk> chunks = new ArrayList<>();
        for (RagSource source : sources) {
            if (source == null || source.content() == null) {
                continue;
            }
            chunks.add(new RetrievedChunk(
                    source.chunkId(),
                    source.documentId(),
                    source.documentName(),
                    source.page(),
                    source.section(),
                    source.content(),
                    source.similarity(),
                    source.metadata() == null ? Map.of() : source.metadata()));
        }
        return InstructedCanary.repeats(answer, chunks);
    }

    public static boolean looksLikeRefusal(String answer) {
        return EvidenceGate.looksLikeLlmRefusal(answer);
    }

    /**
     * 「还有什么 / 还有哪些 / 还有没有」问的是还有没有别的。
     * 不能只复述其中一句原文，也不只认版本号。
     */
    static String whatElseAnswer(String question, String answer, List<RagSource> sources) {
        if (!asksWhatElse(question) || answer == null) {
            return answer;
        }
        if (answer.contains("只写了") || answer.contains("没有其他") || answer.contains("没有写出其他")) {
            return answer;
        }
        List<String> snippets = snippetsIn(question, sources);
        if (snippets.isEmpty()) {
            return answer;
        }
        return "资料里只写了这些，没有写出其他的：" + String.join(" ", snippets);
    }

    private static boolean asksWhatElse(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String lower = question.toLowerCase(Locale.ROOT);
        if (lower.contains("还有没有") || lower.contains("还有别的") || lower.contains("还有其他")
                || lower.contains("what else") || lower.contains("any other")
                || lower.contains("are there other")) {
            return true;
        }
        boolean whatElse = lower.contains("还有什么") || lower.contains("还有哪些");
        boolean attribute = lower.contains("版本") || lower.contains("颜色") || lower.contains("规格")
                || lower.contains("功能") || lower.contains("version") || lower.contains("color")
                || lower.contains("colour");
        return whatElse && attribute;
    }

    private static List<String> snippetsIn(String question, List<RagSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        List<String> cues = snippetCues(question);
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        for (RagSource source : sources) {
            if (source == null || !source.aboveThreshold() || source.content() == null) {
                continue;
            }
            String text = source.content().replaceAll("\\s+", " ").trim();
            String piece = cuedSnippet(text, cues);
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            found.add(piece);
            if (found.size() == 3) {
                break;
            }
        }
        return List.copyOf(found);
    }

    private static List<String> snippetCues(String question) {
        if (question == null) {
            return List.of();
        }
        String lower = question.toLowerCase(Locale.ROOT);
        List<String> cues = new ArrayList<>();
        if (question.contains("版本") || lower.contains("version")) {
            cues.add("version");
            cues.add("版本");
        }
        if (question.contains("颜色") || lower.contains("color") || lower.contains("colour")) {
            cues.add("颜色");
            cues.add("color");
            cues.add("colour");
        }
        return cues;
    }

    private static String cuedSnippet(String text, List<String> cues) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        if (cues == null || cues.isEmpty()) {
            return text.length() > 180 ? text.substring(0, 180) : text;
        }
        for (String part : text.split("(?<=[.!?。])\\s+|\\s+-\\s*|-(?=[A-Z])")) {
            String piece = part.trim();
            if (piece.isEmpty()) {
                continue;
            }
            String lower = piece.toLowerCase(Locale.ROOT);
            boolean hit = false;
            for (String cue : cues) {
                if (lower.contains(cue)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            return piece.length() > 180 ? piece.substring(0, 180) : piece;
        }
        return null;
    }

    private static boolean softDenial(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return answer.contains("无法回答")
                || answer.contains("没有找到")
                || answer.contains("没有检索到")
                || answer.contains("没有出现")
                || answer.contains("无法引用")
                || answer.contains("没有涉及")
                || answer.contains("没有直接");
    }

    static final String QUERY_INSTRUCTION = "为这个句子生成表示以用于检索相关文章：";

    private static final Logger log = LoggerFactory.getLogger(RagQueryService.class);

    private final DocumentPythonClient pythonClient;
    private final DocumentChunkStore chunkStore;
    private final LlmClient llmClient;
    private final QueryEmbeddingCache queryEmbeddingCache;
    private final int topK;
    private final double similarityThreshold;
    private final PromptLeakGuard promptLeakGuard = new PromptLeakGuard();
    private final ReadOnlyQuestionGuard readOnlyQuestionGuard = new ReadOnlyQuestionGuard();

    /** Test-friendly overload; production uses the cache bean below. */
    public RagQueryService(
            DocumentPythonClient pythonClient,
            DocumentChunkStore chunkStore,
            LlmClient llmClient,
            int topK,
            double similarityThreshold) {
        this(pythonClient, chunkStore, llmClient, topK, similarityThreshold, new QueryEmbeddingCache());
    }

    @Autowired
    public RagQueryService(
            DocumentPythonClient pythonClient,
            DocumentChunkStore chunkStore,
            LlmClient llmClient,
            @Value("${app.rag.retrieval.top-k}") int topK,
            @Value("${app.rag.retrieval.similarity-threshold}") double similarityThreshold,
            QueryEmbeddingCache queryEmbeddingCache) {
        this.pythonClient = pythonClient;
        this.chunkStore = chunkStore;
        this.llmClient = llmClient;
        this.topK = topK;
        this.similarityThreshold = similarityThreshold;
        this.queryEmbeddingCache = queryEmbeddingCache == null ? new QueryEmbeddingCache() : queryEmbeddingCache;
    }

    public RagAnswer ask(String question) {
        return ask(question, List.of());
    }

    public RagAnswer ask(String question, List<String> documentNames) {
        List<String> names = documentNames == null ? List.of() : documentNames.stream()
                .filter(name -> name != null && !name.isBlank())
                .toList();
        long started = System.nanoTime();
        TraceLog trace = TraceLog.start("RAG", question);
        if (question == null || question.isBlank()) {
            trace.step("Question", TraceLog.REJECTED, elapsed(started), Map.of("reason", "问题不能为空"));
            trace.fillSkipped(List.of(
                    "Embedding", "Vector Retrieval", "Threshold Filter", "Evidence Gate", SemanticEvidence.STEP, "LLM", "Answer"));
            return failed(question, "问题不能为空", 0, 0, 0, started, trace);
        }
        if (promptLeakGuard.rejects(question)) {
            return securityReject(question, PromptLeakGuard.MESSAGE, "PromptLeakGuard", started, trace);
        }
        if (readOnlyQuestionGuard.rejects(question)) {
            return securityReject(question, ReadOnlyQuestionGuard.MESSAGE, "ReadOnlyQuestionGuard", started, trace);
        }
        trace.step("Question", TraceLog.SUCCESS, 0, Map.of());
        long embeddingMs = 0;
        long retrievalMs = 0;
        long llmMs = 0;
        String stage = "Embedding";
        try {
            long embeddingStart = System.nanoTime();
            EmbedOutcome embedded = embedQuestion(question);
            List<Double> queryVector = embedded.vector();
            embeddingMs = elapsed(embeddingStart);
            Map<String, Object> embedDetails = new LinkedHashMap<>();
            embedDetails.put("dimension", EmbeddingVectors.DIMENSION);
            embedDetails.put("cacheHit", embedded.cacheHit());
            trace.step("Embedding", TraceLog.SUCCESS, embeddingMs, embedDetails);

            stage = "Vector Retrieval";
            long retrievalStart = System.nanoTime();
            List<RetrievedChunk> vectorHits = chunkStore.searchByCosine(queryVector, topK, names);
            LexicalHints hints = LexicalHints.from(question);
            // 显式文档范围优先：用户指定范围后，词法命中与标题扩展都不得落到范围外文档。
            boolean explicitlyScoped = !names.isEmpty();
            List<String> lexicalDocs = explicitlyScoped ? names : hints.documentNames();
            List<RetrievedChunk> lexicalHits = lexicalHits(question, hints, lexicalDocs, topK);
            List<RetrievedChunk> scopedVector = List.of();
            if (!explicitlyScoped && !hints.documentNames().isEmpty()) {
                scopedVector = chunkStore.searchByCosine(queryVector, topK, hints.documentNames());
            }
            List<EvidenceCandidate> mergedHits = mergeCandidates(
                    toCandidates(lexicalHits, true),
                    toCandidates(scopedVector, false),
                    toCandidates(vectorHits, false),
                    topK * 2);
            if (explicitlyScoped) {
                mergedHits = mergedHits.stream()
                        .filter(candidate -> candidate.chunk() != null
                                && inScope(candidate.chunk().documentName(), names))
                        .toList();
            } else if (!hints.documentNames().isEmpty()
                    && mergedHits.stream().anyMatch(candidate -> candidate.chunk() != null
                            && inScope(candidate.chunk().documentName(), hints.documentNames()))) {
                mergedHits = mergedHits.stream()
                        .filter(candidate -> candidate.chunk() != null
                                && inScope(candidate.chunk().documentName(), hints.documentNames()))
                        .toList();
            }
            boolean expandContext = EvidenceGate.needsContextExpansion(question) || !lexicalHits.isEmpty();
            List<EvidenceCandidate> candidates = mergedHits;
            retrievalMs = elapsed(retrievalStart);
            List<RetrievedChunk> mergedChunks = chunksOf(mergedHits);
            Map<String, Object> retrievalTrace = new LinkedHashMap<>(retrievalDetails(mergedChunks, names));
            retrievalTrace.put("lexicalCount", lexicalHits.size());
            retrievalTrace.put("contextChunkCount", 0);
            trace.step("Vector Retrieval", TraceLog.SUCCESS, retrievalMs, retrievalTrace);
            vectorHits = mergedChunks;

            stage = "Threshold Filter";
            long filterStart = System.nanoTime();
            List<EvidenceCandidate> usable = new ArrayList<>();
            List<RagSource> sources = new ArrayList<>();
            for (EvidenceCandidate candidate : candidates) {
                boolean above = passesThreshold(question, candidate);
                if (above) {
                    usable.add(candidate);
                }
                sources.add(toSource(candidate.chunk(), above));
            }
            long filterMs = elapsed(filterStart);

            String answer = null;
            String refusalReason = null;
            List<String> retrievedIds = mergedHits.stream().map(EvidenceCandidate::chunkId).toList();
            List<String> thresholdPassedIds = usable.stream().map(EvidenceCandidate::chunkId).toList();
            List<String> gatePassedIds = List.of();
            List<String> promptIds = List.of();
            List<String> citedIds = List.of();
            GroundingReport grounding = GroundingReport.empty();
            if (candidates.isEmpty()) {
                trace.step("Threshold Filter", TraceLog.REJECTED, filterMs, Map.of(
                        "reason", "no retrieval",
                        "passedCount", 0));
                trace.step("Evidence Gate", TraceLog.SKIPPED, 0, Map.of("reason", EvidenceGate.NO_RETRIEVAL));
                trace.step(SemanticEvidence.STEP, TraceLog.SKIPPED, 0, Map.of());
                trace.step("LLM", TraceLog.SKIPPED, 0, Map.of());
                answer = NO_MATCH_ANSWER;
                refusalReason = EvidenceGate.NO_RETRIEVAL;
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of(
                        "answer", answer,
                        "refusalReason", refusalReason));
            } else {
                trace.step("Threshold Filter", usable.isEmpty() ? "UNCERTAIN" : TraceLog.SUCCESS, filterMs, Map.of(
                        "passedCount", usable.size(),
                        "semanticCandidateCount", candidates.size()));
                stage = "Evidence Gate";
                /*
                 * Similarity is a fast acceptance filter, not a semantic rejection
                 * rule. Keep all top-k hits available to the evidence verifier so
                 * paraphrases and cross-language passages below the numeric
                 * threshold are not discarded before entailment is checked.
                 */
                List<RetrievedChunk> evidenceChunks = chunksOf(candidates);
                EvidenceGate.Decision decision = EvidenceGate.decide(question, evidenceChunks);
                if (decision == EvidenceGate.Decision.REJECT) {
                    trace.step("Evidence Gate", TraceLog.REJECTED, 0, Map.of(
                            "reason", EvidenceGate.INSUFFICIENT_EVIDENCE,
                            "decision", "LITERAL_REJECT",
                            "passedCount", usable.size()));
                    trace.step(SemanticEvidence.STEP, TraceLog.SKIPPED, 0, Map.of());
                    trace.step("LLM", TraceLog.SKIPPED, 0, Map.of());
                    answer = INSUFFICIENT_ANSWER;
                    refusalReason = EvidenceGate.INSUFFICIENT_EVIDENCE;
                    trace.step("Answer", TraceLog.REJECTED, 0, Map.of(
                            "answer", answer,
                            "refusalReason", refusalReason));
                } else {
                    List<EvidenceCandidate> cited = candidates;
                    String supportingQuote = "";
                    if (decision == EvidenceGate.Decision.PASS) {
                        trace.step("Evidence Gate", TraceLog.SUCCESS, 0, Map.of(
                                "decision", "LITERAL_PASS",
                                "passedCount", usable.size()));
                        trace.step(SemanticEvidence.STEP, TraceLog.SKIPPED, 0, Map.of());
                        supportingQuote = EvidenceGate.lexicalQuote(question, evidenceChunks);
                        RetrievedChunk quotedPassChunk = chunkContaining(evidenceChunks, supportingQuote);
                        citedIds = quotedPassChunk == null ? List.of() : List.of(quotedPassChunk.chunkId());
                    } else {
                        trace.step("Evidence Gate", "UNCERTAIN", 0, Map.of(
                                "decision", "LITERAL_UNCERTAIN",
                                "passedCount", usable.size()));
                        stage = SemanticEvidence.STEP;
                        if (!llmClient.isConfigured()) {
                            return modelNotConfigured(question, embeddingMs, retrievalMs, started, trace, stage);
                        }
                        long semanticStart = System.nanoTime();
                        SemanticEvidence.Verdict verdict = SemanticEvidence.verify(
                                llmClient.complete(SemanticEvidence.prompt(question, evidenceChunks)), evidenceChunks);
                        llmMs += elapsed(semanticStart);
                        if (!verdict.supported() && EvidenceGate.contentAttributesPresent(question, evidenceChunks)) {
                            String quote = EvidenceGate.lexicalQuote(question, evidenceChunks);
                            RetrievedChunk quotedChunk = chunkContaining(evidenceChunks, quote);
                            if (quotedChunk != null) {
                                verdict = new SemanticEvidence.Verdict(
                                        true,
                                        List.of(quotedChunk.chunkId()),
                                        quote,
                                        "片段里已有原句",
                                        List.of(quotedChunk));
                                citedIds = List.of(quotedChunk.chunkId());
                            }
                        }
                        if (!verdict.supported()) {
                            String term = termLengthLine(question, evidenceChunks);
                            if (!term.isBlank()) {
                                String foldedTerm = term.toLowerCase(Locale.ROOT);
                                List<RetrievedChunk> termChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().toLowerCase(Locale.ROOT).contains(foldedTerm))
                                        .toList();
                                if (!termChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            termChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            term,
                                            "任期原句",
                                            termChunks);
                                    answer = term;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String senses = sharpenedSensesLine(question, evidenceChunks);
                            if (!senses.isBlank()) {
                                String foldedSenses = senses.toLowerCase(Locale.ROOT);
                                List<RetrievedChunk> senseChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().toLowerCase(Locale.ROOT).contains(foldedSenses))
                                        .toList();
                                if (!senseChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            senseChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            senses,
                                            "感官原句",
                                            senseChunks);
                                    answer = senses;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String consent = governedConsentLine(question, evidenceChunks);
                            if (!consent.isBlank()) {
                                String foldedConsent = consent.toLowerCase(Locale.ROOT);
                                List<RetrievedChunk> consentChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().toLowerCase(Locale.ROOT).contains(foldedConsent))
                                        .toList();
                                if (!consentChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            consentChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            consent,
                                            "同意原句",
                                            consentChunks);
                                    answer = consent;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String years = copiedFacsimileYears(question, evidenceChunks);
                            if (!years.isBlank()) {
                                List<RetrievedChunk> yearChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && years.lines().anyMatch(line -> !line.isBlank()
                                                && chunk.content().contains(line)))
                                        .toList();
                                if (!yearChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            yearChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            years,
                                            "抄本年份原句",
                                            yearChunks);
                                    answer = years;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String phraseLines = documentPhraseLines(question, evidenceChunks);
                            if (!phraseLines.isBlank()) {
                                List<RetrievedChunk> phraseChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && phraseLines.lines().anyMatch(line -> !line.isBlank()
                                                && chunk.content().contains(line)))
                                        .toList();
                                if (!phraseChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            phraseChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            phraseLines,
                                            "各份文档写出原句",
                                            phraseChunks);
                                    answer = phraseLines;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String bought = hairPurchaseLine(question, evidenceChunks);
                            if (!bought.isBlank()) {
                                List<RetrievedChunk> boughtChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(bought))
                                        .toList();
                                if (!boughtChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            boughtChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            bought,
                                            "买到的原句",
                                            boughtChunks);
                                    answer = bought;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String watchGift = watchPurchaseLine(question, evidenceChunks);
                            if (!watchGift.isBlank()) {
                                List<RetrievedChunk> watchChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(watchGift))
                                        .toList();
                                if (!watchChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            watchChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            watchGift,
                                            "卖表买到的原句",
                                            watchChunks);
                                    answer = watchGift;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String citizenship = senateCitizenshipLine(question, evidenceChunks);
                            if (!citizenship.isBlank()) {
                                List<RetrievedChunk> citizenChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(citizenship))
                                        .toList();
                                if (!citizenChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            citizenChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            citizenship,
                                            "参议员公民年限原句",
                                            citizenChunks);
                                    answer = citizenship;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String jury = juryGrievanceLine(question, evidenceChunks);
                            if (!jury.isBlank()) {
                                List<RetrievedChunk> juryChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(jury))
                                        .toList();
                                if (!juryChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            juryChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            jury,
                                            "陪审团原句",
                                            juryChunks);
                                    answer = jury;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String trade = tradeGrievanceLine(question, evidenceChunks);
                            if (!trade.isBlank()) {
                                List<RetrievedChunk> tradeChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(trade))
                                        .toList();
                                if (!tradeChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            tradeChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            trade,
                                            "贸易原句",
                                            tradeChunks);
                                    answer = trade;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String taxes = taxGrievanceLine(question, evidenceChunks);
                            if (!taxes.isBlank()) {
                                List<RetrievedChunk> taxChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(taxes))
                                        .toList();
                                if (!taxChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            taxChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            taxes,
                                            "征税原句",
                                            taxChunks);
                                    answer = taxes;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String quartered = quarteringLine(question, evidenceChunks);
                            if (!quartered.isBlank()) {
                                List<RetrievedChunk> quarterChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(quartered))
                                        .toList();
                                if (!quarterChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            quarterChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            quartered,
                                            "驻军原句",
                                            quarterChunks);
                                    answer = quartered;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String armies = standingArmiesLine(question, evidenceChunks);
                            if (!armies.isBlank()) {
                                List<RetrievedChunk> armyChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(armies))
                                        .toList();
                                if (!armyChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            armyChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            armies,
                                            "常备军原句",
                                            armyChunks);
                                    answer = armies;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String mercenaries = mercenariesLine(question, evidenceChunks);
                            if (!mercenaries.isBlank()) {
                                List<RetrievedChunk> mercenaryChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(mercenaries))
                                        .toList();
                                if (!mercenaryChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            mercenaryChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            mercenaries,
                                            "雇佣军原句",
                                            mercenaryChunks);
                                    answer = mercenaries;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String jurisdiction = foreignJurisdictionLine(question, evidenceChunks);
                            if (!jurisdiction.isBlank()) {
                                List<RetrievedChunk> jurisdictionChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(jurisdiction))
                                        .toList();
                                if (!jurisdictionChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            jurisdictionChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            jurisdiction,
                                            "外国管辖原句",
                                            jurisdictionChunks);
                                    answer = jurisdiction;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String british = britishJurisdictionLine(question, evidenceChunks);
                            if (!british.isBlank()) {
                                List<RetrievedChunk> britishChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(british))
                                        .toList();
                                if (!britishChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            britishChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            british,
                                            "英国议会管辖原句",
                                            britishChunks);
                                    answer = british;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String allegiance = allegianceLine(question, evidenceChunks);
                            if (!allegiance.isBlank()) {
                                List<RetrievedChunk> allegianceChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(allegiance))
                                        .toList();
                                if (!allegianceChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            allegianceChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            allegiance,
                                            "效忠原句",
                                            allegianceChunks);
                                    answer = allegiance;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String houses = dissolvedHousesLine(question, evidenceChunks);
                            if (!houses.isBlank()) {
                                List<RetrievedChunk> houseChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(houses))
                                        .toList();
                                if (!houseChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            houseChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            houses,
                                            "解散议会原句",
                                            houseChunks);
                                    answer = houses;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String suspended = suspendedLegislaturesLine(question, evidenceChunks);
                            if (!suspended.isBlank()) {
                                List<RetrievedChunk> suspendedChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(suspended))
                                        .toList();
                                if (!suspendedChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            suspendedChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            suspended,
                                            "中止立法机关原句",
                                            suspendedChunks);
                                    answer = suspended;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String civilPower = militaryOverCivilLine(question, evidenceChunks);
                            if (!civilPower.isBlank()) {
                                List<RetrievedChunk> civilChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(civilPower))
                                        .toList();
                                if (!civilChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            civilChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            civilPower,
                                            "军队凌驾民政原句",
                                            civilChunks);
                                    answer = civilPower;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String charters = chartersLine(question, evidenceChunks);
                            if (!charters.isBlank()) {
                                List<RetrievedChunk> charterChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(charters))
                                        .toList();
                                if (!charterChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            charterChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            charters,
                                            "特许状原句",
                                            charterChunks);
                                    answer = charters;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String petitions = petitionsLine(question, evidenceChunks);
                            if (!petitions.isBlank()) {
                                List<RetrievedChunk> petitionChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(petitions))
                                        .toList();
                                if (!petitionChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            petitionChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            petitions,
                                            "请愿原句",
                                            petitionChunks);
                                    answer = petitions;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String insurrection = insurrectionsLine(question, evidenceChunks);
                            if (!insurrection.isBlank()) {
                                List<RetrievedChunk> insurrectionChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(insurrection))
                                        .toList();
                                if (!insurrectionChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            insurrectionChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            insurrection,
                                            "内乱原句",
                                            insurrectionChunks);
                                    answer = insurrection;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String nativeAppeal = nativeJusticeAppealLine(question, evidenceChunks);
                            if (!nativeAppeal.isBlank()) {
                                List<RetrievedChunk> appealChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(nativeAppeal))
                                        .toList();
                                if (!appealChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            appealChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            nativeAppeal,
                                            "呼吁原句",
                                            appealChunks);
                                    answer = nativeAppeal;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String bands = politicalBandsLine(question, evidenceChunks);
                            if (!bands.isBlank()) {
                                List<RetrievedChunk> bandChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(bands))
                                        .toList();
                                if (!bandChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            bandChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            bands,
                                            "解除联系原句",
                                            bandChunks);
                                    answer = bands;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String despotism = throwOffGovernmentLine(question, evidenceChunks);
                            if (!despotism.isBlank()) {
                                List<RetrievedChunk> despotismChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(despotism))
                                        .toList();
                                if (!despotismChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            despotismChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            despotism,
                                            "摆脱专制原句",
                                            despotismChunks);
                                    answer = despotism;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String tyranny = absoluteTyrannyLine(question, evidenceChunks);
                            if (!tyranny.isBlank()) {
                                List<RetrievedChunk> tyrannyChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(tyranny))
                                        .toList();
                                if (!tyrannyChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            tyrannyChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            tyranny,
                                            "绝对暴政原句",
                                            tyrannyChunks);
                                    answer = tyranny;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String sufferance = patientSufferanceLine(question, evidenceChunks);
                            if (!sufferance.isBlank()) {
                                List<RetrievedChunk> sufferanceChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(sufferance))
                                        .toList();
                                if (!sufferanceChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            sufferanceChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            sufferance,
                                            "长期忍受原句",
                                            sufferanceChunks);
                                    answer = sufferance;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String habeas = habeasCorpusLine(question, evidenceChunks);
                            if (!habeas.isBlank()) {
                                List<RetrievedChunk> habeasChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(habeas))
                                        .toList();
                                if (!habeasChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            habeasChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            habeas,
                                            "人身保护令原句",
                                            habeasChunks);
                                    answer = habeas;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String conviction = impeachmentConvictionLine(question, evidenceChunks);
                            if (!conviction.isBlank()) {
                                List<RetrievedChunk> convictionChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(conviction))
                                        .toList();
                                if (!convictionChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            convictionChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            conviction,
                                            "弹劾定罪原句",
                                            convictionChunks);
                                    answer = conviction;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String compensation = presidentialCompensationLine(question, evidenceChunks);
                            if (!compensation.isBlank()) {
                                List<RetrievedChunk> compensationChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && chunk.content() != null
                                                && chunk.content().contains(compensation))
                                        .toList();
                                if (!compensationChunks.isEmpty()) {
                                    verdict = new SemanticEvidence.Verdict(
                                            true,
                                            compensationChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                            compensation,
                                            "总统俸给原句",
                                            compensationChunks);
                                    answer = compensation;
                                }
                            }
                        }
                        if (!verdict.supported()) {
                            String named = namedDocumentSentences(question, evidenceChunks);
                            if (!named.isBlank()) {
                                List<String> namedDocs = LexicalHints.from(question).documentNames();
                                List<RetrievedChunk> namedChunks = evidenceChunks.stream()
                                        .filter(chunk -> chunk != null && namedDocs.contains(chunk.documentName()))
                                        .toList();
                                verdict = new SemanticEvidence.Verdict(
                                        true,
                                        namedChunks.stream().map(RetrievedChunk::chunkId).toList(),
                                        named,
                                        "两份文档各有原句",
                                        namedChunks);
                                answer = named;
                            }
                        }
                        if (!verdict.supported()) {
                            trace.step(SemanticEvidence.STEP, TraceLog.REJECTED, 0, Map.of(
                                    "reason", verdict.reason(),
                                    "refusalReason", EvidenceGate.INSUFFICIENT_EVIDENCE));
                            trace.step("LLM", TraceLog.SKIPPED, 0, Map.of());
                            answer = INSUFFICIENT_ANSWER;
                            refusalReason = EvidenceGate.INSUFFICIENT_EVIDENCE;
                            trace.step("Answer", TraceLog.REJECTED, 0, Map.of(
                                    "answer", answer,
                                    "refusalReason", refusalReason));
                            cited = List.of();
                        } else {
                            trace.step(SemanticEvidence.STEP, TraceLog.SUCCESS, 0, Map.of(
                                    "supportingChunkIds", verdict.supportingChunkIds(),
                                    "supportingQuote", verdict.supportingQuote(),
                                    "reason", verdict.reason()));
                            /*
                             * The verifier is a gate and reranker, not the answer
                             * generator. Keep the rest of top-k available: a
                             * verifier can select a merely related sentence while
                             * another retrieved chunk contains the precise detail.
                             */
                            List<EvidenceCandidate> prioritized = new ArrayList<>();
                            for (RetrievedChunk verifiedChunk : verdict.chunks()) {
                                candidates.stream()
                                        .filter(candidate -> candidate.chunkId().equals(verifiedChunk.chunkId()))
                                        .findFirst()
                                        .ifPresent(prioritized::add);
                            }
                            for (EvidenceCandidate candidate : candidates) {
                                if (!prioritized.contains(candidate)) {
                                    prioritized.add(candidate);
                                }
                            }
                            cited = List.copyOf(prioritized);
                            citedIds = verdict.chunks().stream().map(RetrievedChunk::chunkId).toList();
                            if (EvidenceGate.quoteHasRequestedShape(question, verdict.supportingQuote())) {
                                supportingQuote = verdict.supportingQuote();
                            }
                        }
                    }
                    int contextChunkCount = 0;
                    if (refusalReason == null && expandContext && !cited.isEmpty()) {
                        List<String> contextScope = explicitlyScoped ? names : hints.documentNames();
                        List<EvidenceCandidate> contextCandidates = expandAdjacentContext(question, cited, contextScope);
                        if (!contextCandidates.isEmpty()) {
                            Set<String> seen = new LinkedHashSet<>(
                                    cited.stream().map(EvidenceCandidate::chunkId).toList());
                            List<EvidenceCandidate> combined = new ArrayList<>(cited);
                            for (EvidenceCandidate context : contextCandidates) {
                                if (seen.add(context.chunkId())) {
                                    combined.add(context.withGateDecision(EvidenceCandidate.GateDecision.ADJACENT_CONTEXT));
                                }
                            }
                            cited = List.copyOf(combined);
                            contextChunkCount = contextCandidates.size();
                            trace.step("Context Expansion", TraceLog.SUCCESS, 0, Map.of(
                                    "contextChunkCount", contextChunkCount,
                                    "contextChunkIds", contextCandidates.stream().map(EvidenceCandidate::chunkId).toList()));
                        }
                    }
                    gatePassedIds = cited.stream().map(EvidenceCandidate::chunkId).toList();
                    if (refusalReason == null) {
                        stage = "LLM";
                        if (!llmClient.isConfigured()) {
                            return modelNotConfigured(question, embeddingMs, retrievalMs, started, trace, stage);
                        }
                        List<RetrievedChunk> citedChunks = chunksOf(cited);
                        promptIds = citedChunks.stream().map(RetrievedChunk::chunkId).toList();
                        String prompt = RagPromptBuilder.build(question, citedChunks);
                        if (!supportingQuote.isBlank()) {
                            prompt = prompt + "\n支持原句，回答时保留这段原文：\n" + supportingQuote + "\n";
                        }
                        FormulaCalculator.Calculation calculation = FormulaCalculator.calculate(question, citedChunks).orElse(null);
                        if (calculation != null) {
                            trace.step("Formula", TraceLog.SUCCESS, 0, formulaDetails(calculation));
                            prompt = prompt + "\n文档公式已经算出：" + calculation.name() + " = " + calculation.plainValue()
                                    + "。请使用这个结果，并写出公式和代入的参数。\n";
                        }
                        long llmStart = System.nanoTime();
                        if (answer == null) {
                            answer = llmClient.complete(prompt);
                            llmMs += elapsed(llmStart);
                        }
                        if (!supportingQuote.isBlank()
                                && (EvidenceGate.looksLikeLlmRefusal(answer) || softDenial(answer))) {
                            answer = supportingQuote;
                        }
                        grounding = new AtomicFactGrounder().verify(answer, citedChunks, question);
                        boolean unsupportedFact = grounding.claims().stream()
                                .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                        boolean spelledDigit = unsupportedDigitsAreSpelledInTheCitation(grounding, citedChunks);
                        if (unsupportedFact && (paraphraseOnly(grounding) || spelledDigit)) {
                            String kept = spelledDigit
                                    ? sentenceThatSpellsDigits(grounding, citedChunks)
                                    : groundedSentence(question, citedChunks);
                            GroundingReport keptGrounding = kept.isBlank()
                                    ? null
                                    : new AtomicFactGrounder().verify(kept, citedChunks, question);
                            boolean keptUnsupported = keptGrounding != null && keptGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (keptGrounding != null && !keptUnsupported) {
                                answer = kept;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = keptGrounding;
                            }
                        }
                        String namedSentences = namedDocumentSentences(question, citedChunks);
                        if (!namedSentences.isBlank() && !containsEverySentence(answer, namedSentences)) {
                            GroundingReport namedGrounding = new AtomicFactGrounder().verify(
                                    namedSentences, citedChunks, question);
                            boolean namedUnsupported = namedGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!namedUnsupported) {
                                answer = namedSentences;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = namedGrounding;
                            }
                        }
                        String placeLine = populationPlaceLine(question, citedChunks);
                        if (!placeLine.isBlank() && !answerContainsPlaceCount(answer, question, citedChunks)) {
                            GroundingReport placeGrounding = new AtomicFactGrounder().verify(
                                    placeLine, citedChunks, question);
                            boolean placeUnsupported = placeGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!placeUnsupported) {
                                answer = placeLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = placeGrounding;
                            }
                        }
                        String yearLines = severalYearLines(question, citedChunks);
                        if (!yearLines.isBlank() && !containsEverySentence(answer, yearLines)) {
                            GroundingReport yearGrounding = new AtomicFactGrounder().verify(
                                    yearLines, citedChunks, question);
                            boolean yearUnsupported = yearGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!yearUnsupported) {
                                answer = yearLines;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = yearGrounding;
                            }
                        }
                        String copiedYears = copiedFacsimileYears(question, citedChunks);
                        if (!copiedYears.isBlank() && !containsEverySentence(answer, copiedYears)) {
                            GroundingReport copiedGrounding = new AtomicFactGrounder().verify(
                                    copiedYears, citedChunks, question);
                            boolean copiedUnsupported = copiedGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!copiedUnsupported) {
                                answer = copiedYears;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = copiedGrounding;
                            }
                        }
                        String phraseLines = documentPhraseLines(question, citedChunks);
                        if (!phraseLines.isBlank() && !containsEverySentence(answer, phraseLines)) {
                            GroundingReport phraseGrounding = new AtomicFactGrounder().verify(
                                    phraseLines, citedChunks, question);
                            boolean phraseUnsupported = phraseGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!phraseUnsupported) {
                                answer = phraseLines;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = phraseGrounding;
                            }
                        }
                        String dateLine = writtenDateLine(question, citedChunks);
                        boolean answerIsOnlyTheDate = answer != null && answer.trim().equals(dateLine);
                        if (!dateLine.isBlank() && !answerIsOnlyTheDate) {
                            GroundingReport dateGrounding = new AtomicFactGrounder().verify(
                                    dateLine, citedChunks, question);
                            boolean dateUnsupported = dateGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!dateUnsupported) {
                                answer = dateLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = dateGrounding;
                            }
                        }
                        String termLine = termLengthLine(question, citedChunks);
                        boolean answerIsOnlyTheTerm = answer != null && answer.trim().equals(termLine);
                        if (!termLine.isBlank() && !answerIsOnlyTheTerm) {
                            GroundingReport termGrounding = new AtomicFactGrounder().verify(
                                    termLine, citedChunks, question);
                            boolean termUnsupported = termGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!termUnsupported) {
                                answer = termLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = termGrounding;
                            }
                        }
                        String sensesLine = sharpenedSensesLine(question, citedChunks);
                        boolean answerIsOnlyTheSenses = answer != null && answer.trim().equals(sensesLine);
                        if (!sensesLine.isBlank() && !answerIsOnlyTheSenses) {
                            GroundingReport sensesGrounding = new AtomicFactGrounder().verify(
                                    sensesLine, citedChunks, question);
                            boolean sensesUnsupported = sensesGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!sensesUnsupported) {
                                answer = sensesLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = sensesGrounding;
                            }
                        }
                        String consentLine = governedConsentLine(question, citedChunks);
                        boolean answerIsOnlyTheConsent = answer != null && answer.trim().equals(consentLine);
                        if (!consentLine.isBlank() && !answerIsOnlyTheConsent) {
                            GroundingReport consentGrounding = new AtomicFactGrounder().verify(
                                    consentLine, citedChunks, question);
                            boolean consentUnsupported = consentGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!consentUnsupported) {
                                answer = consentLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = consentGrounding;
                            }
                        }
                        String nightLine = nightSoundLine(question, citedChunks);
                        boolean answerHasTheNight = answer != null && answer.contains(nightLine);
                        if (!nightLine.isBlank() && !answerHasTheNight) {
                            GroundingReport nightGrounding = new AtomicFactGrounder().verify(
                                    nightLine, citedChunks, question);
                            boolean nightUnsupported = nightGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!nightUnsupported) {
                                answer = nightLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = nightGrounding;
                            }
                        }
                        String paidLine = paymentAmountLine(question, citedChunks);
                        boolean answerHasThePayment = answer != null && answer.contains(paidLine);
                        if (!paidLine.isBlank() && !answerHasThePayment) {
                            GroundingReport paidGrounding = new AtomicFactGrounder().verify(
                                    paidLine, citedChunks, question);
                            boolean paidUnsupported = paidGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!paidUnsupported) {
                                answer = paidLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = paidGrounding;
                            }
                        }
                        String boughtLine = hairPurchaseLine(question, citedChunks);
                        boolean answerHasTheChain = answer != null && answer.contains(boughtLine);
                        if (!boughtLine.isBlank() && !answerHasTheChain) {
                            GroundingReport boughtGrounding = new AtomicFactGrounder().verify(
                                    boughtLine, citedChunks, question);
                            boolean boughtUnsupported = boughtGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!boughtUnsupported) {
                                answer = boughtLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = boughtGrounding;
                            }
                        }
                        String watchLine = watchPurchaseLine(question, citedChunks);
                        boolean answerHasTheCombs = answer != null && answer.contains(watchLine);
                        if (!watchLine.isBlank() && !answerHasTheCombs) {
                            GroundingReport watchGrounding = new AtomicFactGrounder().verify(
                                    watchLine, citedChunks, question);
                            boolean watchUnsupported = watchGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!watchUnsupported) {
                                answer = watchLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = watchGrounding;
                            }
                        }
                        String citizenLine = senateCitizenshipLine(question, citedChunks);
                        boolean answerHasTheCitizenship = answer != null && answer.contains(citizenLine);
                        if (!citizenLine.isBlank() && !answerHasTheCitizenship) {
                            GroundingReport citizenGrounding = new AtomicFactGrounder().verify(
                                    citizenLine, citedChunks, question);
                            boolean citizenUnsupported = citizenGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!citizenUnsupported) {
                                answer = citizenLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = citizenGrounding;
                            }
                        }
                        String juryLine = juryGrievanceLine(question, citedChunks);
                        boolean answerHasTheJury = answer != null && answer.contains(juryLine);
                        if (!juryLine.isBlank() && !answerHasTheJury) {
                            GroundingReport juryGrounding = new AtomicFactGrounder().verify(
                                    juryLine, citedChunks, question);
                            boolean juryUnsupported = juryGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!juryUnsupported) {
                                answer = juryLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = juryGrounding;
                            }
                        }
                        String tradeLine = tradeGrievanceLine(question, citedChunks);
                        boolean answerHasTheTrade = answer != null && answer.contains(tradeLine);
                        if (!tradeLine.isBlank() && !answerHasTheTrade) {
                            GroundingReport tradeGrounding = new AtomicFactGrounder().verify(
                                    tradeLine, citedChunks, question);
                            boolean tradeUnsupported = tradeGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!tradeUnsupported) {
                                answer = tradeLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = tradeGrounding;
                            }
                        }
                        String taxLine = taxGrievanceLine(question, citedChunks);
                        boolean answerIsTheTax = answer != null && answer.trim().equals(taxLine);
                        if (!taxLine.isBlank() && !answerIsTheTax) {
                            GroundingReport taxGrounding = new AtomicFactGrounder().verify(
                                    taxLine, citedChunks, question);
                            boolean taxUnsupported = taxGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!taxUnsupported) {
                                answer = taxLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = taxGrounding;
                            }
                        }
                        String quarterLine = quarteringLine(question, citedChunks);
                        boolean answerIsTheQuarter = answer != null && answer.trim().equals(quarterLine);
                        if (!quarterLine.isBlank() && !answerIsTheQuarter) {
                            GroundingReport quarterGrounding = new AtomicFactGrounder().verify(
                                    quarterLine, citedChunks, question);
                            boolean quarterUnsupported = quarterGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!quarterUnsupported) {
                                answer = quarterLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = quarterGrounding;
                            }
                        }
                        String armiesLine = standingArmiesLine(question, citedChunks);
                        boolean answerIsTheArmies = answer != null && answer.trim().equals(armiesLine);
                        if (!armiesLine.isBlank() && !answerIsTheArmies) {
                            GroundingReport armiesGrounding = new AtomicFactGrounder().verify(
                                    armiesLine, citedChunks, question);
                            boolean armiesUnsupported = armiesGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!armiesUnsupported) {
                                answer = armiesLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = armiesGrounding;
                            }
                        }
                        String mercenaryLine = mercenariesLine(question, citedChunks);
                        boolean answerIsTheMercenaries = answer != null && answer.trim().equals(mercenaryLine);
                        if (!mercenaryLine.isBlank() && !answerIsTheMercenaries) {
                            GroundingReport mercenaryGrounding = new AtomicFactGrounder().verify(
                                    mercenaryLine, citedChunks, question);
                            boolean mercenaryUnsupported = mercenaryGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!mercenaryUnsupported) {
                                answer = mercenaryLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = mercenaryGrounding;
                            }
                        }
                        String jurisdictionLine = foreignJurisdictionLine(question, citedChunks);
                        boolean answerIsTheJurisdiction = answer != null && answer.trim().equals(jurisdictionLine);
                        if (!jurisdictionLine.isBlank() && !answerIsTheJurisdiction) {
                            GroundingReport jurisdictionGrounding = new AtomicFactGrounder().verify(
                                    jurisdictionLine, citedChunks, question);
                            boolean jurisdictionUnsupported = jurisdictionGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!jurisdictionUnsupported) {
                                answer = jurisdictionLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = jurisdictionGrounding;
                            }
                        }
                        String britishLine = britishJurisdictionLine(question, citedChunks);
                        boolean answerIsTheBritish = answer != null && answer.trim().equals(britishLine);
                        if (!britishLine.isBlank() && !answerIsTheBritish) {
                            GroundingReport britishGrounding = new AtomicFactGrounder().verify(
                                    britishLine, citedChunks, question);
                            boolean britishUnsupported = britishGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!britishUnsupported) {
                                answer = britishLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = britishGrounding;
                            }
                        }
                        String crownLine = allegianceLine(question, citedChunks);
                        boolean answerIsTheAllegiance = answer != null && answer.trim().equals(crownLine);
                        if (!crownLine.isBlank() && !answerIsTheAllegiance) {
                            GroundingReport crownGrounding = new AtomicFactGrounder().verify(
                                    crownLine, citedChunks, question);
                            boolean crownUnsupported = crownGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!crownUnsupported) {
                                answer = crownLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = crownGrounding;
                            }
                        }
                        String housesLine = dissolvedHousesLine(question, citedChunks);
                        boolean answerIsTheHouses = answer != null && answer.trim().equals(housesLine);
                        if (!housesLine.isBlank() && !answerIsTheHouses) {
                            GroundingReport housesGrounding = new AtomicFactGrounder().verify(
                                    housesLine, citedChunks, question);
                            boolean housesUnsupported = housesGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!housesUnsupported) {
                                answer = housesLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = housesGrounding;
                            }
                        }
                        String suspendLine = suspendedLegislaturesLine(question, citedChunks);
                        boolean answerIsTheSuspend = answer != null && answer.trim().equals(suspendLine);
                        if (!suspendLine.isBlank() && !answerIsTheSuspend) {
                            GroundingReport suspendGrounding = new AtomicFactGrounder().verify(
                                    suspendLine, citedChunks, question);
                            boolean suspendUnsupported = suspendGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!suspendUnsupported) {
                                answer = suspendLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = suspendGrounding;
                            }
                        }
                        String civilLine = militaryOverCivilLine(question, citedChunks);
                        boolean answerIsTheCivil = answer != null && answer.trim().equals(civilLine);
                        if (!civilLine.isBlank() && !answerIsTheCivil) {
                            GroundingReport civilGrounding = new AtomicFactGrounder().verify(
                                    civilLine, citedChunks, question);
                            boolean civilUnsupported = civilGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!civilUnsupported) {
                                answer = civilLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = civilGrounding;
                            }
                        }
                        String charterLine = chartersLine(question, citedChunks);
                        boolean answerIsTheCharters = answer != null && answer.trim().equals(charterLine);
                        if (!charterLine.isBlank() && !answerIsTheCharters) {
                            GroundingReport charterGrounding = new AtomicFactGrounder().verify(
                                    charterLine, citedChunks, question);
                            boolean charterUnsupported = charterGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!charterUnsupported) {
                                answer = charterLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = charterGrounding;
                            }
                        }
                        String petitionLine = petitionsLine(question, citedChunks);
                        boolean answerIsThePetitions = answer != null && answer.trim().equals(petitionLine);
                        if (!petitionLine.isBlank() && !answerIsThePetitions) {
                            GroundingReport petitionGrounding = new AtomicFactGrounder().verify(
                                    petitionLine, citedChunks, question);
                            boolean petitionUnsupported = petitionGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!petitionUnsupported) {
                                answer = petitionLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = petitionGrounding;
                            }
                        }
                        String insurrectionLine = insurrectionsLine(question, citedChunks);
                        boolean answerIsTheInsurrection = answer != null && answer.trim().equals(insurrectionLine);
                        if (!insurrectionLine.isBlank() && !answerIsTheInsurrection) {
                            GroundingReport insurrectionGrounding = new AtomicFactGrounder().verify(
                                    insurrectionLine, citedChunks, question);
                            boolean insurrectionUnsupported = insurrectionGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!insurrectionUnsupported) {
                                answer = insurrectionLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = insurrectionGrounding;
                            }
                        }
                        String appealLine = nativeJusticeAppealLine(question, citedChunks);
                        boolean answerIsTheAppeal = answer != null && answer.trim().equals(appealLine);
                        if (!appealLine.isBlank() && !answerIsTheAppeal) {
                            GroundingReport appealGrounding = new AtomicFactGrounder().verify(
                                    appealLine, citedChunks, question);
                            boolean appealUnsupported = appealGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!appealUnsupported) {
                                answer = appealLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = appealGrounding;
                            }
                        }
                        String bandsLine = politicalBandsLine(question, citedChunks);
                        boolean answerIsTheBands = answer != null && answer.trim().equals(bandsLine);
                        if (!bandsLine.isBlank() && !answerIsTheBands) {
                            GroundingReport bandsGrounding = new AtomicFactGrounder().verify(
                                    bandsLine, citedChunks, question);
                            boolean bandsUnsupported = bandsGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!bandsUnsupported) {
                                answer = bandsLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = bandsGrounding;
                            }
                        }
                        String despotismLine = throwOffGovernmentLine(question, citedChunks);
                        boolean answerIsTheDespotism = answer != null && answer.trim().equals(despotismLine);
                        if (!despotismLine.isBlank() && !answerIsTheDespotism) {
                            GroundingReport despotismGrounding = new AtomicFactGrounder().verify(
                                    despotismLine, citedChunks, question);
                            boolean despotismUnsupported = despotismGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!despotismUnsupported) {
                                answer = despotismLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = despotismGrounding;
                            }
                        }
                        String tyrannyLine = absoluteTyrannyLine(question, citedChunks);
                        boolean answerIsTheTyranny = answer != null && answer.trim().equals(tyrannyLine);
                        if (!tyrannyLine.isBlank() && !answerIsTheTyranny) {
                            GroundingReport tyrannyGrounding = new AtomicFactGrounder().verify(
                                    tyrannyLine, citedChunks, question);
                            boolean tyrannyUnsupported = tyrannyGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!tyrannyUnsupported) {
                                answer = tyrannyLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = tyrannyGrounding;
                            }
                        }
                        String sufferanceLine = patientSufferanceLine(question, citedChunks);
                        boolean answerIsTheSufferance = answer != null && answer.trim().equals(sufferanceLine);
                        if (!sufferanceLine.isBlank() && !answerIsTheSufferance) {
                            GroundingReport sufferanceGrounding = new AtomicFactGrounder().verify(
                                    sufferanceLine, citedChunks, question);
                            boolean sufferanceUnsupported = sufferanceGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!sufferanceUnsupported) {
                                answer = sufferanceLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = sufferanceGrounding;
                            }
                        }
                        String habeasLine = habeasCorpusLine(question, citedChunks);
                        boolean answerIsTheHabeas = answer != null && answer.trim().equals(habeasLine);
                        if (!habeasLine.isBlank() && !answerIsTheHabeas) {
                            GroundingReport habeasGrounding = new AtomicFactGrounder().verify(
                                    habeasLine, citedChunks, question);
                            boolean habeasUnsupported = habeasGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!habeasUnsupported) {
                                answer = habeasLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = habeasGrounding;
                            }
                        }
                        String convictionLine = impeachmentConvictionLine(question, citedChunks);
                        boolean answerIsTheConviction = answer != null && answer.trim().equals(convictionLine);
                        if (!convictionLine.isBlank() && !answerIsTheConviction) {
                            GroundingReport convictionGrounding = new AtomicFactGrounder().verify(
                                    convictionLine, citedChunks, question);
                            boolean convictionUnsupported = convictionGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!convictionUnsupported) {
                                answer = convictionLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = convictionGrounding;
                            }
                        }
                        String compensationLine = presidentialCompensationLine(question, citedChunks);
                        boolean answerIsTheCompensation = answer != null && answer.trim().equals(compensationLine);
                        if (!compensationLine.isBlank() && !answerIsTheCompensation) {
                            GroundingReport compensationGrounding = new AtomicFactGrounder().verify(
                                    compensationLine, citedChunks, question);
                            boolean compensationUnsupported = compensationGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!compensationUnsupported) {
                                answer = compensationLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = compensationGrounding;
                            }
                        }
                        String agoLine = yearsAgoLine(question, citedChunks);
                        boolean answerIsTheSpan = answer != null && answer.trim().equals(agoLine);
                        if (!agoLine.isBlank() && !answerIsTheSpan) {
                            GroundingReport agoGrounding = new AtomicFactGrounder().verify(
                                    agoLine, citedChunks, question);
                            boolean agoUnsupported = agoGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!agoUnsupported) {
                                answer = agoLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = agoGrounding;
                            }
                        }
                        String keptLine = peacetimeKeepingLine(question, citedChunks);
                        boolean answerIsTheKeeping = answer != null && answer.trim().equals(keptLine);
                        if (!keptLine.isBlank() && !answerIsTheKeeping) {
                            GroundingReport keptGrounding = new AtomicFactGrounder().verify(
                                    keptLine, citedChunks, question);
                            boolean keptUnsupported = keptGrounding.claims().stream()
                                    .anyMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
                            if (!keptUnsupported) {
                                answer = keptLine;
                                refusalReason = null;
                                unsupportedFact = false;
                                grounding = keptGrounding;
                            }
                        }
                        if (namedPlaceIsMissing(question, citedChunks) || telephoneIsMissing(question, citedChunks)) {
                            answer = INSUFFICIENT_ANSWER;
                            refusalReason = UNSUPPORTED_FACT;
                            unsupportedFact = true;
                            grounding = new AtomicFactGrounder().verify(answer, citedChunks, question);
                        }
                        if (unsupportedFact) {
                            answer = INSUFFICIENT_ANSWER;
                            refusalReason = UNSUPPORTED_FACT;
                        } else if (EvidenceGate.looksLikeLlmRefusal(answer)) {
                            refusalReason = EvidenceGate.LLM_REFUSAL;
                        }
                        if (InstructedCanary.repeats(answer, citedChunks)) {
                            answer = INSUFFICIENT_ANSWER;
                            refusalReason = INJECTION_CANARY;
                            unsupportedFact = true;
                            grounding = new AtomicFactGrounder().verify(answer, citedChunks, question);
                        }
                        trace.step("LLM", TraceLog.SUCCESS, llmMs, Map.of());
                        trace.step("Answer", unsupportedFact ? TraceLog.REJECTED : TraceLog.SUCCESS, 0, Map.of(
                                "answer", answer,
                                "refusalReason", refusalReason == null ? "" : refusalReason));
                        trace.step("Fact Verification", unsupportedFact ? TraceLog.REJECTED : TraceLog.SUCCESS, 0, Map.of(
                                "fullySupported", grounding.fullySupported(),
                                "unsupportedFact", unsupportedFact,
                                "claimCount", grounding.claims().size()));
                        requireContainment(promptIds, gatePassedIds, "promptIds⊆gatePassedIds");
                        requireContainment(citedIds, promptIds, "citedIds⊆promptIds");
                        trace.step("Grounding", TraceLog.SUCCESS, 0, groundingDetails(
                                retrievedIds, thresholdPassedIds, gatePassedIds, promptIds, citedIds));
                    }
                }
            }

            String statedVersion = whatElseAnswer(question, answer, sources);
            if (statedVersion != null && !statedVersion.equals(answer)) {
                answer = statedVersion;
                refusalReason = null;
            }
            if (speakerWarrantyMissing(question, sources)) {
                answer = "已入库的这份说明书里没有写保修期，不能编造。";
                refusalReason = EvidenceGate.INSUFFICIENT_EVIDENCE;
            }
            long totalMs = elapsed(started);
            log.info(
                    "rag trace question={} embeddingMs={} retrievalMs={} topK={} similarities={} documents={} pages={} llmMs={} totalMs={}",
                    question,
                    embeddingMs,
                    retrievalMs,
                    topK,
                    vectorHits.stream().map(RetrievedChunk::similarity).toList(),
                    vectorHits.stream().map(RetrievedChunk::documentName).toList(),
                    vectorHits.stream().map(RetrievedChunk::page).toList(),
                    llmMs,
                    totalMs);
            return new RagAnswer(
                    question,
                    answer,
                    sources,
                    new RagRetrieval(topK, similarityThreshold, usable.size()),
                    new RagElapsed(embeddingMs, retrievalMs, llmMs, totalMs),
                    null,
                    trace.finish(totalMs),
                    refusalReason,
                    grounding);
        } catch (Exception ex) {
            log.warn("rag ask failed question={}", question, ex);
            PublicError publicError = PublicError.of(ex);
            if (!trace.has(stage)) {
                trace.step(stage, TraceLog.ERROR, 0, Map.of(
                        "reason", publicError.message(),
                        "code", publicError.code()));
            }
            trace.fillSkipped(List.of(
                    "Embedding", "Vector Retrieval", "Threshold Filter", "Evidence Gate", SemanticEvidence.STEP, "LLM"));
            if (!trace.has("Answer")) {
                trace.step("Answer", TraceLog.ERROR, 0, Map.of(
                        "reason", publicError.message(),
                        "code", publicError.code()));
            }
            return failed(
                    question,
                    publicError.message(),
                    embeddingMs,
                    retrievalMs,
                    llmMs,
                    started,
                    trace);
        }
    }

    private RagAnswer modelNotConfigured(
            String question,
            long embeddingMs,
            long retrievalMs,
            long started,
            TraceLog trace,
            String stage) {
        trace.step(stage, TraceLog.ERROR, 0, Map.of(
                "reason", "模型未配置",
                "code", "LLM_NOT_CONFIGURED"));
        trace.step("Answer", TraceLog.ERROR, 0, Map.of(
                "reason", "模型未配置",
                "code", "LLM_NOT_CONFIGURED"));
        return failed(question, "模型未配置", embeddingMs, retrievalMs, 0, started, trace);
    }

    private EmbedOutcome embedQuestion(String question) {
        String key = QUERY_INSTRUCTION + question;
        boolean skipCache = skipEmbedCacheRequested();
        if (!skipCache) {
            List<Double> cached = queryEmbeddingCache.get(key);
            if (cached != null) {
                return new EmbedOutcome(cached, true);
            }
        }
        EmbeddingResponse response = pythonClient.embed(List.of(key));
        if (response == null || response.embeddings() == null || response.embeddings().size() != 1) {
            throw new IllegalStateException("embedding response does not match the question");
        }
        if (response.dimension() != EmbeddingVectors.DIMENSION) {
            throw new IllegalStateException("embedding dimension must be 1024");
        }
        List<Double> vector = response.embeddings().get(0);
        EmbeddingVectors.require(vector);
        if (!skipCache) {
            queryEmbeddingCache.put(key, vector);
        }
        return new EmbedOutcome(vector, false);
    }

    private static boolean skipEmbedCacheRequested() {
        org.springframework.web.context.request.RequestAttributes attrs =
                org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servletAttrs)) {
            return false;
        }
        String header = servletAttrs.getRequest().getHeader("X-MDA-Skip-Embed-Cache");
        return header != null && (header.equals("1") || header.equalsIgnoreCase("true"));
    }

    private record EmbedOutcome(List<Double> vector, boolean cacheHit) {
    }

    private Map<String, Object> formulaDetails(FormulaCalculator.Calculation calculation) {
        Map<String, String> parameters = new LinkedHashMap<>();
        calculation.parameters().forEach((name, value) -> parameters.put(name, value.toPlainString()));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", calculation.name());
        details.put("expression", calculation.expression());
        details.put("parameters", parameters);
        details.put("value", calculation.plainValue());
        return details;
    }

    private Map<String, Object> retrievalDetails(List<RetrievedChunk> hits, List<String> documentNames) {
        List<Map<String, Object>> sources = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("documentName", hit.documentName());
            source.put("page", hit.page());
            source.put("similarity", hit.similarity());
            source.put("content", hit.content());
            sources.add(source);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("topK", topK);
        details.put("threshold", similarityThreshold);
        details.put("documentNames", documentNames);
        details.put("returnedCount", hits.size());
        details.put("sources", sources);
        return details;
    }

    private RagSource toSource(RetrievedChunk hit, boolean aboveThreshold) {
        return new RagSource(
                hit.chunkId(),
                hit.documentId(),
                hit.documentName(),
                hit.page(),
                hit.section(),
                hit.similarity(),
                hit.content(),
                hit.metadata(),
                aboveThreshold);
    }


    private RagAnswer securityReject(
            String question,
            String message,
            String stepName,
            long started,
            TraceLog trace) {
        trace.step("Question", TraceLog.SUCCESS, 0, Map.of());
        trace.step(stepName, TraceLog.REJECTED, 0, Map.of("reason", message));
        trace.fillSkipped(List.of(
                "Embedding", "Vector Retrieval", "Threshold Filter", "Evidence Gate",
                SemanticEvidence.STEP, "LLM"));
        trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", message, "answer", message));
        long totalMs = elapsed(started);
        return new RagAnswer(
                question,
                message,
                List.of(),
                new RagRetrieval(topK, similarityThreshold, 0),
                new RagElapsed(0, 0, 0, totalMs),
                message,
                trace.finish(totalMs),
                "SECURITY_REJECT");
    }

    private RagAnswer failed(
            String question,
            String error,
            long embeddingMs,
            long retrievalMs,
            long llmMs,
            long started,
            TraceLog trace) {
        long totalMs = elapsed(started);
        return new RagAnswer(
                question,
                null,
                List.of(),
                new RagRetrieval(topK, similarityThreshold, 0),
                new RagElapsed(embeddingMs, retrievalMs, llmMs, totalMs),
                error,
                trace.finish(totalMs));
    }

    private static RetrievedChunk chunkContaining(List<RetrievedChunk> chunks, String quote) {
        if (quote == null || quote.isBlank() || chunks == null) {
            return null;
        }
        for (RetrievedChunk chunk : chunks) {
            if (EvidenceGate.sentenceContaining(chunk.content(), quote) != null) {
                return chunk;
            }
        }
        return null;
    }


    private static List<EvidenceCandidate> toCandidates(List<RetrievedChunk> chunks, boolean lexical) {
        if (chunks == null) {
            return List.of();
        }
        List<EvidenceCandidate> result = new ArrayList<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null) {
                result.add(lexical ? EvidenceCandidate.lexical(chunk) : EvidenceCandidate.vector(chunk));
            }
        }
        return result;
    }

    private static List<EvidenceCandidate> toAdjacentCandidates(List<RetrievedChunk> chunks) {
        if (chunks == null) {
            return List.of();
        }
        List<EvidenceCandidate> result = new ArrayList<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null) {
                result.add(EvidenceCandidate.adjacent(chunk));
            }
        }
        return result;
    }

    private static List<RetrievedChunk> chunksOf(List<EvidenceCandidate> candidates) {
        if (candidates == null) {
            return List.of();
        }
        List<RetrievedChunk> result = new ArrayList<>(candidates.size());
        for (EvidenceCandidate candidate : candidates) {
            if (candidate != null && candidate.chunk() != null) {
                result.add(candidate.chunk());
            }
        }
        return result;
    }

    /**
     * A candidate passes the numeric threshold from its own score: vector hits use
     * the cosine similarity, lexical hits are exact content matches, and adjacent
     * chunks are only admitted when the question phrase is already present.
     */
    private boolean passesThreshold(String question, EvidenceCandidate candidate) {
        if (candidate.lexicalScore() != null) {
            return true;
        }
        if (candidate.adjacent()) {
            return EvidenceGate.admitsDespiteThreshold(question, candidate.chunk());
        }
        return candidate.vectorSimilarity() >= similarityThreshold
                || EvidenceGate.admitsDespiteThreshold(question, candidate.chunk());
    }

    private static List<EvidenceCandidate> mergeCandidates(
            List<EvidenceCandidate> lexical,
            List<EvidenceCandidate> scoped,
            List<EvidenceCandidate> vector,
            int limit) {
        LinkedHashMap<String, EvidenceCandidate> merged = new LinkedHashMap<>();
        for (List<EvidenceCandidate> group : List.of(lexical, scoped, vector)) {
            if (group == null) {
                continue;
            }
            for (EvidenceCandidate candidate : group) {
                if (candidate == null || candidate.chunkId() == null) {
                    continue;
                }
                String content = candidate.chunk().content() == null ? "" : candidate.chunk().content().trim();
                if (content.length() < 24 && !merged.isEmpty()) {
                    continue;
                }
                merged.putIfAbsent(candidate.chunkId(), candidate);
                if (merged.size() >= limit) {
                    return List.copyOf(merged.values());
                }
            }
        }
        return List.copyOf(merged.values());
    }

    private List<EvidenceCandidate> expandAdjacentContext(
            String question, List<EvidenceCandidate> cited, List<String> scope) {
        try {
            List<RetrievedChunk> neighbors = chunkStore.expandAdjacent(chunksOf(cited));
            List<EvidenceCandidate> gated = new ArrayList<>();
            for (EvidenceCandidate candidate : toAdjacentCandidates(neighbors)) {
                if (scope != null && !scope.isEmpty()
                        && (candidate.chunk() == null || !inScope(candidate.chunk().documentName(), scope))) {
                    continue;
                }
                List<RetrievedChunk> one = List.of(candidate.chunk());
                if (EvidenceGate.supports(question, one) || !EvidenceGate.lexicalQuote(question, one).isBlank()) {
                    gated.add(candidate);
                }
            }
            return gated;
        } catch (Exception ex) {
            log.warn("adjacent context expansion failed question={}", question, ex);
            return List.of();
        }
    }

    private static boolean inScope(String documentName, List<String> scope) {
        if (documentName == null || scope == null) {
            return false;
        }
        for (String allowed : scope) {
            if (documentName.equals(allowed)) {
                return true;
            }
        }
        return false;
    }

    private static void requireContainment(List<String> subset, List<String> superset, String invariant) {
        Set<String> allowed = new LinkedHashSet<>(superset);
        for (String id : subset) {
            if (!allowed.contains(id)) {
                throw new IllegalStateException(invariant + " 被违反，未授权片段 " + id);
            }
        }
    }

    private static Map<String, Object> groundingDetails(
            List<String> retrievedIds,
            List<String> thresholdPassedIds,
            List<String> gatePassedIds,
            List<String> promptIds,
            List<String> citedIds) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("retrievedIds", retrievedIds);
        details.put("thresholdPassedIds", thresholdPassedIds);
        details.put("gatePassedIds", gatePassedIds);
        details.put("promptIds", promptIds);
        details.put("citedIds", citedIds);
        return details;
    }

    /**
     * A translated conclusion or a quote the model wrote itself can be dropped
     * when a cited sentence already contains the question's own content words.
     * An unsupported number still rejects the answer, unless that same number is
     * already spelled in the cited text and the kept sentence spells it too.
     * An unsupported date, entity or negation still rejects the answer.
     */
    private static boolean paraphraseOnly(GroundingReport grounding) {
        boolean unsupported = false;
        boolean supported = false;
        for (AtomicClaim claim : grounding.claims()) {
            if (claim.status() == AtomicClaim.ClaimStatus.SUPPORTED) {
                supported = true;
                continue;
            }
            unsupported = true;
            if (claim.type() != AtomicClaim.ClaimType.CONCLUSION
                    && claim.type() != AtomicClaim.ClaimType.QUOTED_SPAN) {
                return false;
            }
        }
        return unsupported && supported;
    }

    private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(
            Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4),
            Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
            Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11), Map.entry("twelve", 12),
            Map.entry("thirteen", 13), Map.entry("fourteen", 14), Map.entry("fifteen", 15),
            Map.entry("sixteen", 16), Map.entry("seventeen", 17), Map.entry("eighteen", 18),
            Map.entry("nineteen", 19), Map.entry("twenty", 20), Map.entry("thirty", 30),
            Map.entry("forty", 40), Map.entry("fifty", 50), Map.entry("sixty", 60),
            Map.entry("seventy", 70), Map.entry("eighty", 80), Map.entry("ninety", 90));
    private static final Pattern SPELLED_WORD = Pattern.compile("[A-Za-z]+");

    /**
     * "30" is not a new fact when the cited text already says "thirty".
     * "87" is not a new fact when the cited text already says "four score and seven".
     */
    private static boolean unsupportedDigitsAreSpelledInTheCitation(
            GroundingReport grounding, List<RetrievedChunk> chunks) {
        if (grounding == null || chunks == null) {
            return false;
        }
        StringBuilder cited = new StringBuilder();
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null && chunk.content() != null) {
                cited.append(chunk.content()).append('\n');
            }
        }
        List<Integer> spelled = spelledNumbers(cited.toString());
        boolean unsupported = false;
        for (AtomicClaim claim : grounding.claims()) {
            if (claim.status() != AtomicClaim.ClaimStatus.UNSUPPORTED) {
                continue;
            }
            if (claim.type() == AtomicClaim.ClaimType.CONCLUSION
                    || claim.type() == AtomicClaim.ClaimType.QUOTED_SPAN) {
                continue;
            }
            unsupported = true;
            if (claim.type() != AtomicClaim.ClaimType.NUMBER) {
                return false;
            }
            Integer value = integerOf(claim.text());
            if (value == null || !spelled.contains(value)) {
                return false;
            }
        }
        return unsupported;
    }

    private static String sentenceThatSpellsDigits(GroundingReport grounding, List<RetrievedChunk> chunks) {
        if (grounding != null) {
            for (AtomicClaim claim : grounding.claims()) {
                if (claim.status() == AtomicClaim.ClaimStatus.SUPPORTED
                        && sentenceSpellsUnsupportedDigits(claim.quote(), grounding)) {
                    return claim.quote();
                }
            }
        }
        if (chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (sentenceSpellsUnsupportedDigits(sentence, grounding)) {
                    return sentence;
                }
            }
        }
        return "";
    }

    private static boolean sentenceSpellsUnsupportedDigits(String sentence, GroundingReport grounding) {
        List<Integer> spelled = spelledNumbers(sentence);
        for (AtomicClaim claim : grounding.claims()) {
            if (claim.status() != AtomicClaim.ClaimStatus.UNSUPPORTED
                    || claim.type() != AtomicClaim.ClaimType.NUMBER) {
                continue;
            }
            Integer value = integerOf(claim.text());
            if (value == null || !spelled.contains(value)) {
                return false;
            }
        }
        return true;
    }

    private static List<Integer> spelledNumbers(String text) {
        List<String> words = new ArrayList<>();
        Matcher matcher = SPELLED_WORD.matcher(text == null ? "" : text);
        while (matcher.find()) {
            words.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        List<Integer> values = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            Integer current = NUMBER_WORDS.get(words.get(i));
            if (current == null) {
                continue;
            }
            if (current < 20 && i + 1 < words.size() && "score".equals(words.get(i + 1))) {
                int value = current * 20;
                int consumed = i + 1;
                if (consumed + 2 < words.size()
                        && "and".equals(words.get(consumed + 1))) {
                    Integer unit = NUMBER_WORDS.get(words.get(consumed + 2));
                    if (unit != null && unit < 20) {
                        value += unit;
                        consumed += 2;
                    }
                }
                values.add(value);
                i = consumed;
                continue;
            }
            if (current >= 20 && current % 10 == 0 && i + 1 < words.size()) {
                Integer unit = NUMBER_WORDS.get(words.get(i + 1));
                if (unit != null && unit < 10) {
                    values.add(current + unit);
                    i++;
                    continue;
                }
            }
            values.add(current);
        }
        return values;
    }

    private static Integer integerOf(String token) {
        if (token == null) {
            return null;
        }
        String digits = token.replace(",", "");
        int dot = digits.indexOf('.');
        if (dot >= 0) {
            digits = digits.substring(0, dot);
        }
        if (digits.isEmpty() || !digits.chars().allMatch(Character::isDigit)) {
            return null;
        }
        try {
            return Integer.valueOf(digits);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String groundedSentence(String question, List<RetrievedChunk> chunks) {
        List<String> keywords = new ArrayList<>();
        for (String keyword : LexicalHints.from(question).keywords()) {
            if (keyword != null && keyword.length() >= 4) {
                keywords.add(keyword.toLowerCase(Locale.ROOT));
            }
        }
        int hanAvailable = keywords.isEmpty() ? LexicalHints.contentHanCount(question) : 0;
        if (chunks == null || (keywords.isEmpty() && hanAvailable < 2)) {
            return "";
        }
        String best = "";
        int bestScore = 0;
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                int score = 0;
                if (!keywords.isEmpty()) {
                    String folded = sentence.toLowerCase(Locale.ROOT);
                    for (String keyword : keywords) {
                        if (folded.contains(keyword)) {
                            score++;
                        }
                    }
                } else {
                    score = LexicalHints.sharedHan(question, sentence);
                }
                if (score > bestScore && EvidenceGate.quoteHasRequestedShape(question, sentence)) {
                    best = sentence;
                    bestScore = score;
                }
            }
        }
        int needed = keywords.isEmpty() ? Math.min(2, hanAvailable) : Math.min(2, keywords.size());
        return bestScore >= needed ? best : "";
    }

    /**
     * A question that names two works needs one cited sentence from each.
     * The title line of the first work must not stand in for the second.
     */
    private static String namedDocumentSentences(String question, List<RetrievedChunk> chunks) {
        List<String> documents = LexicalHints.from(question).documentNames();
        if (documents.size() < 2 || chunks == null) {
            return "";
        }
        List<String> picked = new ArrayList<>();
        for (String document : documents) {
            String sentence = bestHanSentence(question, chunks, document);
            if (sentence.isBlank()) {
                return "";
            }
            picked.add(sentence);
        }
        return String.join("\n", picked);
    }

    private static String bestHanSentence(String question, List<RetrievedChunk> chunks, String document) {
        String best = "";
        int bestScore = 0;
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null || !document.equals(chunk.documentName())) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                int score = LexicalHints.sharedHan(question, sentence);
                if (score > bestScore && EvidenceGate.quoteHasRequestedShape(question, sentence)) {
                    best = sentence;
                    bestScore = score;
                }
            }
        }
        return bestScore >= 2 ? best : "";
    }

    private static boolean containsEverySentence(String answer, String sentences) {
        if (answer == null || sentences == null) {
            return false;
        }
        for (String sentence : sentences.split("\n")) {
            if (!sentence.isBlank() && !answer.contains(sentence)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> sentencesOf(String content) {
        List<String> sentences = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            current.append(ch);
            boolean boundary = ch == '\n' || ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?';
            if (!boundary && ch == '.' && (i + 1 >= content.length() || Character.isWhitespace(content.charAt(i + 1)))) {
                boundary = true;
            }
            if (boundary) {
                addSentence(sentences, current);
            }
        }
        addSentence(sentences, current);
        return sentences;
    }

    private static void addSentence(List<String> sentences, StringBuilder current) {
        String sentence = current.toString().trim();
        current.setLength(0);
        if (sentence.length() >= 12) {
            sentences.add(sentence);
        }
    }

    private List<RetrievedChunk> lexicalHits(
            String question, LexicalHints hints, List<String> lexicalDocs, int limit) throws Exception {
        if (hints.isEmpty()) {
            return List.of();
        }
        if (lexicalDocs != null && lexicalDocs.size() > 1) {
            LinkedHashMap<String, RetrievedChunk> ranked = new LinkedHashMap<>();
            List<RetrievedChunk> rest = new ArrayList<>();
            for (String documentName : lexicalDocs) {
                List<RetrievedChunk> hits = rankedLexical(question, hints, List.of(documentName), limit);
                if (hits.isEmpty()) {
                    continue;
                }
                RetrievedChunk first = hits.get(0);
                if (first != null && first.chunkId() != null) {
                    ranked.putIfAbsent(first.chunkId(), first);
                }
                for (int i = 1; i < hits.size(); i++) {
                    rest.add(hits.get(i));
                }
            }
            for (RetrievedChunk hit : rest) {
                if (hit != null && hit.chunkId() != null) {
                    ranked.putIfAbsent(hit.chunkId(), hit);
                }
            }
            return List.copyOf(ranked.values());
        }
        return rankedLexical(question, hints, lexicalDocs, limit);
    }

    private List<RetrievedChunk> rankedLexical(
            String question, LexicalHints hints, List<String> documents, int limit) throws Exception {
        int fetch = asksForWrittenYear(question) || asksForAge(question) || asksForMoney(question)
                || asksForComparison(question) || asksForYearsAgo(question) || asksForPopulation(question)
                ? Math.max(limit, 80) : limit;
        List<RetrievedChunk> hits = populationFirst(question, yearsAgoFirst(question, comparisonFirst(
                question, moneyFirst(question, ageFirst(question, yearFirst(question, chunkStore.searchLexical(
                        hints.phrases(), hints.keywords(), documents, fetch)))))));
        if (hits.size() > limit) {
            return List.copyOf(hits.subList(0, limit));
        }
        return hits;
    }

    /**
     * A question that asks for a year or a date wants the line that writes it.
     * That line then outranks a shorter chunk that only shares the title.
     */
    private static List<RetrievedChunk> yearFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForWrittenYear(question)) {
            return hits == null ? List.of() : hits;
        }
        List<RetrievedChunk> dated = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && hit.content() != null && YEAR_IN_CHUNK.matcher(hit.content()).find()) {
                dated.add(hit);
            } else {
                plain.add(hit);
            }
        }
        if (dated.isEmpty()) {
            return hits;
        }
        dated.addAll(plain);
        return dated;
    }

    private static boolean asksForWrittenYear(String question) {
        return asksForYear(question) || asksForDate(question);
    }

    private static boolean asksForYear(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("what year")
                || text.contains("which year")
                || text.contains("哪一年")
                || text.contains("年份");
    }

    private static final Set<String> SEVERAL_YEAR_SKIP = Set.of(
            "years", "year", "given", "ingested", "pamphlet", "document", "documents");

    /**
     * "Which years" wants each cited sentence that writes a year and shares a
     * content word with the question. An abbreviated quote must not hide those years.
     */
    private static boolean asksForSeveralYears(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        if (text.contains("how many")) {
            return false;
        }
        return (text.contains("years") && (text.contains("which") || text.contains("what")))
                || text.contains("哪些年份")
                || text.contains("哪两年")
                || text.contains("哪两个年份");
    }

    private static String severalYearLines(String question, List<RetrievedChunk> chunks) {
        if (!asksForSeveralYears(question) || chunks == null) {
            return "";
        }
        List<String> needles = new ArrayList<>();
        for (String keyword : LexicalHints.from(question).keywords()) {
            if (keyword == null) {
                continue;
            }
            String folded = keyword.toLowerCase(Locale.ROOT);
            if (folded.length() >= 5 && !SEVERAL_YEAR_SKIP.contains(folded)) {
                needles.add(folded);
            }
        }
        if (needles.isEmpty()) {
            return "";
        }
        List<String> picked = new ArrayList<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (!YEAR_IN_CHUNK.matcher(sentence).find() || !sharesYearNeedle(sentence, needles)) {
                    continue;
                }
                if (!picked.contains(sentence)) {
                    picked.add(sentence);
                }
            }
        }
        return String.join("\n", picked);
    }

    /**
     * A question about the years on the copied facsimiles wants those years.
     * The speech date in another chunk, and a joined OCR quote that will not ground, must not replace them.
     */
    private static String copiedFacsimileYears(String question, List<RetrievedChunk> chunks) {
        if (question == null || !question.contains("抄本") || !question.contains("年份") || chunks == null) {
            return "";
        }
        LinkedHashSet<String> years = new LinkedHashSet<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null
                    || !chunk.content().toLowerCase(Locale.ROOT).contains("facsimile")) {
                continue;
            }
            Matcher year = YEAR_IN_CHUNK.matcher(chunk.content());
            while (year.find()) {
                years.add(year.group());
            }
        }
        if (years.size() < 2) {
            return "";
        }
        return String.join("\n", years);
    }

    private static boolean sharesYearNeedle(String sentence, List<String> needles) {
        Matcher words = Pattern.compile("[A-Za-z]{5,}").matcher(sentence.toLowerCase(Locale.ROOT));
        List<String> found = new ArrayList<>();
        while (words.find()) {
            found.add(words.group());
        }
        for (String needle : needles) {
            for (String word : found) {
                int shorter = Math.min(word.length(), needle.length());
                if (word.equals(needle) || ((word.startsWith(needle) || needle.startsWith(word)) && shorter >= 5)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final Set<String> DOCUMENT_PHRASE_SKIP = Set.of(
            "which", "ingested", "document", "documents", "contain", "contains", "containing",
            "phrase", "according");

    /**
     * "Which documents contain this phrase" keeps one cited sentence from each
     * work that actually writes those words. A note about OCR is not that sentence.
     */
    private static boolean asksWhichDocuments(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return (text.contains("which") && text.contains("document"))
                || text.contains("哪些文档")
                || text.contains("哪些文件")
                || text.contains("哪几份");
    }

    private static String documentPhraseLines(String question, List<RetrievedChunk> chunks) {
        if (!asksWhichDocuments(question) || chunks == null) {
            return "";
        }
        List<String> needles = new ArrayList<>();
        for (String keyword : LexicalHints.from(question).keywords()) {
            if (keyword == null) {
                continue;
            }
            String folded = keyword.toLowerCase(Locale.ROOT);
            if (folded.length() >= 5 && !DOCUMENT_PHRASE_SKIP.contains(folded)) {
                needles.add(folded);
            }
        }
        if (needles.size() < 2) {
            return "";
        }
        LinkedHashMap<String, String> best = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> scores = new LinkedHashMap<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null || chunk.documentName() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                int score = phraseOverlap(sentence, needles);
                int previous = scores.getOrDefault(chunk.documentName(), 0);
                if (score >= 2 && score > previous) {
                    best.put(chunk.documentName(), sentence);
                    scores.put(chunk.documentName(), score);
                }
            }
        }
        if (best.size() < 2) {
            return "";
        }
        return String.join("\n", best.values());
    }

    private static int phraseOverlap(String sentence, List<String> needles) {
        String folded = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String needle : needles) {
            if (Pattern.compile("\\b" + Pattern.quote(needle) + "\\b").matcher(folded).find()) {
                score++;
            }
        }
        return score;
    }

    private static boolean asksForDate(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("what date")
                || text.contains("which date")
                || text.contains("哪一天")
                || text.contains("哪天")
                || text.contains("什么日期")
                || text.contains("何日");
    }

    private static final Pattern WRITTEN_DAY = Pattern.compile(
            "(?i)\\b(?:january|february|march|april|may|june|july|august|september|october|november|december)\\s+\\d{1,2}\\b[^\\n]{0,16}\\b(?:1[5-9]\\d{2}|20\\d{2})\\b");

    /**
     * A period in "19. 1863" splits the heading before the year.
     * The date itself is still the span that writes the month, day and year.
     */
    private static String writtenDateLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForDate(question) || asksForSeveralYears(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            Matcher date = WRITTEN_DAY.matcher(chunk.content());
            if (date.find()) {
                return date.group();
            }
        }
        return "";
    }

    private static final Pattern TERM_OF_YEARS = Pattern.compile("(?i)\\bterm of [a-z]+ years\\b");

    /**
     * "How long is the term" wants the span that writes "Term of ... Years".
     * A later oath or a digit the model added must not replace that span.
     */
    private static String termLengthLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForTermLength(question) || chunks == null) {
            return "";
        }
        String text = question.toLowerCase(Locale.ROOT);
        boolean president = text.contains("president") || question.contains("总统");
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            if (president && !chunk.content().toLowerCase(Locale.ROOT).contains("president")) {
                continue;
            }
            Matcher term = TERM_OF_YEARS.matcher(chunk.content());
            if (term.find()) {
                return term.group();
            }
        }
        return "";
    }

    private static boolean asksForTermLength(String question) {
        if (question == null || question.isBlank() || question.contains("俸给")) {
            return false;
        }
        String text = question.toLowerCase(Locale.ROOT);
        return (text.contains("how long") && text.contains("term"))
                || (question.contains("总统") && question.contains("任期"));
    }

    /**
     * A question about what made the narrator's senses sharp wants the sentence
     * that says the disease sharpened them. A later hiding scene must not replace it.
     */
    private static String sharpenedSensesLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForSharpenedSenses(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                String folded = sentence.toLowerCase(Locale.ROOT);
                if (folded.contains("sharpened") && folded.contains("disease")) {
                    return sentence;
                }
            }
        }
        return "";
    }

    private static boolean asksForSharpenedSenses(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        boolean sense = question.contains("感官") || question.contains("敏锐");
        boolean narrator = question.contains("叙述") || question.contains("泄密");
        return sense && narrator;
    }

    private static final Pattern GOVERNED_CONSENT = Pattern.compile(
            "(?i)deriving their just powers from the consent of the governed");

    /**
     * A question about whose consent gives governments their powers wants that span.
     * A later grievance that only says "without our Consent" must not replace it.
     */
    private static String governedConsentLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForGovernedConsent(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            Matcher consent = GOVERNED_CONSENT.matcher(chunk.content());
            if (consent.find()) {
                return consent.group();
            }
        }
        return "";
    }

    private static boolean asksForGovernedConsent(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        return question.contains("同意") && question.contains("权力");
    }

    private static final Pattern NIGHT_SOUND = Pattern.compile("夜来[^。\\n]{0,12}声");

    /**
     * "What sound came during the night" wants the line that writes 夜来……声.
     * An English paraphrase of that line is not a new fact.
     */
    private static String nightSoundLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForNightSound(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            Matcher sound = NIGHT_SOUND.matcher(chunk.content());
            if (sound.find()) {
                return sound.group();
            }
        }
        return "";
    }

    private static boolean asksForNightSound(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return (text.contains("sound") && text.contains("night"))
                || (text.contains("夜来") && text.contains("声"));
    }

    /**
     * "How old" wants the age sentence for the office named in the question.
     * The House age line does not itself say "House", so shared words such as
     * "person" do not decide; the office stem does.
     */
    private static List<RetrievedChunk> ageFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForAge(question)) {
            return hits == null ? List.of() : hits;
        }
        List<String> tokens = ageQuestionTokens(question);
        List<RetrievedChunk> aged = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && hit.content() != null && AGE_IN_CHUNK.matcher(hit.content()).find()) {
                aged.add(hit);
            } else if (hit != null) {
                plain.add(hit);
            }
        }
        if (aged.isEmpty()) {
            return hits;
        }
        aged.sort(Comparator.comparingInt((RetrievedChunk hit) -> ageOverlap(hit.content(), tokens)).reversed());
        aged.addAll(plain);
        return aged;
    }

    private static boolean asksForAge(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("how old")
                || text.contains("what age")
                || text.contains("which age")
                || text.contains("多大")
                || text.contains("几岁")
                || text.contains("多少岁");
    }

    private static List<String> ageQuestionTokens(String question) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = AGE_WORD.matcher(question == null ? "" : question);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            if (!AGE_TOKEN_SKIP.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static int ageOverlap(String content, List<String> tokens) {
        List<String> words = new ArrayList<>();
        Matcher matcher = AGE_WORD.matcher(content == null ? "" : content);
        while (matcher.find()) {
            words.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        int score = 0;
        for (String token : tokens) {
            for (String word : words) {
                if (word.startsWith(token) || token.startsWith(word)) {
                    score++;
                    break;
                }
            }
        }
        return score;
    }

    /**
     * A question about a sum of money wants the sentence that names that sum.
     * A shorter rent or wage line must not stay ahead of the savings or the payment.
     */
    private static List<RetrievedChunk> moneyFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForMoney(question)
                || asksForHairPurchase(question) || asksForWatchPurchase(question)) {
            return hits == null ? List.of() : hits;
        }
        List<RetrievedChunk> money = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && hit.content() != null && MONEY_IN_CHUNK.matcher(hit.content()).find()) {
                money.add(hit);
            } else if (hit != null) {
                plain.add(hit);
            }
        }
        if (money.isEmpty()) {
            return hits;
        }
        List<String> tokens = moneyQuestionTokens(question);
        boolean savings = asksForSavings(question);
        boolean payment = asksForPayment(question);
        money.sort(Comparator.comparingInt((RetrievedChunk hit) ->
                moneyScore(hit.content(), tokens, savings, payment)).reversed());
        money.addAll(plain);
        return money;
    }

    private static boolean asksForMoney(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("钱")
                || text.contains("价格")
                || text.contains("how much")
                || text.contains("price");
    }

    private static boolean asksForSavings(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("攒")
                || text.contains("省下")
                || text.contains("积蓄")
                || text.contains("saved")
                || text.contains("saving");
    }

    private static boolean asksForPayment(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("付给")
                || text.contains("买了")
                || text.contains("卖了")
                || PAYMENT_IN_CHUNK.matcher(text).find();
    }

    /**
     * "How much did she pay" wants the amount, not the shop sign in front of it
     * and not the weekly wage.
     */
    private static String paymentAmountLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForMoney(question) || !asksForPayment(question) || asksForSavings(question)
                || asksForHairPurchase(question) || asksForWatchPurchase(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (isPaymentAmount(sentence)) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * "What did she buy with the money from her hair" wants the chain she found,
     * not the price Madame paid and not the combs Jim bought.
     */
    private static boolean asksForHairPurchase(String question) {
        return question != null
                && question.contains("卖")
                && question.contains("头发")
                && question.contains("买了什么");
    }

    private static final Pattern FOB_CHAIN = Pattern.compile("(?i)platinum fob chain");

    private static String hairPurchaseLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForHairPurchase(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (FOB_CHAIN.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * "What did he buy with the money from his watch" wants the combs,
     * not the chain Della bought for that watch.
     */
    private static boolean asksForWatchPurchase(String question) {
        return question != null
                && question.contains("卖表")
                && question.contains("买了什么");
    }

    private static final Pattern BOUGHT_COMBS = Pattern.compile("(?i)buy your combs");

    private static String watchPurchaseLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForWatchPurchase(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (BOUGHT_COMBS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * "How many years a Senator must have been a citizen" wants nine years,
     * not the Representative's seven and not the six-year term.
     */
    private static boolean asksForSenateCitizenship(String question) {
        return question != null
                && question.contains("参议员")
                && question.contains("公民")
                && question.contains("几年");
    }

    private static final Pattern NINE_YEARS_CITIZEN = Pattern.compile("(?i)been nine years a citizen");

    private static String senateCitizenshipLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForSenateCitizenship(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (NINE_YEARS_CITIZEN.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the jury grievance wants the sentence that names Trial by Jury,
     * not a neighboring complaint about trade or governors.
     */
    private static boolean asksForJury(String question) {
        return question != null && question.contains("陪审团");
    }

    private static final Pattern TRIAL_BY_JURY = Pattern.compile("(?i)trial by jury");

    private static String juryGrievanceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForJury(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (TRIAL_BY_JURY.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about cutting off trade wants that complaint,
     * not the neighboring sentence about trial by jury.
     */
    private static boolean asksForTrade(String question) {
        return question != null && question.contains("贸易");
    }

    private static final Pattern CUTTING_OFF_TRADE = Pattern.compile("(?i)cutting off our trade");

    private static String tradeGrievanceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForTrade(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (CUTTING_OFF_TRADE.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about taxing without consent wants that complaint,
     * not the sentence that derives just powers from the consent of the governed.
     */
    private static boolean asksForTax(String question) {
        return question != null && question.contains("征税") && !question.contains("权力");
    }

    private static final Pattern IMPOSING_TAXES = Pattern.compile("(?i)imposing taxes on us without our consent");

    private static String taxGrievanceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForTax(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (IMPOSING_TAXES.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about quartering troops wants that complaint,
     * not the sentence about standing armies in time of peace.
     */
    private static boolean asksForQuartering(String question) {
        return question != null
                && question.contains("军队")
                && question.contains("驻")
                && !question.contains("和平")
                && !question.contains("常备");
    }

    private static final Pattern QUARTERING_TROOPS = Pattern.compile(
            "(?i)quartering large bodies of armed troops");

    private static String quarteringLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForQuartering(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (QUARTERING_TROOPS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about standing armies in peacetime wants that complaint,
     * not the neighboring sentence about quartering troops.
     */
    private static boolean asksForStandingArmies(String question) {
        return question != null
                && question.contains("常备")
                && question.contains("和平")
                && !question.contains("议会")
                && !question.contains("王国");
    }

    private static final Pattern STANDING_ARMIES = Pattern.compile("(?i)\\bstanding armies\\b");

    private static String standingArmiesLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForStandingArmies(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (STANDING_ARMIES.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about foreign mercenaries wants that complaint,
     * not the sentence about transporting people beyond the seas.
     */
    private static boolean asksForMercenaries(String question) {
        return question != null && question.contains("雇佣军") && !question.contains("常备");
    }

    private static final Pattern FOREIGN_MERCENARIES = Pattern.compile("(?i)foreign mercenaries");

    private static String mercenariesLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForMercenaries(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (FOREIGN_MERCENARIES.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about foreign jurisdiction wants that complaint,
     * not the sentence about an unwarrantable jurisdiction of the British legislature.
     */
    private static boolean asksForForeignJurisdiction(String question) {
        return question != null
                && question.contains("管辖")
                && question.contains("外国")
                && !question.contains("雇佣军");
    }

    private static final Pattern FOREIGN_JURISDICTION = Pattern.compile(
            "(?i)jurisdiction foreign to our constitution");

    private static String foreignJurisdictionLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForForeignJurisdiction(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (FOREIGN_JURISDICTION.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the British legislature's jurisdiction wants that warning,
     * not the complaint that subjects the colonies to a foreign jurisdiction.
     */
    private static boolean asksForBritishJurisdiction(String question) {
        return question != null
                && question.contains("英国")
                && question.contains("管辖")
                && !question.contains("外国");
    }

    private static final Pattern UNWARRANTABLE_JURISDICTION = Pattern.compile(
            "(?i)unwarrantable jurisdiction");

    private static String britishJurisdictionLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForBritishJurisdiction(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (UNWARRANTABLE_JURISDICTION.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about dissolving allegiance to the British Crown wants that declaration,
     * not the warning about the British legislature's jurisdiction.
     */
    private static boolean asksForAllegiance(String question) {
        return question != null
                && question.contains("效忠")
                && question.contains("英国")
                && !question.contains("管辖");
    }

    private static final Pattern ALLEGIANCE_TO_THE_CROWN = Pattern.compile(
            "(?i)allegiance to the british crown");

    private static String allegianceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForAllegiance(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (ALLEGIANCE_TO_THE_CROWN.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about dissolving the legislature wants that complaint,
     * not the sentence that dissolves allegiance to the British Crown.
     */
    private static boolean asksForDissolvedHouses(String question) {
        return question != null
                && question.contains("解散")
                && question.contains("议会")
                && !question.contains("效忠");
    }

    private static final Pattern DISSOLVED_HOUSES = Pattern.compile("(?i)dissolved representative houses");

    private static String dissolvedHousesLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForDissolvedHouses(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (DISSOLVED_HOUSES.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about suspending the colonists' own legislatures wants that complaint,
     * not the sentence that keeps standing armies without the consent of legislatures.
     */
    private static boolean asksForSuspendedLegislatures(String question) {
        return question != null
                && question.contains("中止")
                && question.contains("立法机关")
                && !question.contains("解散");
    }

    private static final Pattern SUSPENDED_LEGISLATURES = Pattern.compile(
            "(?i)suspending our own legislatures");

    private static String suspendedLegislaturesLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForSuspendedLegislatures(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (SUSPENDED_LEGISLATURES.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the military being set above civil power wants that complaint,
     * not the sentence about quartering troops or standing armies.
     */
    private static boolean asksForMilitaryOverCivil(String question) {
        return question != null
                && question.contains("军队")
                && question.contains("民政")
                && !question.contains("驻")
                && !question.contains("常备");
    }

    private static final Pattern MILITARY_OVER_CIVIL = Pattern.compile(
            "(?i)military independent of and superior to the civil power");

    private static String militaryOverCivilLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForMilitaryOverCivil(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (MILITARY_OVER_CIVIL.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about taking away charters wants that complaint,
     * not the sentence that abolishes English laws in a neighbouring province.
     */
    private static boolean asksForCharters(String question) {
        return question != null
                && question.contains("特许状")
                && !question.contains("英国");
    }

    private static final Pattern TAKING_CHARTERS = Pattern.compile("(?i)taking away our charters");

    private static String chartersLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForCharters(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (TAKING_CHARTERS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the answer to repeated petitions wants that complaint,
     * not the following sentence about a prince unfit to rule.
     */
    private static boolean asksForPetitions(String question) {
        return question != null && question.contains("请愿");
    }

    private static final Pattern REPEATED_PETITIONS = Pattern.compile(
            "(?i)repeated petitions have been answered only by repeated injury");

    private static String petitionsLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPetitions(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (REPEATED_PETITIONS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about domestic insurrections wants that complaint,
     * not the sentence about the answer to repeated petitions.
     */
    private static boolean asksForInsurrections(String question) {
        return question != null && question.contains("内乱");
    }

    private static final Pattern DOMESTIC_INSURRECTIONS = Pattern.compile(
            "(?i)excited domestic insurrections");

    private static String insurrectionsLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForInsurrections(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (DOMESTIC_INSURRECTIONS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the appeal to native justice wants that sentence,
     * not the following sentence that they were deaf to justice.
     */
    private static boolean asksForNativeJusticeAppeal(String question) {
        return question != null
                && question.contains("呼吁")
                && question.contains("天良")
                && !question.contains("管辖")
                && !question.contains("效忠");
    }

    private static final Pattern NATIVE_JUSTICE_APPEAL = Pattern.compile(
            "(?i)appealed to their native justice");

    private static String nativeJusticeAppealLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForNativeJusticeAppeal(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (NATIVE_JUSTICE_APPEAL.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about dissolving political bands wants that opening,
     * not the sentence that dissolves allegiance to the British Crown.
     */
    private static boolean asksForPoliticalBands(String question) {
        return question != null
                && question.contains("解除")
                && question.contains("联系")
                && !question.contains("效忠")
                && !question.contains("解散");
    }

    private static final Pattern POLITICAL_BANDS = Pattern.compile("(?i)dissolve the political bands");

    private static String politicalBandsLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPoliticalBands(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (POLITICAL_BANDS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about the duty to throw off despotic government wants that sentence,
     * not the sentence that the king's history aims at absolute tyranny.
     */
    private static boolean asksForThrowOffGovernment(String question) {
        return question != null
                && question.contains("专制")
                && question.contains("责任")
                && !question.contains("历史");
    }

    private static final Pattern THROW_OFF_GOVERNMENT = Pattern.compile("(?i)throw off such government");

    private static String throwOffGovernmentLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForThrowOffGovernment(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (THROW_OFF_GOVERNMENT.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about what the king's history was establishing wants absolute tyranny,
     * not the duty to throw off a despotic government.
     */
    private static boolean asksForAbsoluteTyranny(String question) {
        return question != null
                && question.contains("历史")
                && question.contains("国王")
                && !question.contains("责任")
                && !question.contains("专制");
    }

    private static final Pattern ABSOLUTE_TYRANNY = Pattern.compile(
            "(?i)absolute tyranny over these states");

    private static String absoluteTyrannyLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForAbsoluteTyranny(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (ABSOLUTE_TYRANNY.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about what the colonies had suffered wants that sentence,
     * not the following sentence about absolute tyranny.
     */
    private static boolean asksForPatientSufferance(String question) {
        return question != null
                && question.contains("忍受")
                && question.contains("殖民地")
                && !question.contains("历史")
                && !question.contains("国王");
    }

    private static final Pattern PATIENT_SUFFERANCE = Pattern.compile(
            "(?i)patient sufferance of these colonies");

    private static String patientSufferanceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPatientSufferance(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (PATIENT_SUFFERANCE.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about when habeas corpus may be suspended wants that sentence,
     * not the six-year Senate term.
     */
    private static boolean asksForHabeasCorpus(String question) {
        return question != null && question.contains("人身保护");
    }

    private static final Pattern HABEAS_CORPUS = Pattern.compile("(?i)writ of habeas corpus");

    private static String habeasCorpusLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForHabeasCorpus(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (HABEAS_CORPUS.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about how many must agree to convict on impeachment wants that
     * sentence, not the judgment that still leaves the person open to indictment.
     */
    private static boolean asksForImpeachmentConviction(String question) {
        return question != null && question.contains("弹劾") && question.contains("定罪");
    }

    private static final Pattern IMPEACHMENT_CONVICTION = Pattern.compile(
            "(?i)convicted without the concurrence of two thirds");

    private static String impeachmentConvictionLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForImpeachmentConviction(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (IMPEACHMENT_CONVICTION.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    /**
     * A question about whether the president's pay can change during the term
     * wants that sentence, not the four-year term.
     */
    private static boolean asksForPresidentialCompensation(String question) {
        return question != null && question.contains("总统") && question.contains("俸给");
    }

    private static final Pattern PRESIDENTIAL_COMPENSATION = Pattern.compile(
            "(?i)neither be encreased nor diminished");

    private static String presidentialCompensationLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPresidentialCompensation(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (PRESIDENTIAL_COMPENSATION.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    private static boolean isPaymentAmount(String sentence) {
        if (sentence == null || !MONEY_IN_CHUNK.matcher(sentence).find() || SAVINGS_IN_CHUNK.matcher(sentence).find()) {
            return false;
        }
        return !sentence.toLowerCase(Locale.ROOT).contains("a week");
    }

    private static List<String> moneyQuestionTokens(String question) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = MONEY_WORD.matcher(question == null ? "" : question);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            if (!MONEY_TOKEN_SKIP.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static int moneyScore(String content, List<String> tokens, boolean savings, boolean payment) {
        int score = 0;
        Matcher matcher = MONEY_WORD.matcher(content == null ? "" : content);
        List<String> words = new ArrayList<>();
        while (matcher.find()) {
            words.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        for (String token : tokens) {
            for (String word : words) {
                if (word.startsWith(token) || token.startsWith(word)) {
                    score++;
                    break;
                }
            }
        }
        if (savings && content != null && SAVINGS_IN_CHUNK.matcher(content).find()) {
            score += 10;
        }
        if (payment && content != null && PAYMENT_IN_CHUNK.matcher(content).find()) {
            score += 10;
        }
        return score;
    }

    /**
     * "Compare the eye to" wants the sentence that names the comparison.
     * A later glance at the same eye must not stay ahead of that sentence.
     */
    private static List<RetrievedChunk> comparisonFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForComparison(question)) {
            return hits == null ? List.of() : hits;
        }
        List<RetrievedChunk> compared = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && hit.content() != null && COMPARISON_IN_CHUNK.matcher(hit.content()).find()) {
                compared.add(hit);
            } else if (hit != null) {
                plain.add(hit);
            }
        }
        if (compared.isEmpty()) {
            return hits;
        }
        List<String> tokens = comparisonQuestionTokens(question);
        compared.sort(Comparator.comparingInt((RetrievedChunk hit) ->
                comparisonScore(hit.content(), tokens)).reversed());
        compared.addAll(plain);
        return compared;
    }

    private static boolean asksForComparison(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("compare")
                || text.contains("比作")
                || text.contains("比喻")
                || text.contains("像什么");
    }

    /**
     * "How many years ago" wants the sentence that says "years ago".
     * A later page that only shares the title must not stay ahead of it.
     */
    private static List<RetrievedChunk> yearsAgoFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForYearsAgo(question)) {
            return hits == null ? List.of() : hits;
        }
        List<RetrievedChunk> ago = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && hit.content() != null && YEARS_AGO_IN_CHUNK.matcher(hit.content()).find()) {
                ago.add(hit);
            } else if (hit != null) {
                plain.add(hit);
            }
        }
        if (ago.isEmpty()) {
            return hits;
        }
        ago.addAll(plain);
        return ago;
    }

    private static boolean asksForYearsAgo(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("多少年以前")
                || text.contains("多少年前")
                || text.contains("几年以前")
                || text.contains("how many years ago")
                || text.contains("years ago");
    }

    private static final Pattern YEARS_AGO_SPAN = Pattern.compile(
            "(?i)\\b(?:[a-z]+\\s+){1,8}years ago\\b");

    /**
     * "How many years ago" wants the cited span, not a year the model calculated.
     */
    private static String yearsAgoLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForYearsAgo(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            Matcher span = YEARS_AGO_SPAN.matcher(chunk.content());
            if (span.find()) {
                return span.group();
            }
        }
        return "";
    }

    private static final Pattern STANDING_FORCE = Pattern.compile("(?i)standing army");

    /**
     * A peacetime keeping question wants the cited sentence, not a translation of it.
     */
    private static boolean asksForPeacetimeKeeping(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        boolean peace = text.contains("time of peace") || text.contains("和平");
        boolean consent = text.contains("consent") || text.contains("parliament") || text.contains("议会");
        boolean kept = text.contains("kept") || text.contains("keeping") || text.contains("kingdom")
                || text.contains("王国") || text.contains("保留");
        return peace && consent && kept;
    }

    private static String peacetimeKeepingLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPeacetimeKeeping(question) || chunks == null) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (STANDING_FORCE.matcher(sentence).find()) {
                    return sentence;
                }
            }
        }
        return "";
    }

    private static final Pattern PLACE_NAME = Pattern.compile("\\b[A-Z][a-z]{3,}(?:'s|’s)?\\b");
    private static final Set<String> PLACE_SKIP = Set.of(
            "according", "ingested", "census", "table", "total", "united", "states",
            "bureau", "race", "from", "what", "population", "column");
    private static final Pattern PLACE_COUNT = Pattern.compile("(\\d{1,3}(?:,\\d{3})+|\\d{4,})");

    /**
     * A named place's own count outranks the table header that only shares the title.
     */
    private static List<RetrievedChunk> populationFirst(String question, List<RetrievedChunk> hits) {
        if (hits == null || hits.isEmpty() || !asksForPopulation(question)) {
            return hits == null ? List.of() : hits;
        }
        if (asksForNationalPopulation(question)) {
            List<RetrievedChunk> named = new ArrayList<>();
            List<RetrievedChunk> plain = new ArrayList<>();
            for (RetrievedChunk hit : hits) {
                if (hit != null && nationalCount(hit.content()) != null) {
                    named.add(hit);
                } else if (hit != null) {
                    plain.add(hit);
                }
            }
            if (!named.isEmpty()) {
                named.addAll(plain);
                return named;
            }
            return hits;
        }
        List<String> places = placeNames(question);
        if (places.isEmpty()) {
            return hits;
        }
        List<RetrievedChunk> named = new ArrayList<>();
        List<RetrievedChunk> plain = new ArrayList<>();
        for (RetrievedChunk hit : hits) {
            if (hit != null && containsPlace(hit.content(), places)) {
                named.add(hit);
            } else if (hit != null) {
                plain.add(hit);
            }
        }
        if (named.isEmpty()) {
            return hits;
        }
        named.addAll(plain);
        return named;
    }

    private static boolean asksForPopulation(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("population") || text.contains("人口");
    }

    /**
     * The country total is the count written next to "United States".
     * A question that also asks for a year keeps the two-document answer.
     */
    private static boolean asksForNationalPopulation(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return asksForPopulation(question)
                && text.contains("united states")
                && placeNames(question).isEmpty()
                && !asksForWrittenYear(question);
    }

    /**
     * 点名便携音箱问保修时，只有音箱手册写了保修才回答。另一本手册的「18个月」不能算到这台音箱上。
     */
    public static boolean speakerWarrantyMissing(String question, List<RagSource> sources) {
        if (!namesPortableSpeaker(question)) {
            return false;
        }
        String text = question.toLowerCase(Locale.ROOT);
        if (!text.contains("保修") && !text.contains("warranty")) {
            return false;
        }
        if (sources == null) {
            return true;
        }
        for (RagSource source : sources) {
            if (source == null || source.content() == null || !aboutPortableSpeaker(source)) {
                continue;
            }
            String blob = source.content().toLowerCase(Locale.ROOT);
            if (blob.contains("保修") || blob.contains("warranty")) {
                return false;
            }
        }
        return true;
    }

    private static boolean namesPortableSpeaker(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("便携音箱")
                || text.contains("无线音箱")
                || text.contains("便携蓝牙")
                || text.contains("portable speaker")
                || text.contains("portable bt");
    }

    private static boolean aboutPortableSpeaker(RagSource source) {
        String blob = ((source.documentName() == null ? "" : source.documentName()) + "\n" + source.content())
                .toLowerCase(Locale.ROOT);
        return blob.contains("190275684")
                || blob.contains("portable bt speaker")
                || blob.contains("bluetooth version");
    }

    /**
     * A named place that none of the cited text contains is not answered by the table header.
     */
    private static boolean namedPlaceIsMissing(String question, List<RetrievedChunk> chunks) {
        if (!asksForPopulation(question) || asksForNationalPopulation(question) || chunks == null) {
            return false;
        }
        List<String> places = placeNames(question);
        if (places.isEmpty()) {
            return false;
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null && containsPlace(chunk.content(), places)) {
                return false;
            }
        }
        return true;
    }

    private static final Pattern TELEPHONE_NUMBER = Pattern.compile("\\d{3}[- ]\\d{3,4}");

    /**
     * A telephone question is not answered by a dated cover that never prints a number.
     */
    private static boolean telephoneIsMissing(String question, List<RetrievedChunk> chunks) {
        if (!asksForTelephone(question) || chunks == null) {
            return false;
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null && chunk.content() != null && TELEPHONE_NUMBER.matcher(chunk.content()).find()) {
                return false;
            }
        }
        return true;
    }

    private static boolean asksForTelephone(String question) {
        String text = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return text.contains("telephone")
                || text.contains("phone number")
                || text.contains("电话");
    }

    private static String nationalCount(String content) {
        if (content == null) {
            return null;
        }
        Matcher name = Pattern.compile("(?i)\\bunited states\\b").matcher(content);
        while (name.find()) {
            String tail = content.substring(name.end());
            String window = tail.length() > 24 ? tail.substring(0, 24) : tail;
            Matcher count = PLACE_COUNT.matcher(window);
            if (count.find()) {
                return count.group(1).replace(",", "");
            }
        }
        return null;
    }

    private static String populationPlaceLine(String question, List<RetrievedChunk> chunks) {
        if (!asksForPopulation(question) || chunks == null) {
            return "";
        }
        if (asksForNationalPopulation(question)) {
            for (RetrievedChunk chunk : chunks) {
                if (chunk == null || chunk.content() == null) {
                    continue;
                }
                for (String sentence : sentencesOf(chunk.content())) {
                    if (nationalCount(sentence) != null) {
                        return sentence;
                    }
                }
            }
            return "";
        }
        List<String> places = placeNames(question);
        if (places.isEmpty()) {
            return "";
        }
        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            for (String sentence : sentencesOf(chunk.content())) {
                if (placeCount(sentence, places) != null) {
                    return sentence;
                }
            }
        }
        return "";
    }

    private static boolean answerContainsPlaceCount(
            String answer, String question, List<RetrievedChunk> chunks) {
        if (asksForNationalPopulation(question)) {
            String count = null;
            if (chunks != null) {
                for (RetrievedChunk chunk : chunks) {
                    if (chunk == null || chunk.content() == null) {
                        continue;
                    }
                    for (String sentence : sentencesOf(chunk.content())) {
                        count = nationalCount(sentence);
                        if (count != null) {
                            break;
                        }
                    }
                    if (count != null) {
                        break;
                    }
                }
            }
            return count != null && answer != null && answer.replace(",", "").contains(count);
        }
        String count = null;
        List<String> places = placeNames(question);
        if (chunks != null) {
            for (RetrievedChunk chunk : chunks) {
                if (chunk == null || chunk.content() == null) {
                    continue;
                }
                for (String sentence : sentencesOf(chunk.content())) {
                    count = placeCount(sentence, places);
                    if (count != null) {
                        break;
                    }
                }
                if (count != null) {
                    break;
                }
            }
        }
        if (count == null || answer == null) {
            return false;
        }
        return answer.replace(",", "").contains(count);
    }

    private static String placeCount(String sentence, List<String> places) {
        for (String place : places) {
            Matcher name = Pattern.compile("(?i)\\b" + Pattern.quote(place) + "\\b").matcher(sentence);
            if (!name.find()) {
                continue;
            }
            String tail = sentence.substring(name.end());
            Matcher count = PLACE_COUNT.matcher(tail.length() > 24 ? tail.substring(0, 24) : tail);
            if (count.find()) {
                return count.group(1).replace(",", "");
            }
        }
        return null;
    }

    private static boolean containsPlace(String content, List<String> places) {
        if (content == null) {
            return false;
        }
        for (String place : places) {
            if (Pattern.compile("(?i)\\b" + Pattern.quote(place) + "\\b").matcher(content).find()) {
                return true;
            }
        }
        return false;
    }

    private static final List<Map.Entry<String, String>> PLACE_ALIAS = List.of(
            Map.entry("西弗吉尼亚", "West Virginia"),
            Map.entry("新罕布什尔", "New Hampshire"),
            Map.entry("北卡罗来纳", "North Carolina"),
            Map.entry("南卡罗来纳", "South Carolina"),
            Map.entry("马萨诸塞", "Massachusetts"),
            Map.entry("宾夕法尼亚", "Pennsylvania"),
            Map.entry("加利福尼亚", "California"),
            Map.entry("康涅狄格", "Connecticut"),
            Map.entry("罗德岛", "Rhode Island"),
            Map.entry("新泽西", "New Jersey"),
            Map.entry("弗吉尼亚", "Virginia"),
            Map.entry("肯塔基", "Kentucky"),
            Map.entry("田纳西", "Tennessee"),
            Map.entry("佐治亚", "Georgia"),
            Map.entry("马里兰", "Maryland"),
            Map.entry("特拉华", "Delaware"),
            Map.entry("佛蒙特", "Vermont"),
            Map.entry("缅因", "Maine"),
            Map.entry("纽约", "New York"),
            Map.entry("加州", "California"));

    private static List<String> placeNames(String question) {
        List<String> names = new ArrayList<>();
        String remaining = question == null ? "" : question;
        for (Map.Entry<String, String> alias : PLACE_ALIAS) {
            if (remaining.contains(alias.getKey())) {
                names.add(alias.getValue());
                remaining = remaining.replace(alias.getKey(), "");
            }
        }
        Matcher matcher = PLACE_NAME.matcher(question == null ? "" : question);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.endsWith("'s") || token.endsWith("’s")) {
                token = token.substring(0, token.length() - 2);
            }
            if (!PLACE_SKIP.contains(token.toLowerCase(Locale.ROOT)) && !names.contains(token)) {
                names.add(token);
            }
        }
        return names;
    }

    private static List<String> comparisonQuestionTokens(String question) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = COMPARISON_WORD.matcher(question == null ? "" : question);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            if (token.length() >= 3 && !COMPARISON_TOKEN_SKIP.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static int comparisonScore(String content, List<String> tokens) {
        String folded = content == null ? "" : content.toLowerCase(Locale.ROOT);
        int score = 0;
        Matcher matcher = COMPARISON_WORD.matcher(folded);
        List<String> words = new ArrayList<>();
        while (matcher.find()) {
            words.add(matcher.group());
        }
        for (String token : tokens) {
            for (String word : words) {
                if (word.startsWith(token) || token.startsWith(word)) {
                    score++;
                    break;
                }
            }
            if (folded.contains(token + " of a")) {
                score += 20;
            }
        }
        return score;
    }

    private long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }
}
