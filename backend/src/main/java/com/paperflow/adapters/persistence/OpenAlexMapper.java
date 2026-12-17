package com.paperflow.adapters.persistence;

import com.paperflow.openalex.OpenAlexStore;
import com.paperflow.openalex.Work;
import org.apache.ibatis.cursor.Cursor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Consumer;

public interface OpenAlexMapper extends OpenAlexStore {
    Cursor<Candidate> byYears(java.util.List<SourceYear> keys);
    Cursor<Work> snapshotWorks(String schema, String sourceId, Integer yearFrom, Integer yearTo);

    @Override
    default void readSnapshot(String schema, String sourceId, Integer yearFrom, Integer yearTo, Consumer<Work> output) {
        consume(snapshotWorks(schema, sourceId, yearFrom, yearTo), output);
    }

    @Override
    default void readTitles(java.util.List<SourceYear> keys, Consumer<Candidate> output) {
        consume(byYears(keys), output);
    }

    private static <T> void consume(Cursor<T> cursor, Consumer<T> output) {
        try (cursor) {
            cursor.forEach(output);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
