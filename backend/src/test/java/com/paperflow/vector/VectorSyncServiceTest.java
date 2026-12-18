package com.paperflow.vector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobKind;
import com.paperflow.job.JobStore;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.vector.VectorIndex.LegacyChunk;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;
import com.paperflow.vector.model.VectorRows.SearchPaper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class VectorSyncServiceTest {
    private static final int CAP = 16384;

    @Test
    void bothBatchSizesBisectTheCapSplitSinglePaperAndResolveOwnershipAcrossThePage() {
        var baseline = reconcile(200);
        var smaller = reconcile(80);
        assertThat(baseline).containsEntry("scanned", 205).containsEntry("claimed", 1)
                .containsEntry("incomplete", 1).containsEntry("conflicting", 2).containsEntry("missing", 201);
        assertThat(smaller).containsExactlyInAnyOrderEntriesOf(baseline);
    }

    private Map<String, Object> reconcile(int batch) {
        var store = mock(VectorStore.class);
        var index = mock(VectorIndex.class);
        var jobs = mock(JobStore.class);
        var settings = mock(ServiceSettingsService.class, RETURNS_DEEP_STUBS);
        var transaction = mock(TransactionTemplate.class);
        var next = new JobItem(UUID.randomUUID(), JobKind.VECTOR_SYNC, 1, "fixture", "__SYNC__:fixture",
                null, null, "{}", "RUNNING", null, "{}");
        when(settings.current().vector().enabled()).thenReturn(true);
        when(jobs.claimActive(next.jobId(), next.sequence())).thenReturn(true);
        when(jobs.checkpoint(eq(next.jobId()), eq(next.sequence()), anyString())).thenReturn(1);
        doAnswer(call -> {
            Consumer<TransactionStatus> callback = call.getArgument(0);
            callback.accept(mock(TransactionStatus.class));
            return null;
        }).when(transaction).executeWithoutResult(any());
        papers(store);
        scans(index);
        var options = new VectorOptions("fixture", 64, 64, 4, 500, 2, 4, 2200, 300, Duration.ofSeconds(2), batch, 1048576);
        try (var sync = new VectorSyncService(store, jobs, new JobJson(new ObjectMapper()), index, options, transaction, settings)) {
            var result = new java.util.HashMap<>(sync.run(next));
            result.remove("elapsedMs");
            verify(index).byPrefix(List.of("big:v3:0"), CAP, null);
            verify(index, atLeastOnce()).byWork(argThat(keys -> keys.size() == batch), eq(CAP));
            var order = inOrder(store, jobs);
            order.verify(store).claimLegacy(eq("fixture"), argThat(rows -> rows.length == 1 && rows[0].contains("\"chunkCount\":16384")));
            order.verify(jobs).checkpoint(eq(next.jobId()), eq(next.sequence()), anyString());
            order.verify(store).syncCandidates(eq("third"), anyInt());
            return result;
        }
    }

    private static void papers(VectorStore store) {
        var candidates = new java.util.ArrayList<>(List.of(paper("big", null), paper("first", "shared"), paper("gap", null)));
        IntStream.range(0, 201).forEach(i -> candidates.add(paper("missing-" + i, null)));
        candidates.add(paper("third", "shared"));
        when(store.syncCandidates(isNull(), anyInt())).thenReturn(candidates);
        when(store.syncCandidates(eq("third"), anyInt())).thenReturn(List.of());
        when(store.keyOwners(any())).thenReturn(List.of(owner("big", null), owner("gap", null),
                owner("first", "shared"), owner("third", "shared")));
        when(store.claimLegacy(eq("fixture"), any())).thenReturn(1);
    }

    private static void scans(VectorIndex index) {
        List<LegacyChunk> full = IntStream.range(0, CAP).mapToObj(i -> row("big", i)).toList();
        when(index.hasWorkIndex()).thenReturn(true);
        when(index.byWork(anyList(), eq(CAP))).thenAnswer(call -> {
            List<String> keys = call.getArgument(0);
            if (keys.contains("big")) return full;
            var found = new java.util.ArrayList<LegacyChunk>();
            if (keys.contains("gap")) found.addAll(List.of(row("gap", 0), row("gap", 2)));
            if (keys.contains("shared")) found.add(row("shared", 0));
            return found;
        });
        when(index.byPrefix(anyList(), eq(CAP), isNull())).thenAnswer(call -> {
            List<String> prefixes = call.getArgument(0);
            String prefix = prefixes.get(0);
            return full.stream().filter(row -> row.id().startsWith(prefix)).toList();
        });
    }

    private static LegacyChunk row(String key, int i) {
        return new LegacyChunk(key + ":v3:" + String.format(java.util.Locale.ROOT, "%06d", i), key, "S1", 2024);
    }

    private static PaperSnapshot paper(String id, String matched) {
        return new PaperSnapshot(id, matched != null, "S1", 2024, "", 0, null, true, matched, 1, "hash", 0,
                null, null, null, 0, null, null, null, null, null);
    }

    private static SearchPaper owner(String id, String matched) {
        return new SearchPaper(id, matched, "", "", 0, null, null, null, 0);
    }
}
