package com.scigraphrag.core.modules.paper.repository;

import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import java.util.List;
import java.util.UUID;

public interface PaperLibraryRepository {
    long count(UUID projectId, PaperLibraryService.Filter filter);

    List<Object[]> list(UUID projectId, int page, int size, PaperLibraryService.Filter filter);

    Object[] find(UUID projectId, UUID paperId);

    boolean unlink(UUID projectId, UUID paperId);
}
