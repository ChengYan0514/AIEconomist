package com.paperflow.paper.manage;

import com.paperflow.paper.model.PaperStatus;

import java.util.UUID;

public record PaperJobTarget(String paperId, String title, long revision, long version, boolean archived,
                             String originalType, String matchedWorkId, UUID latestParseId, PaperStatus status) {}
