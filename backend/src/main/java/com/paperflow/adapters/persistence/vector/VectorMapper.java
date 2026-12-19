package com.paperflow.adapters.persistence.vector;

import com.paperflow.vector.VectorStore;
import com.paperflow.vector.model.VectorRows.BlockRow;
import org.apache.ibatis.cursor.Cursor;

import java.io.IOException;
import java.io.UncheckedIOException;

public interface VectorMapper extends VectorStore {
    Cursor<BlockRow> streamBlocks(String[] rows);

    @Override default BlockReader blocks(String[] rows) {
        var cursor = streamBlocks(rows);
        var iterator = cursor.iterator();
        return new BlockReader() {
            @Override public boolean hasNext() { return iterator.hasNext(); }
            @Override public BlockRow next() { return iterator.next(); }
            @Override public void close() {
                try {
                    cursor.close();
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            }
        };
    }
}
