package com.scigraphrag.core.modules.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.scigraphrag.core.config.messaging.CoreRabbitTopology;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

class CoreOutboxPublisherTest {
    @Test
    void routesVersionedCommandsToTheirOwnedKeys() {
        assertThat(CoreOutboxPublisher.routingKey("PROCESS_PAPER"))
                .isEqualTo(CoreRabbitTopology.PROCESS_PAPER_KEY);
        assertThat(CoreOutboxPublisher.routingKey("REPROCESS_PAPER"))
                .isEqualTo(CoreRabbitTopology.PROCESS_PAPER_KEY);
        assertThat(CoreOutboxPublisher.routingKey("BUILD_GRAPH"))
                .isEqualTo(CoreRabbitTopology.BUILD_GRAPH_KEY);
        assertThat(CoreOutboxPublisher.routingKey("REBUILD_GRAPH"))
                .isEqualTo(CoreRabbitTopology.BUILD_GRAPH_KEY);
        assertThatThrownBy(() -> CoreOutboxPublisher.routingKey("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publishedPaperCommandMovesRunAndOccurrenceToProcessing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID eventId = UUID.randomUUID();
        CoreOutboxPublisher publisher = new CoreOutboxPublisher(jdbc, mock(RabbitTemplate.class));

        publisher.markPublished(
                new CoreOutboxPublisher.OutboxMessage(eventId, "PROCESS_PAPER", "{}"));

        verify(jdbc, times(3)).update(anyString(), eq(eventId));
    }
}
