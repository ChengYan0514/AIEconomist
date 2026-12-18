package com.paperflow.vector;

import com.paperflow.vector.model.VectorRows.BlockRow;

import java.util.Iterator;
import java.util.NoSuchElementException;

final class OrderedBlocks {
    private final Iterator<BlockRow> rows;
    private BlockRow row;

    OrderedBlocks(Iterator<BlockRow> rows) {
        this.rows = rows;
        advance();
    }

    String paperId() { return row == null ? null : row.paperId(); }

    Iterator<TextChunker.Block> forPaper(String paper) {
        return new Iterator<>() {
            @Override public boolean hasNext() { return paper.equals(paperId()); }
            @Override public TextChunker.Block next() {
                if (!hasNext()) throw new NoSuchElementException();
                var block = new TextChunker.Block(row.sequence(), row.type(), row.text());
                advance();
                return block;
            }
        };
    }

    private void advance() { row = rows.hasNext() ? rows.next() : null; }
}
