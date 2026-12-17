package com.paperflow.paper.model;

public record StoredOriginal(String name, String path, String type, long size, String sha256) {}
