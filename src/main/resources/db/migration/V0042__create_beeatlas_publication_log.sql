CREATE TABLE staging.beeatlas_publication_log (
    id                 bigserial PRIMARY KEY,
    pipeline_run_id    bigint NOT NULL,
    artifact_type      text NOT NULL,
    artifact_uid       text NOT NULL,
    source_branch      varchar(64),
    target_branch      varchar(64) NOT NULL,
    created_by_user_id integer,
    published_at       timestamp NOT NULL,
    raw_data_ref_id    bigint NOT NULL,
    CONSTRAINT fk_beeatlas_publication_log_run
        FOREIGN KEY (pipeline_run_id) REFERENCES staging.pipeline_runs(id),
    CONSTRAINT fk_beeatlas_publication_log_raw
        FOREIGN KEY (raw_data_ref_id) REFERENCES staging.raw_data_refs(id)
);

CREATE INDEX idx_beeatlas_publication_log_history
    ON staging.beeatlas_publication_log (artifact_type, artifact_uid, published_at);

CREATE INDEX idx_beeatlas_publication_log_branch
    ON staging.beeatlas_publication_log (artifact_type, artifact_uid, lower(target_branch), published_at);
