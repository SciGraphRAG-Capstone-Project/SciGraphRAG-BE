package com.scigraphrag.core.modules.paper.exception;

public final class PaperBatchStaleClaimException extends RuntimeException {
    public PaperBatchStaleClaimException() {
        super("Paper batch item claim expired");
    }
}
