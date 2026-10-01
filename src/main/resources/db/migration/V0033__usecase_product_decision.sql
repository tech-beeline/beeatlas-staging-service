ALTER TABLE staging.import_decisions DROP CONSTRAINT IF EXISTS chk_import_decisions_type;

ALTER TABLE staging.import_decisions
    ADD CONSTRAINT chk_import_decisions_type
        CHECK (decision_type IN ('map_existing', 'create_new', 'planned', 'product'));
