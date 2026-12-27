package com.mutidataagent.rag.chunk;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HeadingPathResolverTest {

    @Test
    void decimalNumberingBuildsBreadcrumb() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("1 开箱", "1", 0)).isEqualTo("1 开箱");
        assertThat(resolver.advance("1.2 附件清单", "1.2", 0)).isEqualTo("1 开箱 / 1.2 附件清单");
        assertThat(resolver.advance("1.2.3 螺丝", "1.2.3", 0)).isEqualTo("1 开箱 / 1.2 附件清单 / 1.2.3 螺丝");
    }

    @Test
    void decimalSkipMakesStandaloneHeading() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        resolver.advance("1 开箱", "1", 0);
        assertThat(resolver.advance("2.4 保养", "2.4", 0)).isEqualTo("2.4 保养");
    }

    @Test
    void chineseNumberingNestsThreeLevels() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("一、概述", "一、", 0)).isEqualTo("一、概述");
        assertThat(resolver.advance("（一）背景", "（一）", 0)).isEqualTo("一、概述 / （一）背景");
        assertThat(resolver.advance("1. 细节", "1", 0)).isEqualTo("一、概述 / （一）背景 / 1. 细节");
    }

    @Test
    void chapterSectionArticleNumbering() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("第1章 总则", "第1章", 0)).isEqualTo("第1章 总则");
        assertThat(resolver.advance("第2节 适用范围", "第2节", 0)).isEqualTo("第1章 总则 / 第2节 适用范围");
    }

    @Test
    void legalNumberingLowersSectionUnderArticle() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("Article I Scope", "Article I", 0)).isEqualTo("Article I Scope");
        assertThat(resolver.advance("Section 2 Terms", "Section 2", 0))
                .isEqualTo("Article I Scope / Section 2 Terms");
    }

    @Test
    void explicitWordHeadingLevelControlsHierarchy() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("1 概述", "1", 1)).isEqualTo("1 概述");
        assertThat(resolver.advance("1.1 背景", "1.1", 2)).isEqualTo("1 概述 / 1.1 背景");
        assertThat(resolver.advance("1.1.1 细节", "1.1.1", 3)).isEqualTo("1 概述 / 1.1 背景 / 1.1.1 细节");
    }

    @Test
    void explicitUnnumberedLevelUsesStack() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("标题A", null, 1)).isEqualTo("标题A");
        assertThat(resolver.advance("子标题", null, 2)).isEqualTo("标题A / 子标题");
    }

    @Test
    void unnumberedStyledHeadingDefaultsToLevelOne() {
        HeadingPathResolver resolver = new HeadingPathResolver();
        assertThat(resolver.advance("显著标题", null, 0)).isEqualTo("显著标题");
        assertThat(resolver.advance("正文标题", null, 0)).isEqualTo("正文标题");
    }

    @Test
    void wordHeadingLevelParsesStyles() {
        assertThat(HeadingPathResolver.wordHeadingLevel("Heading1")).isEqualTo(1);
        assertThat(HeadingPathResolver.wordHeadingLevel("Heading6")).isEqualTo(6);
        assertThat(HeadingPathResolver.wordHeadingLevel("标题2")).isEqualTo(2);
        assertThat(HeadingPathResolver.wordHeadingLevel("Title")).isEqualTo(1);
        assertThat(HeadingPathResolver.wordHeadingLevel("Body")).isZero();
        assertThat(HeadingPathResolver.wordHeadingLevel(null)).isZero();
    }

    @Test
    void tocDotLinesAreDetected() {
        assertThat(HeadingPathResolver.isTocLine("1 概述……3")).isTrue();
        assertThat(HeadingPathResolver.isTocLine("1 Overview........5")).isTrue();
        assertThat(HeadingPathResolver.isTocLine("1 概述 打开包装")).isFalse();
    }
}