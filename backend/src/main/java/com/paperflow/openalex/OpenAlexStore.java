package com.paperflow.openalex;

import java.util.List;
import java.util.function.Consumer;

public interface OpenAlexStore {
    List<Source> sources(String schema, String q);
    void readSnapshot(String schema, String sourceId, Integer yearFrom, Integer yearTo, Consumer<Work> output);
    String boundSnapshotRead(int timeoutMillis);
    List<WorkAuthor> snapshotWorkAuthors(String schema, List<String> workIds);
    List<WorkTopic> snapshotWorkTopics(String schema, List<String> workIds);
    boolean lockSource(String sourceId);
    int saveWorks(List<Work> works);
    int saveWorkSources(String sourceId, List<String> workIds);
    int saveAuthors(List<WorkAuthor> authors);
    int saveTopics(List<WorkTopic> topics);
    int advanceTopicRevision();
    List<MatchPaper> matchPapers(String schema, String[] ids);
    List<Candidate> byDois(List<DoiKey> keys);
    void readTitles(List<SourceYear> keys, Consumer<Candidate> output);
    List<Authors> candidateAuthors(String[] ids);
    int bind(String paperId, String workId);

    record DoiKey(String sourceId, String doi) {}
    record SourceYear(String sourceId, int year) {}
    record Candidate(String sourceId, String doiKey, String workId, Integer year, String title, String doi) {}
    record Authors(String workId, String names) {}
}
