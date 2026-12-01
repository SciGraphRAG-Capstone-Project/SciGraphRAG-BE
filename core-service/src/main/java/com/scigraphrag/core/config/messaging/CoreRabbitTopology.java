package com.scigraphrag.core.config.messaging;

public final class CoreRabbitTopology {
    public static final String TASK_EXCHANGE = "ai.tasks.exchange";
    public static final String EVENT_EXCHANGE = "ai.events.exchange";
    public static final String DEAD_LETTER_EXCHANGE = "platform.dlx";
    public static final String PROCESS_PAPER_KEY = "ai.task.process-paper";
    public static final String BUILD_GRAPH_KEY = "ai.task.build-graph";
    public static final String PAPER_PROCESSED_KEY = "ai.event.paper-processed";
    public static final String GRAPH_BUILT_KEY = "ai.event.graph-built";
    public static final String GRAPH_BUILD_STARTED_KEY = "ai.event.graph-build-started";
    public static final String OPERATION_FAILED_KEY = "ai.event.operation-failed";
    public static final String CORE_EVENT_QUEUE = "core.ai.events";
    public static final String CORE_EVENT_DLQ = "core.ai.events.dlq";
    public static final String PROCESS_PAPER_QUEUE = "ai.worker.process-paper";
    public static final String PROCESS_PAPER_DLQ = "ai.worker.process-paper.dlq";
    public static final String BUILD_GRAPH_QUEUE = "ai.worker.build-graph";
    public static final String BUILD_GRAPH_DLQ = "ai.worker.build-graph.dlq";

    private CoreRabbitTopology() {}
}
