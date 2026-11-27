package com.scigraphrag.core.modules.messaging;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.graph.service.GraphBuildResultService;
import com.scigraphrag.core.modules.graph.service.PaperProcessedResultService;
import com.scigraphrag.core.modules.graph.service.PaperProcessingFailedResultService;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

class CoreAiEventListenerTest {
    private final PaperProcessedResultService paperProcessed =
            org.mockito.Mockito.mock(PaperProcessedResultService.class);
    private final PaperProcessingFailedResultService paperFailed =
            org.mockito.Mockito.mock(PaperProcessingFailedResultService.class);
    private final GraphBuildResultService graph =
            org.mockito.Mockito.mock(GraphBuildResultService.class);
    private final CoreAiEventListener listener =
            new CoreAiEventListener(new ObjectMapper(), paperProcessed, paperFailed, graph);

    @Test
    void dispatchesEveryApprovedOutcomeContract() {
        byte[] processed = event("PAPER_PROCESSED", "processingRunId");
        byte[] failed = event("OPERATION_FAILED", "processingRunId");
        byte[] built = event("GRAPH_BUILT", "buildId");
        byte[] buildFailed = event("OPERATION_FAILED", "buildId");

        listener.receive(message(processed));
        listener.receive(message(failed));
        listener.receive(message(built));
        listener.receive(message(buildFailed));

        verify(paperProcessed).accept(processed);
        verify(paperFailed).accept(failed);
        verify(graph).accept(built);
        verify(graph).accept(buildFailed);
    }

    @Test
    void rejectsUnknownContractWithoutBusinessEffect() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> listener.receive(message(event("UNKNOWN", "other"))))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verify(paperProcessed, never()).accept(org.mockito.ArgumentMatchers.any());
        verify(paperFailed, never()).accept(org.mockito.ArgumentMatchers.any());
        verify(graph, never()).accept(org.mockito.ArgumentMatchers.any());
    }

    private static byte[] event(String type, String lineageField) {
        return ("{\"messageType\":\"" + type + "\",\"data\":{\"" + lineageField + "\":\"id\"}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static Message message(byte[] body) {
        return new Message(body, new MessageProperties());
    }
}
