-- Scan-level artifact notices (pre-adapter): a raw_data_context may exist without a raw_data_ref.
-- Required so pre-adapter notices (e.g. metric_queries.preadapter.scan.duplicate_uid) can be persisted
-- before any artifact raw data is loaded.
ALTER TABLE staging.raw_data_contexts
    ALTER COLUMN raw_data_ref_id DROP NOT NULL;
