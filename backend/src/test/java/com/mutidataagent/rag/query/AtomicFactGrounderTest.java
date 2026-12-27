package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AtomicFactGrounderTest {

    private final AtomicFactGrounder grounder = new AtomicFactGrounder();

    @Test
    void supportedNumbersDatesAndEntitiesAreGroundedWithQuote() {
        RetrievedChunk chunk = chunk("c1",
                "Bluetooth version: V5.0. North gate spare key code is KB03-GATE-4418. Established 1689.");
        GroundingReport report = grounder.verify("密码是 KB03-GATE-4418，蓝牙版本 5.0。", List.of(chunk));

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims()).isNotEmpty();
        assertThat(report.claims()).allMatch(claim -> claim.status() == AtomicClaim.ClaimStatus.SUPPORTED);
        assertThat(report.claims())
                .extracting(AtomicClaim::evidenceChunkId)
                .allMatch("c1"::equals);
        assertThat(report.claims())
                .extracting(AtomicClaim::text)
                .contains("03", "4418", "5.0", "KB03", "GATE");
    }

    @Test
    void hallucinatedNumberIsMarkedUnsupported() {
        RetrievedChunk chunk = chunk("c1", "The document mentions process 42.");
        GroundingReport report = grounder.verify("答案是 777。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.NUMBER
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED
                        && claim.text().equals("777"));
    }

    @Test
    void quotedSpanMustBeContiguousOriginalText() {
        RetrievedChunk chunk = chunk("c1", "Audited for most faithfully for this very day.");
        GroundingReport supported = grounder.verify("原句是「most faithfully」。", List.of(chunk));
        assertThat(supported.fullySupported()).isTrue();
        assertThat(supported.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.QUOTED_SPAN
                        && claim.status() == AtomicClaim.ClaimStatus.SUPPORTED);

        GroundingReport unsupported = grounder.verify("原文写「completely wrong」。", List.of(chunk));
        assertThat(unsupported.fullySupported()).isFalse();
        assertThat(unsupported.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.QUOTED_SPAN
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void chineseNameMissingFromTheChunkIsUnsupported() {
        RetrievedChunk chunk = chunk("c1", "北门备用钥匙由值班人员保管。");
        GroundingReport report = grounder.verify("作者是张伟。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.ENTITY
                        && claim.text().equals("张伟")
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void chineseNameInTheChunkIsSupported() {
        RetrievedChunk chunk = chunk("c1", "作者张伟负责北门钥匙。");
        GroundingReport report = grounder.verify("作者是张伟。", List.of(chunk));

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims())
                .anyMatch(claim -> claim.text().equals("张伟")
                        && claim.status() == AtomicClaim.ClaimStatus.SUPPORTED
                        && "c1".equals(claim.evidenceChunkId()));
    }

    @Test
    void chineseNameAlreadyInTheQuestionIsNotANewClaim() {
        RetrievedChunk chunk = chunk("c1", "三人行，必有我师焉。");
        GroundingReport report = grounder.verify(
                "孔子说：“三人行，必有我师焉。”",
                List.of(chunk),
                "孔子认为和别人同行时应当怎样看待他人？");

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims()).noneMatch(claim -> claim.text().equals("孔子"));
    }

    @Test
    void negationCopiedFromTheChunkIsSupported() {
        RetrievedChunk chunk = chunk("c1", "本产品没有保修期。");
        GroundingReport report = grounder.verify("没有保修期。", List.of(chunk));

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.NEGATION
                        && claim.text().equals("没有保修期")
                        && claim.status() == AtomicClaim.ClaimStatus.SUPPORTED);
    }

    @Test
    void negationMissingFromTheChunkIsUnsupported() {
        RetrievedChunk chunk = chunk("c1", "保修期为两年。");
        GroundingReport report = grounder.verify("没有保修期。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.NEGATION
                        && claim.text().equals("没有保修期")
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void affirmativeAnswerCannotOverrideANegatedChunk() {
        RetrievedChunk chunk = chunk("c1", "本产品没有保修期。");
        GroundingReport report = grounder.verify("有保修期。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.NEGATION
                        && claim.text().equals("保修期")
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void conclusionCopiedFromTheChunkIsSupported() {
        RetrievedChunk chunk = chunk("c1", "北门在夜间关闭，因此夜间不能入园。");
        GroundingReport report = grounder.verify("因此夜间不能入园。", List.of(chunk));

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.CONCLUSION
                        && claim.text().equals("夜间不能入园")
                        && claim.status() == AtomicClaim.ClaimStatus.SUPPORTED);
    }

    @Test
    void inventedConclusionIsUnsupported() {
        RetrievedChunk chunk = chunk("c1", "北门备用钥匙由值班人员保管。");
        GroundingReport report = grounder.verify("因此景区已经关闭。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.CONCLUSION
                        && claim.text().equals("景区已经关闭")
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void ordinaryEntityInTheChunkIsSupported() {
        RetrievedChunk chunk = chunk("c1", "备用钥匙位于西城仓库。");
        GroundingReport report = grounder.verify("位于西城仓库。", List.of(chunk));

        assertThat(report.fullySupported()).isTrue();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.ENTITY
                        && claim.text().equals("西城仓库")
                        && claim.status() == AtomicClaim.ClaimStatus.SUPPORTED
                        && "c1".equals(claim.evidenceChunkId()));
    }

    @Test
    void inventedOrdinaryEntityIsUnsupported() {
        RetrievedChunk chunk = chunk("c1", "备用钥匙由值班人员保管。");
        GroundingReport report = grounder.verify("位于东城。", List.of(chunk));

        assertThat(report.fullySupported()).isFalse();
        assertThat(report.claims())
                .anyMatch(claim -> claim.type() == AtomicClaim.ClaimType.ENTITY
                        && claim.text().equals("东城")
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
    }

    @Test
    void ordinaryEntityAlreadyInTheQuestionIsNotANewClaim() {
        RetrievedChunk chunk = chunk("c1", "备用钥匙由值班人员保管。");
        GroundingReport report = grounder.verify(
                "位于西城。",
                List.of(chunk),
                "西城的备用钥匙由谁保管？");

        assertThat(report.claims()).noneMatch(claim -> claim.text().equals("西城"));
    }

    @Test
    void ordinaryChineseSentenceDoesNotInventAName() {
        RetrievedChunk chunk = chunk("c1", "Visitors can query attraction information.");
        GroundingReport report = grounder.verify("游客可以查询景点信息。", List.of(chunk));

        assertThat(report.claims()).isEmpty();
        assertThat(report.fullySupported()).isFalse();
    }

    private static RetrievedChunk chunk(String id, String content) {
        return new RetrievedChunk(id, "doc-1", "sample.txt", 1, null, content, 0.8, Map.of());
    }
}