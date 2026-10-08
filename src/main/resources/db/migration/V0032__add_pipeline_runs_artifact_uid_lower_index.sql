CREATE INDEX IF NOT EXISTS idx_pipeline_runs_artifact_uid_lower
    ON staging.pipeline_runs (lower(artifact_uid));
