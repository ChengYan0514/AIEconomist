package com.paperflow.paper.manage;

import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.paper.model.StoredOriginal;

import java.util.List;

public interface PaperStore {
    Paper get(String schema, String id);
    List<IdentityRow> atSourceYear(String sourceId, int year);
    List<PaperJobTarget> jobTargets(String[] ids, String sourceId, Integer yearFrom, Integer yearTo, int limit, String kind);
    List<BatchIdentity> identities(List<SourceYear> ranges, String[] ids);
    boolean sourceExists(String schema, String sourceId);
    int add(String id, PaperMetadata data, StoredOriginal file);
    Paper lock(String schema, String id);
    int edit(String id, PaperMetadata data);
    int archive(String id, boolean archived);
    int replace(String id, StoredOriginal file);

    record SourceYear(String sourceId, int year) {}
    record BatchIdentity(String paperId, String sourceId, Integer year, String title, String authors) {}

    record IdentityRow(String paperId, String title, String authors) {}
}
