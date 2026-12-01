package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

class GraphActivationServiceTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final GraphActivationService service = new GraphActivationService(em);
    private final UUID projectId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID jobId = UUID.randomUUID();
    private final String hash = "a".repeat(64);

    @BeforeEach
    void prepare() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(projectId);
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"VALIDATING", hash, jobId}));
        when(query.executeUpdate()).thenReturn(1);
    }

    @Test
    void activationStartsANewTransactionAfterValidationCommits() throws Exception {
        Transactional boundary =
                GraphActivationService.class
                        .getMethod(
                                "applyResult",
                                UUID.class,
                                UUID.class,
                                UUID.class,
                                String.class,
                                GraphActivationService.GateResult.class)
                        .getAnnotation(Transactional.class);
        assertThat(boundary).isNotNull();
        assertThat(boundary.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void failedGateDoesNotDeactivateServingBuild() {
        assertThat(
                        service.applyResult(
                                projectId,
                                buildId,
                                jobId,
                                hash,
                                new GraphActivationService.GateResult(true, false, true, true)))
                .isFalse();
        verify(em, never())
                .createNativeQuery(
                        "UPDATE graph_builds SET active = false WHERE project_id = :projectId AND active");
    }

    @Test
    void allGatesPermitAtomicSwap() {
        assertThat(
                        service.applyResult(
                                projectId,
                                buildId,
                                jobId,
                                hash,
                                new GraphActivationService.GateResult(true, true, true, true)))
                .isTrue();
        verify(em)
                .createNativeQuery(
                        "UPDATE graph_builds SET active = false WHERE project_id = :projectId AND active");
    }

    @Test
    void mismatchedManifestFailsBeforeMutation() {
        assertThatThrownBy(
                        () ->
                                service.applyResult(
                                        projectId,
                                        buildId,
                                        jobId,
                                        "b".repeat(64),
                                        new GraphActivationService.GateResult(
                                                true, true, true, true)))
                .isInstanceOf(ApiException.class);
        verify(query, never()).executeUpdate();
    }
}
