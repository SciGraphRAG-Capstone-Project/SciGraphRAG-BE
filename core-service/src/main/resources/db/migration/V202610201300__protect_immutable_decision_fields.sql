CREATE OR REPLACE FUNCTION protect_topic_profile_history()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'immutable record cannot be deleted: %', TG_TABLE_NAME
            USING ERRCODE = '55000';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id
        OR NEW.project_id IS DISTINCT FROM OLD.project_id
        OR NEW.version_number IS DISTINCT FROM OLD.version_number
        OR NEW.research_domain_id IS DISTINCT FROM OLD.research_domain_id
        OR NEW.domain_path_snapshot_json IS DISTINCT FROM OLD.domain_path_snapshot_json
        OR NEW.topic_name IS DISTINCT FROM OLD.topic_name
        OR NEW.scope_description IS DISTINCT FROM OLD.scope_description
        OR NEW.inclusion_criteria IS DISTINCT FROM OLD.inclusion_criteria
        OR NEW.exclusion_criteria IS DISTINCT FROM OLD.exclusion_criteria
        OR NEW.keywords_json IS DISTINCT FROM OLD.keywords_json
        OR NEW.content_hash IS DISTINCT FROM OLD.content_hash
        OR NEW.authored_by_member_id IS DISTINCT FROM OLD.authored_by_member_id
        OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'immutable topic profile content cannot be modified'
            USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_project_topic_profiles_immutable_content
    BEFORE UPDATE OR DELETE ON project_topic_profiles
    FOR EACH ROW EXECUTE FUNCTION protect_topic_profile_history();

CREATE OR REPLACE FUNCTION protect_curation_decision_history()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'immutable record cannot be deleted: %', TG_TABLE_NAME
            USING ERRCODE = '55000';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id
        OR NEW.review_task_id IS DISTINCT FROM OLD.review_task_id
        OR NEW.actor_member_id IS DISTINCT FROM OLD.actor_member_id
        OR NEW.action IS DISTINCT FROM OLD.action
        OR NEW.before_value_json IS DISTINCT FROM OLD.before_value_json
        OR NEW.proposed_value_json IS DISTINCT FROM OLD.proposed_value_json
        OR NEW.reason IS DISTINCT FROM OLD.reason
        OR NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key
        OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'immutable curation decision cannot be modified'
            USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_curation_actions_immutable_decision
    BEFORE UPDATE OR DELETE ON curation_actions
    FOR EACH ROW EXECUTE FUNCTION protect_curation_decision_history();
