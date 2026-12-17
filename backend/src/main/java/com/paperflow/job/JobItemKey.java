package com.paperflow.job;

import java.util.UUID;

public record JobItemKey(UUID jobId, int sequence) {}
