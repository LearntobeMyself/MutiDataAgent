package com.mutidataagent.rag.chunk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mutidataagent.testing.ResultMeta;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class E2SectionScorecardTest {

    static final String PAGE = """
            库房备忘不是正式目录，标题编号不连续，也没有统一的字体标记。
            1 开箱 打开包装后先核对附件是否齐全。
            1.2 附件清单 附件包括电源线和滤网各一件。
            2.4 保养 每周用干布清洁滤网，不要水洗。
            4 存放 不用时放在干燥处并盖上防尘罩。
            4.3 防潮 梅雨季要放入干燥剂。
            6 搬运 搬运时保持直立，不可倒放。
            6.1 重量 单台毛重是640克。
            9 保修 保修期是18个月，不含人为损坏。
            """;

    private static final List<Item> ITEMS = List.of(
            new Item("E2-01", "核对附件", "1 开箱"),
            new Item("E2-02", "电源线和滤网", "1 开箱 / 1.2 附件清单"),
            new Item("E2-03", "不要水洗", "2.4 保养"),
            new Item("E2-04", "防尘罩", "4 存放"),
            new Item("E2-05", "干燥剂", "4 存放 / 4.3 防潮"),
            new Item("E2-06", "不可倒放", "6 搬运"),
            new Item("E2-07", "640克", "6 搬运 / 6.1 重量"),
            new Item("E2-08", "18个月", "9 保修")
    );

    @Test
    void headingSectionsBeatParagraphSections() throws Exception {
        TextChunker oldChunker = new TextChunker(400);
        HeadingTextChunker newChunker = new HeadingTextChunker(400);
        List<PageText> pages = List.of(new PageText(1, PAGE));
        ChunkResult oldResult = oldChunker.chunk("doc", "heading-messy-manual.pdf", pages);
        ChunkResult newResult = newChunker.chunk("doc", "heading-messy-manual.pdf", pages);

        int oldHits = 0;
        int newHits = 0;
        ObjectMapper mapper = new ObjectMapper();
        ArrayNode rows = mapper.createArrayNode();
        for (Item item : ITEMS) {
            boolean oldHit = sectionHit(oldResult, item);
            boolean newHit = sectionHit(newResult, item);
            if (oldHit) {
                oldHits++;
            }
            if (newHit) {
                newHits++;
            }
            ObjectNode row = rows.addObject();
            row.put("id", item.id());
            row.put("evidence", item.evidence());
            row.put("expectSection", item.section());
            row.put("oldHit", oldHit);
            row.put("newHit", newHit);
            row.put("oldSection", sectionOf(oldResult, item.evidence()));
            row.put("newSection", sectionOf(newResult, item.evidence()));
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("oldHits", oldHits);
        result.put("newHits", newHits);
        result.put("total", ITEMS.size());
        result.set("questions", rows);
        ResultMeta.stamp(result, "dev");
        Path output = resultsPath();
        Files.createDirectories(output.getParent());
        Files.writeString(output, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));

        assertThat(ITEMS).hasSizeGreaterThanOrEqualTo(8);
        assertThat(newHits).isGreaterThan(oldHits);
        assertThat(newHits).isEqualTo(ITEMS.size());
        assertThat(oldResult.chunks()).allMatch(chunk -> chunk.section() == null);
    }

    private boolean sectionHit(ChunkResult result, Item item) {
        return item.section().equals(sectionOf(result, item.evidence()));
    }

    private String sectionOf(ChunkResult result, String evidence) {
        for (TextChunk chunk : result.chunks()) {
            if (chunk.content().contains(evidence)) {
                return chunk.section();
            }
        }
        return null;
    }

    private Path resultsPath() {
        Path root = Path.of("tests", "section", "e2-chunk-results.json");
        if (Files.exists(root.getParent()) || Path.of("tests").toFile().isDirectory()) {
            return root;
        }
        return Path.of("..", "tests", "section", "e2-chunk-results.json");
    }

    private record Item(String id, String evidence, String section) {
    }
}
