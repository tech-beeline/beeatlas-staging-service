CREATE UNIQUE INDEX IF NOT EXISTS idx_pipeline_runs_one_active_per_artifact
    ON staging.pipeline_runs (artifact_uid, artifact_type)
    WHERE artifact_uid IS NOT NULL
      AND status NOT IN ('completed', 'failed', 'cancelled', 'completed_without_publish');
