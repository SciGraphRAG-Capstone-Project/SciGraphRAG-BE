package com.scigraphrag.core.modules.paper.service;

@FunctionalInterface
public interface PaperIngestionCheckpoint {
    enum Stage {
        BEFORE_FETCH,
        BEFORE_STAGING,
        BEFORE_VALIDATION,
        BEFORE_FINALIZATION
    }

    void check(Stage stage);

    default void recordObjectIntent(String staging, String finalKey, String sha256, long size) {}

    PaperIngestionCheckpoint NONE = stage -> {};
}
