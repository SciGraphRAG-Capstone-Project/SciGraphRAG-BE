WITH ranked_published AS (
    SELECT
        id,
        row_number() OVER (
            PARTITION BY research_domain_id
            ORDER BY published_at DESC NULLS LAST, updated_at DESC, created_at DESC, id DESC
        ) AS publish_rank
    FROM domain_ontology_releases
    WHERE status = 'PUBLISHED'
)
UPDATE domain_ontology_releases AS release
SET
    status = 'INACTIVE',
    updated_at = CURRENT_TIMESTAMP,
    lock_version = lock_version + 1
FROM ranked_published AS ranked
WHERE release.id = ranked.id
  AND ranked.publish_rank > 1;

CREATE UNIQUE INDEX uq_domain_ontology_single_published
    ON domain_ontology_releases (research_domain_id)
    WHERE status = 'PUBLISHED';
