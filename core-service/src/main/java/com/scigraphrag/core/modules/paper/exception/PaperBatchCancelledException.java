package com.scigraphrag.core.modules.paper.exception;

public final class PaperBatchCancelledException extends RuntimeException {
    public PaperBatchCancelledException() {
        super("Paper batch item cancelled");
    }
}
