package com.scigraphrag.core.modules.paper.service;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class PaperBatchWorkerTest {
    @Test
    void rotatesProjectBatchPriorityAcrossPolls() {
        var papers = mock(PaperJpaRepository.class);
        var transactions = mock(TransactionTemplate.class);
        var ids =
                List.of(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID());
        when(papers.activeBatchIds()).thenReturn(ids);
        when(transactions.execute(org.mockito.ArgumentMatchers.<TransactionCallback<Object>>any()))
                .thenAnswer(
                        invocation ->
                                ((TransactionCallback<?>) invocation.getArgument(0))
                                        .doInTransaction(mock(TransactionStatus.class)));
        var worker =
                new PaperBatchWorker(
                        papers,
                        mock(PaperIngestionService.class),
                        transactions,
                        mock(PaperStoragePort.class));
        try {
            worker.dispatch();
            worker.dispatch();
            var order = inOrder(papers);
            order.verify(papers).activeBatchIds();
            for (var id : ids) order.verify(papers).lockActiveBatch(id);
            order.verify(papers).activeBatchIds();
            for (int i = 1; i < ids.size(); i++) order.verify(papers).lockActiveBatch(ids.get(i));
            order.verify(papers).lockActiveBatch(ids.getFirst());
        } finally {
            worker.stop();
        }
    }
}
