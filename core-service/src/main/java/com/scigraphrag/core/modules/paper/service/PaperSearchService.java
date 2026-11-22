package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchCandidate;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchQuery;
import java.util.List;
import java.util.UUID;

public interface PaperSearchService {
    List<PaperSearchCandidate> search(UUID actorUserId, UUID projectId, PaperSearchQuery query);
}
