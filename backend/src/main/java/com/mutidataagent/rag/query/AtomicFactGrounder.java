package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性的原子事实核验：从最终回答中抽取数字、日期、姓名、普通实体、带引号的原文、否定和结论，
 * 并逐一在引用片段里查找支撑。不做语义推断，仅做确定性比对。
 */
public final class AtomicFactGrounder {

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)?");
    private static final Pattern DATE = Pattern.compile(
            "\\b(?:19|20)\\d{2}[-/.年]\\d{1,2}(?:[-/.月]\\d{1,2})?\\b|\\b(?:1[5-9]\\d{2}|20\\d{2})\\b");
    private static final Pattern QUOTED_IN_ANSWER = Pattern.compile(
            "[\"'“”「」『』]([^\"'“”「」『』]{2,120})[\"'“”「」『』]");
    private static final Pattern ENTITY = Pattern.compile("\\b[A-Z]{2,}[A-Z0-9]*\\b");
    private static final Pattern CHINESE_NAME_INTRO = Pattern.compile(
            "(?:作者是|诗人是|姓名是|名字是|名为|叫做)");
    private static final Pattern CHINESE_NAME_SPEAKER = Pattern.compile(
            "(?<![\\p{IsHan}])([\\p{IsHan}]{2,4})(?:说|写道|写到|指出)");
    private static final String[] COMPOUND_SURNAMES = {
            "欧阳", "司马", "上官", "诸葛", "司徒", "夏侯", "皇甫", "长孙", "慕容", "东方"
    };
    private static final String SINGLE_SURNAMES =
            "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏水窦章云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳唐罗薛伍余元卜顾孟平黄和穆萧尹姚邵汪祁毛禹狄米贝明臧计伏成戴谈宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路娄危江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊胡凌霍虞万柯管卢莫经房裘缪干解应宗丁宣邓郁单杭洪包诸左石崔吉钮龚程嵇邢裴陆荣翁荀羊惠甄曲家封芮羿储靳汲邴糜松井段富巫乌焦巴弓牧隗山谷车侯宓蓬全郗班仰秋仲伊宫宁仇栾暴甘厉戎祖武符刘景詹束龙叶幸司韶郜黎蓟薄印宿白怀蒲邰从鄂索咸籍赖卓蔺屠蒙池乔阴胥能苍双闻莘党翟谭贡劳姬申扶堵冉宰郦雍桑桂濮牛寿通边扈燕冀浦尚农温别庄晏柴瞿阎充慕连茹习宦艾鱼容向古易慎戈廖庾终暨居衡步都耿满弘匡国文寇广禄阙东殴殳沃利蔚越夔隆师巩厍聂晁勾敖融冷訾辛阚那简饶空曾沙养鞠须丰巢关蒯相查后荆红游竺权逯盖";
    private static final Pattern ANSWER_NEGATION = Pattern.compile(
            "(并没有|没有|并非|并不是|不是|并未|未)([\\p{IsHan}]{2,6})");
    private static final Pattern ENGLISH_NEGATION = Pattern.compile(
            "(?i)\\b(not|never|without)\\s+([A-Za-z][A-Za-z-]{2,})");
    private static final Pattern AFFIRMATIVE = Pattern.compile(
            "(?<!没)有([\\p{IsHan}]{2,6})|(?<!不)是([\\p{IsHan}]{2,6})|(?<![作因以])为([\\p{IsHan}]{2,6})");
    private static final Pattern ENGLISH_AFFIRMATIVE = Pattern.compile(
            "(?i)\\b(?:is|are|was|were)\\s+([A-Za-z][A-Za-z-]{2,})");
    private static final Pattern CHINESE_CONCLUSION = Pattern.compile(
            "(?:因此|所以|由此可见|综上所述|结论是|结论为)[，,：:]?([\\p{IsHan}]{2,24})");
    private static final Pattern ENGLISH_CONCLUSION = Pattern.compile(
            "(?i)\\b(?:therefore|thus|in conclusion)[,:]?\\s+([A-Za-z][^.]{2,80})");
    private static final Set<String> NEGATION_SKIP = Set.of(
            "提到", "提及", "说明", "记载", "写出", "写到", "能", "必", "来", "知", "曾", "必要");
    private static final Pattern ORDINARY_ENTITY = Pattern.compile(
            "(?:位于|产自|产地是|地点是|公司是|机构是|品牌是|产品是|来自)([\\p{IsHan}]{2,8})");
    private static final Set<String> ENTITY_STOPS = Set.of(
            "这里", "那里", "原文", "文档", "片段", "引用", "上述", "以下", "本次", "该地", "本地");
    private static final Set<String> NAME_STOPS = Set.of(
            "文章", "文档", "原文", "文件", "文本", "文化", "文学", "文明", "因此", "所以", "但是",
            "如果", "这个", "那个", "可以", "游客", "人们", "我们", "他们", "你们", "自己", "什么",
            "怎么", "如何", "不是", "没有", "已经", "还是", "或者", "以及", "其中", "根据", "通过");

    public GroundingReport verify(String answer, List<RetrievedChunk> cited) {
        return verify(answer, cited, "");
    }

    public GroundingReport verify(String answer, List<RetrievedChunk> cited, String question) {
        List<RetrievedChunk> safeChunks = cited == null ? List.of() : cited;
        String answerText = answer == null ? "" : answer;
        String questionText = question == null ? "" : question;
        List<AtomicClaim> claims = new ArrayList<>();

        claims.addAll(extractDates(answerText, safeChunks));
        claims.addAll(extractNumbers(answerText, safeChunks));
        claims.addAll(extractEntities(answerText, safeChunks));
        claims.addAll(extractQuotedSpans(answerText, safeChunks));
        claims.addAll(extractChineseNames(answerText, safeChunks, questionText));
        claims.addAll(extractOrdinaryEntities(answerText, safeChunks, questionText));
        claims.addAll(extractNegations(answerText, safeChunks));
        claims.addAll(extractConclusions(answerText, safeChunks));

        boolean fullySupported = !claims.isEmpty()
                && claims.stream().allMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.SUPPORTED);
        return new GroundingReport(List.copyOf(claims), fullySupported);
    }

    private List<AtomicClaim> extractNumbers(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher matcher = NUMBER.matcher(answer);
        while (matcher.find()) {
            String token = matcher.group();
            String folded = fold(token);
            if (folded.length() < 2) {
                continue;
            }
            if (!seen.add(folded)) {
                continue;
            }
            claims.add(ground(folded, token, AtomicClaim.ClaimType.NUMBER, cited));
        }
        return claims;
    }

    private List<AtomicClaim> extractDates(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Matcher matcher = DATE.matcher(answer);
        while (matcher.find()) {
            String token = matcher.group();
            claims.add(ground(fold(token), token, AtomicClaim.ClaimType.DATE, cited));
        }
        return claims;
    }

    private List<AtomicClaim> extractEntities(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Matcher matcher = ENTITY.matcher(answer);
        while (matcher.find()) {
            String token = matcher.group();
            if (fold(token).length() < 2) {
                continue;
            }
            claims.add(ground(fold(token), token, AtomicClaim.ClaimType.ENTITY, cited));
        }
        return claims;
    }

    private List<AtomicClaim> extractChineseNames(String answer, List<RetrievedChunk> cited, String question) {
        List<AtomicClaim> claims = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collectIntroducedNames(answer, cited, question, claims, seen);
        collectChineseNames(CHINESE_NAME_SPEAKER, answer, cited, question, claims, seen);
        return claims;
    }

    private void collectIntroducedNames(
            String answer,
            List<RetrievedChunk> cited,
            String question,
            List<AtomicClaim> claims,
            Set<String> seen) {
        Matcher matcher = CHINESE_NAME_INTRO.matcher(answer);
        while (matcher.find()) {
            String token = shortestPersonalName(answer.substring(matcher.end()));
            addNameClaim(token, cited, question, claims, seen);
        }
    }

    private static String shortestPersonalName(String tail) {
        int han = 0;
        while (han < tail.length() && han < 4 && Character.isIdeographic(tail.charAt(han))) {
            han++;
        }
        for (int length = 2; length <= han; length++) {
            String token = tail.substring(0, length);
            if (isPersonalName(token)) {
                return token;
            }
        }
        return null;
    }

    private void addNameClaim(
            String token,
            List<RetrievedChunk> cited,
            String question,
            List<AtomicClaim> claims,
            Set<String> seen) {
        if (token == null || question.contains(token) || !seen.add(token)) {
            return;
        }
        claims.add(ground(fold(token), token, AtomicClaim.ClaimType.ENTITY, cited));
    }

    private void collectChineseNames(
            Pattern pattern,
            String answer,
            List<RetrievedChunk> cited,
            String question,
            List<AtomicClaim> claims,
            Set<String> seen) {
        Matcher matcher = pattern.matcher(answer);
        while (matcher.find()) {
            String token = matcher.group(1);
            if (!isPersonalName(token) || !seen.add(token) || question.contains(token)) {
                continue;
            }
            claims.add(ground(fold(token), token, AtomicClaim.ClaimType.ENTITY, cited));
        }
    }

    private static boolean isPersonalName(String token) {
        if (token == null || NAME_STOPS.contains(token)) {
            return false;
        }
        for (String surname : COMPOUND_SURNAMES) {
            if (token.startsWith(surname)) {
                int given = token.length() - surname.length();
                return given >= 1 && given <= 2;
            }
        }
        return token.length() >= 2
                && token.length() <= 3
                && SINGLE_SURNAMES.indexOf(token.charAt(0)) >= 0;
    }

    private List<AtomicClaim> extractQuotedSpans(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Matcher matcher = QUOTED_IN_ANSWER.matcher(answer);
        while (matcher.find()) {
            String span = matcher.group(1).trim();
            if (span.length() < 2) {
                continue;
            }
            claims.add(ground(fold(span), span, AtomicClaim.ClaimType.QUOTED_SPAN, cited));
        }
        return claims;
    }

    private List<AtomicClaim> extractOrdinaryEntities(
            String answer, List<RetrievedChunk> cited, String question) {
        List<AtomicClaim> claims = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher matcher = ORDINARY_ENTITY.matcher(answer);
        while (matcher.find()) {
            String token = matcher.group(1);
            if (skippedEntity(token) || question.contains(token) || !seen.add(token)) {
                continue;
            }
            claims.add(ground(fold(token), token, AtomicClaim.ClaimType.ENTITY, cited));
        }
        return claims;
    }

    private static boolean skippedEntity(String token) {
        if (ENTITY_STOPS.contains(token)) {
            return true;
        }
        for (String stop : ENTITY_STOPS) {
            if (token.startsWith(stop)) {
                return true;
            }
        }
        return false;
    }

    private List<AtomicClaim> extractConclusions(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collectConclusion(CHINESE_CONCLUSION, answer, cited, claims, seen);
        collectConclusion(ENGLISH_CONCLUSION, answer, cited, claims, seen);
        return claims;
    }

    private void collectConclusion(
            Pattern pattern,
            String answer,
            List<RetrievedChunk> cited,
            List<AtomicClaim> claims,
            Set<String> seen) {
        Matcher matcher = pattern.matcher(answer);
        while (matcher.find()) {
            String body = matcher.group(1).trim();
            if (body.length() < 2 || !seen.add(fold(body))) {
                continue;
            }
            claims.add(ground(fold(body), body, AtomicClaim.ClaimType.CONCLUSION, cited));
        }
    }

    private List<AtomicClaim> extractNegations(String answer, List<RetrievedChunk> cited) {
        List<AtomicClaim> claims = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher matcher = ANSWER_NEGATION.matcher(answer);
        while (matcher.find()) {
            String content = matcher.group(2);
            String phrase = matcher.group();
            if (skippedNegation(content) || !seen.add(phrase)) {
                continue;
            }
            claims.add(ground(fold(phrase), phrase, AtomicClaim.ClaimType.NEGATION, cited));
        }
        Matcher english = ENGLISH_NEGATION.matcher(answer);
        while (english.find()) {
            String phrase = english.group();
            if (!seen.add(fold(phrase))) {
                continue;
            }
            claims.add(ground(fold(phrase), phrase, AtomicClaim.ClaimType.NEGATION, cited));
        }
        collectContradictedAffirmatives(answer, cited, claims, seen);
        return claims;
    }

    private void collectContradictedAffirmatives(
            String answer,
            List<RetrievedChunk> cited,
            List<AtomicClaim> claims,
            Set<String> seen) {
        Matcher matcher = AFFIRMATIVE.matcher(answer);
        while (matcher.find()) {
            addContradiction(answer, cited, claims, seen, hanGroup(matcher), "没有", "不是", "并未", "未");
        }
        Matcher english = ENGLISH_AFFIRMATIVE.matcher(answer);
        while (english.find()) {
            String word = english.group(1);
            if (word.equalsIgnoreCase("not") || !seen.add("not " + word.toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            String negated = "not " + word;
            if (!containsIgnoreCase(answer, negated) && citedContains(cited, negated)) {
                claims.add(new AtomicClaim(
                        english.group(),
                        AtomicClaim.ClaimType.NEGATION,
                        null,
                        "",
                        AtomicClaim.ClaimStatus.UNSUPPORTED));
            }
        }
    }

    private void addContradiction(
            String answer,
            List<RetrievedChunk> cited,
            List<AtomicClaim> claims,
            Set<String> seen,
            String content,
            String... markers) {
        if (content == null) {
            return;
        }
        for (int length = content.length(); length >= 2; length--) {
            String token = content.substring(0, length);
            if (skippedNegation(token)) {
                continue;
            }
            for (String marker : markers) {
                String negated = marker + token;
                if (answer.contains(negated) || !citedContains(cited, negated) || !seen.add(negated)) {
                    continue;
                }
                claims.add(new AtomicClaim(
                        token,
                        AtomicClaim.ClaimType.NEGATION,
                        null,
                        "",
                        AtomicClaim.ClaimStatus.UNSUPPORTED));
                return;
            }
        }
    }

    private static String hanGroup(Matcher matcher) {
        for (int group = 1; group <= matcher.groupCount(); group++) {
            if (matcher.group(group) != null) {
                return matcher.group(group);
            }
        }
        return null;
    }

    private static boolean skippedNegation(String content) {
        for (String prefix : NEGATION_SKIP) {
            if (content.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean citedContains(List<RetrievedChunk> cited, String phrase) {
        String folded = fold(phrase);
        for (RetrievedChunk chunk : cited) {
            if (chunk != null && chunk.content() != null && fold(chunk.content()).contains(folded)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIgnoreCase(String text, String phrase) {
        return text.toLowerCase(java.util.Locale.ROOT).contains(phrase.toLowerCase(java.util.Locale.ROOT));
    }

    private AtomicClaim ground(String folded, String raw, AtomicClaim.ClaimType type, List<RetrievedChunk> cited) {
        for (RetrievedChunk chunk : cited) {
            if (chunk == null || chunk.content() == null) {
                continue;
            }
            if (fold(chunk.content()).contains(folded)) {
                return new AtomicClaim(raw, type, chunk.chunkId(), chunk.content(), AtomicClaim.ClaimStatus.SUPPORTED);
            }
        }
        return new AtomicClaim(raw, type, null, "", AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    private static String fold(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c >= 0xFF01 && c <= 0xFF5E) {
                c = (char) (c - 0xFEE0);
            }
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }
}