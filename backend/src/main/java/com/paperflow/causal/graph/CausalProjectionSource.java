package com.paperflow.causal.graph;

public interface CausalProjectionSource {
    long revision();
    CausalProjection.Facts capture(Long appliedRevision);
}
