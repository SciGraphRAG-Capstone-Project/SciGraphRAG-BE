package com.scigraphrag.core.modules.paper.service.port;

import java.io.InputStream;

/** Outbound binary storage boundary. Staging/finalization is owned by PAPER-101. */
public interface PaperStoragePort {
    void write(String objectKey, InputStream content, long sizeBytes, String contentType);

    InputStream read(String objectKey);

    void delete(String objectKey);
}
