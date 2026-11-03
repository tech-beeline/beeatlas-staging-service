-- ============================================================
-- V0039: One active scan per configuration — cancelled scan is not active
-- V0011 excluded only completed and failed. A cancelled scan kept its slot in the index forever:
-- every next INSERT of a scan for this configuration failed with a unique violation and the
-- configuration silently stopped being scanned. The set of indexed rows only shrinks, so
-- recreating the index cannot fail on existing data.
-- ============================================================

DROP INDEX IF EXISTS staging.idx_pipeline_runs_one_active_scan_per_config;

CREATE UNIQUE INDEX idx_pipeline_runs_one_active_scan_per_config
    ON staging.pipeline_runs (configuration_id)
    WHERE artifact_uid IS NULL AND status NOT IN ('completed', 'failed', 'cancelled');
