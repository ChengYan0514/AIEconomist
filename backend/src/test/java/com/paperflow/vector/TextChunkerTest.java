package com.paperflow.vector;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.paperflow.vector.TextChunker.Block;
import static org.assertj.core.api.Assertions.assertThat;

class TextChunkerTest {
    @Test
    void chunksPublishedSectionsAndStopsAtNumberedReferences() {
        var result = new TextChunker(2200, 300).chunk(List.of(
                new Block(1, "title", "Abstract"), new Block(2, "text", " A   result. "),
                new Block(3, "table", "files/figure-with-a-long-name.png"),
                new Block(4, "heading", "Methods"), new Block(5, "text", "Another result."),
                new Block(6, "section_title", "2.1. References"), new Block(7, "paragraph", "Excluded")));
        assertThat(result.chunks()).containsExactly(
                new TextChunker.Chunk("abstract", "A result.", 2, 2),
                new TextChunker.Chunk("Methods", "Another result.", 5, 5));
        assertThat(result.contentHash()).matches("[0-9a-f]{32}");
    }

    @Test
    void splitsUnicodeByCodePointAndMergesShortTailsWithoutDuplicatingOverlap() {
        var chunker = new TextChunker(2200, 300);
        String body = "𠀀".repeat(4010);
        var result = chunker.chunk(List.of(new Block(8, "paragraph", body)));
        var chunks = result.chunks();
        assertThat(chunks).hasSize(2).allSatisfy(chunk -> {
            assertThat(chunk.text().codePointCount(0, chunk.text().length())).isLessThanOrEqualTo(2600);
            assertThat(chunk.text().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(60000);
            assertThat(chunk.startBlockSeq()).isEqualTo(8);
        });
        assertThat(chunks.get(1).text()).isEqualTo("𠀀".repeat(2110));
        assertThat(result.contentHash()).isEqualTo(chunker.chunk(List.of(new Block(8, "paragraph", body))).contentHash());
        assertThat(result.contentHash()).isNotEqualTo(chunker.chunk(List.of(new Block(9, "paragraph", body))).contentHash());
    }
}
