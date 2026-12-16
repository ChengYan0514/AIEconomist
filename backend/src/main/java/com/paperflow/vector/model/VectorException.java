package com.paperflow.vector.model;

public final class VectorException extends RuntimeException {
    private final String code;
    private final boolean transientFailure;
    private final boolean inputFailure;

    public VectorException(String code, String message) {
        this(code, message, false, false);
    }

    public VectorException(String code, String message, boolean transientFailure, boolean inputFailure) {
        super(message);
        this.code = code;
        this.transientFailure = transientFailure;
        this.inputFailure = inputFailure;
    }

    public String code() { return code; }
    public boolean transientFailure() { return transientFailure; }
    public boolean inputFailure() { return inputFailure; }
}
