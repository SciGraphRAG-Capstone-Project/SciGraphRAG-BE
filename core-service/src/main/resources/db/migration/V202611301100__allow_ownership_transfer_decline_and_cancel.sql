ALTER TABLE project_ownership_transfers
    DROP CONSTRAINT ck_project_ownership_transfer_terminal_time;

ALTER TABLE project_ownership_transfers
    DROP CONSTRAINT project_ownership_transfers_status_check;

ALTER TABLE project_ownership_transfers
    ADD CONSTRAINT project_ownership_transfers_status_check
        CHECK (status IN ('PENDING_ACCEPTANCE', 'ACCEPTED', 'DECLINED', 'CANCELLED')),
    ADD CONSTRAINT ck_project_ownership_transfer_terminal_time
        CHECK (
            (status = 'ACCEPTED' AND accepted_at IS NOT NULL)
            OR (status IN ('PENDING_ACCEPTANCE', 'DECLINED', 'CANCELLED') AND accepted_at IS NULL)
        );
