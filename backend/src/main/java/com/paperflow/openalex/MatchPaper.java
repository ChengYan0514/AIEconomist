package com.paperflow.openalex;

public record MatchPaper(String paperId, String sourceId, String sourceName, Integer year, String title, String authors,
                  String doi, long version, boolean archived, String matchedWorkId) {}
