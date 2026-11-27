package com.scigraphrag.core.integration.ai.config;

public final class AiApiClientException extends RuntimeException {
    private final int status;

    public AiApiClientException(int status, String operation) {
        super("AI API rejected " + operation + " with status " + status);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
