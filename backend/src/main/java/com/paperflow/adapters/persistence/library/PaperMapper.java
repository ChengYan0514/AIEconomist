package com.paperflow.adapters.persistence.library;

import com.paperflow.paper.manage.PaperStore;
import com.paperflow.library.PaperDetail;
import com.paperflow.library.PaperQueryStore.StatusCount;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.library.PaperFilter;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.cursor.Cursor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.function.Consumer;

public interface PaperMapper extends PaperStore {
    PaperDetail getWithClaims(@Param("schema") String schema, @Param("id") String id,
                        @Param("claims") CausalClaimSnapshot claims);

    List<StatusCount> activeStatusCounts();

    List<PaperDetail> listWithClaims(@Param("schema") String schema, @Param("filter") PaperFilter filter,
                               @Param("offset") long offset, @Param("size") int size,
                               @Param("claims") CausalClaimSnapshot claims);

    Cursor<PaperCsvRow> selectExportWithClaims(@Param("schema") String schema, @Param("filter") PaperFilter filter,
                                         @Param("claims") CausalClaimSnapshot claims);

    long countWithClaims(@Param("filter") PaperFilter filter, @Param("claims") CausalClaimSnapshot claims);

    default long exportWithClaims(String schema, PaperFilter filter, CausalClaimSnapshot claims,
                                  Consumer<PaperCsvRow> output) {
        try (var cursor = selectExportWithClaims(schema, filter, claims)) {
            long rows = 0;
            for (PaperCsvRow paper : cursor) {
                output.accept(paper);
                rows++;
            }
            return rows;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
