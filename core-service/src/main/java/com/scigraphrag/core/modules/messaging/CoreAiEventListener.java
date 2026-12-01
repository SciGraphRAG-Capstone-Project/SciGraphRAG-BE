package com.scigraphrag.core.modules.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.config.messaging.CoreRabbitTopology;
import com.scigraphrag.core.modules.graph.service.GraphBuildResultService;
import com.scigraphrag.core.modules.graph.service.PaperProcessedResultService;
import com.scigraphrag.core.modules.graph.service.PaperProcessingFailedResultService;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "core.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class CoreAiEventListener {
    private final ObjectMapper mapper;
    private final PaperProcessedResultService paperProcessed;
    private final PaperProcessingFailedResultService paperFailed;
    private final GraphBuildResultService graphResult;

    @RabbitListener(queues = CoreRabbitTopology.CORE_EVENT_QUEUE)
    public void receive(Message message) {
        byte[] body = message.getBody();
        try {
            JsonNode event = mapper.readTree(body);
            String type = event.required("messageType").asText();
            JsonNode data = event.required("data");
            if ("PAPER_PROCESSED".equals(type)) {
                paperProcessed.accept(body);
            } else if ("GRAPH_BUILD_STARTED".equals(type)) {
                graphResult.started(body);
            } else if ("GRAPH_BUILT".equals(type)) {
                graphResult.accept(body);
            } else if ("OPERATION_FAILED".equals(type) && data.has("processingRunId")) {
                paperFailed.accept(body);
            } else if ("OPERATION_FAILED".equals(type) && data.has("buildId")) {
                graphResult.accept(body);
            } else {
                throw new AmqpRejectAndDontRequeueException("Unsupported AI event contract");
            }
        } catch (IOException | IllegalArgumentException failure) {
            throw new AmqpRejectAndDontRequeueException("Malformed AI event contract", failure);
        }
    }
}
