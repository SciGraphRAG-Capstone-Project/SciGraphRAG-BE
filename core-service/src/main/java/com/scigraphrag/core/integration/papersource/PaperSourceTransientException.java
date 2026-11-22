package com.scigraphrag.core.integration.papersource;

public class PaperSourceTransientException extends RuntimeException {
    public PaperSourceTransientException(String message) {
        super(message);
    }

    public PaperSourceTransientException(String message, Throwable cause) {
        super(message, cause);
    }
}
