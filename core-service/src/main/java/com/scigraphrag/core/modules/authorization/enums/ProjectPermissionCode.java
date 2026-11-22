package com.scigraphrag.core.modules.authorization.enums;

public enum ProjectPermissionCode {
    PROJECT_VIEW,
    PROJECT_METADATA_EDIT,
    PROJECT_LIFECYCLE_MANAGE,
    MEMBER_MANAGE,
    OWNERSHIP_TRANSFER,
    PAPER_SEARCH,
    PAPER_INGEST,
    PAPER_REPROCESS,
    PAPER_INGEST_CANCEL,
    PAPER_UNLINK,
    PAPER_CONTENT_VIEW,
    PAPER_CONTENT_DOWNLOAD,
    GRAPH_BUILD_INITIATE,
    GRAPH_VIEW,
    GRAPH_EVIDENCE_VIEW,
    GRAPH_QA,
    GRAPH_HIDDEN_PATH_DISCOVER,
    GRAPH_REVIEW,
    GRAPH_CURATE,
    FINDING_VIEW,
    FINDING_MANAGE;

    public String code() {
        return name();
    }
}
