package com.paperflow.paper.model;

public record PaperCsvRow(String paperId, String sourceId, Integer year, String title, String authors,
                          String doi, PaperStatus status) {}
