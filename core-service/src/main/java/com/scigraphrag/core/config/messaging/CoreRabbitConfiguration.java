package com.scigraphrag.core.config.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "core.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class CoreRabbitConfiguration {
    @Bean
    DirectExchange aiTaskExchange() {
        return new DirectExchange(CoreRabbitTopology.TASK_EXCHANGE, true, false);
    }

    @Bean
    DirectExchange aiEventExchange() {
        return new DirectExchange(CoreRabbitTopology.EVENT_EXCHANGE, true, false);
    }

    @Bean
    DirectExchange platformDeadLetterExchange() {
        return new DirectExchange(CoreRabbitTopology.DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    Queue coreAiEventQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.CORE_EVENT_QUEUE)
                .deadLetterExchange(CoreRabbitTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(CoreRabbitTopology.CORE_EVENT_QUEUE)
                .build();
    }

    @Bean
    Queue processPaperQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.PROCESS_PAPER_QUEUE)
                .deadLetterExchange(CoreRabbitTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(CoreRabbitTopology.PROCESS_PAPER_KEY)
                .build();
    }

    @Bean
    Queue processPaperDeadLetterQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.PROCESS_PAPER_DLQ).build();
    }

    @Bean
    Queue buildGraphQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.BUILD_GRAPH_QUEUE)
                .deadLetterExchange(CoreRabbitTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(CoreRabbitTopology.BUILD_GRAPH_KEY)
                .build();
    }

    @Bean
    Queue buildGraphDeadLetterQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.BUILD_GRAPH_DLQ).build();
    }

    @Bean
    Queue coreAiEventDeadLetterQueue() {
        return QueueBuilder.durable(CoreRabbitTopology.CORE_EVENT_DLQ).build();
    }

    @Bean
    Binding paperProcessedBinding(Queue coreAiEventQueue, DirectExchange aiEventExchange) {
        return BindingBuilder.bind(coreAiEventQueue)
                .to(aiEventExchange)
                .with(CoreRabbitTopology.PAPER_PROCESSED_KEY);
    }

    @Bean
    Binding processPaperBinding(Queue processPaperQueue, DirectExchange aiTaskExchange) {
        return BindingBuilder.bind(processPaperQueue)
                .to(aiTaskExchange)
                .with(CoreRabbitTopology.PROCESS_PAPER_KEY);
    }

    @Bean
    Binding processPaperDeadLetterBinding(
            Queue processPaperDeadLetterQueue, DirectExchange platformDeadLetterExchange) {
        return BindingBuilder.bind(processPaperDeadLetterQueue)
                .to(platformDeadLetterExchange)
                .with(CoreRabbitTopology.PROCESS_PAPER_KEY);
    }

    @Bean
    Binding buildGraphBinding(Queue buildGraphQueue, DirectExchange aiTaskExchange) {
        return BindingBuilder.bind(buildGraphQueue)
                .to(aiTaskExchange)
                .with(CoreRabbitTopology.BUILD_GRAPH_KEY);
    }

    @Bean
    Binding buildGraphDeadLetterBinding(
            Queue buildGraphDeadLetterQueue, DirectExchange platformDeadLetterExchange) {
        return BindingBuilder.bind(buildGraphDeadLetterQueue)
                .to(platformDeadLetterExchange)
                .with(CoreRabbitTopology.BUILD_GRAPH_KEY);
    }

    @Bean
    Binding graphBuiltBinding(Queue coreAiEventQueue, DirectExchange aiEventExchange) {
        return BindingBuilder.bind(coreAiEventQueue)
                .to(aiEventExchange)
                .with(CoreRabbitTopology.GRAPH_BUILT_KEY);
    }

    @Bean
    Binding graphBuildStartedBinding(Queue coreAiEventQueue, DirectExchange aiEventExchange) {
        return BindingBuilder.bind(coreAiEventQueue)
                .to(aiEventExchange)
                .with(CoreRabbitTopology.GRAPH_BUILD_STARTED_KEY);
    }

    @Bean
    Binding operationFailedBinding(Queue coreAiEventQueue, DirectExchange aiEventExchange) {
        return BindingBuilder.bind(coreAiEventQueue)
                .to(aiEventExchange)
                .with(CoreRabbitTopology.OPERATION_FAILED_KEY);
    }

    @Bean
    Binding coreAiEventDeadLetterBinding(
            Queue coreAiEventDeadLetterQueue, DirectExchange platformDeadLetterExchange) {
        return BindingBuilder.bind(coreAiEventDeadLetterQueue)
                .to(platformDeadLetterExchange)
                .with(CoreRabbitTopology.CORE_EVENT_QUEUE);
    }
}
