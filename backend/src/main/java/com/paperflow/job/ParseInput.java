package com.paperflow.job;

public record ParseInput(String pipelineVersion, String parserFingerprint, String serviceIdentity) {}
