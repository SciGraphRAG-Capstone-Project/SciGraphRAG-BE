package com.scigraphrag.core.integration.ai.config;

public final class AiApiClientException extends RuntimeException {
    private final int status;
    private final String errorCode;

    public AiApiClientException(int status, String operation) {
        this(status, operation, null);
    }

    public AiApiClientException(int status, String operation, String errorCode) {
        super("AI API rejected " + operation + " with status " + status);
        this.status = status;
        this.errorCode = errorCode;
    }

    public int status() {
        return status;
    }

    public String errorCode() {
        return errorCode;
    }
}
