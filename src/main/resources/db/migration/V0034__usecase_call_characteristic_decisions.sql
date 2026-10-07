ALTER TABLE staging.import_decisions DROP CONSTRAINT IF EXISTS chk_import_decisions_type;

ALTER TABLE staging.import_decisions
    ADD CONSTRAINT chk_import_decisions_type
        CHECK (decision_type IN ('map_existing', 'create_new', 'planned', 'product', 'exists_unspecified',
                                 'develop', 'not_a_call'));

COMMENT ON COLUMN staging.usecase_step_versions.call_status
    IS 'confirmed / architect_specified / planned / exists_unspecified / not_a_call';
