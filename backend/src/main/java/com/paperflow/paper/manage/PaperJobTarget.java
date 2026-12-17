package com.paperflow.paper.manage;

public record PaperJobTarget(String paperId, String title, long revision, long version, boolean archived,
                             String originalType, String matchedWorkId) {}
