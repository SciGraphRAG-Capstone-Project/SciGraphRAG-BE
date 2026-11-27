package com.scigraphrag.core.modules.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.config.messaging.CoreRabbitTopology;
import org.junit.jupiter.api.Test;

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
}
