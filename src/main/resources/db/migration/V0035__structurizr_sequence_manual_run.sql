UPDATE staging.configurations
SET is_active = false
WHERE code = 'structurizr-sequence-default';

INSERT INTO staging.configurations (code, artifact_type, data_type_id, source_system_id, schedule_interval_seconds, is_active)
VALUES (
    'structurizr-sequence-manual',
    'structurizr-sequence',
    (SELECT id FROM staging.data_types WHERE code = 'structurizr-sequence'),
    (SELECT id FROM staging.source_systems WHERE code = 'beeatlas-ui'),
    NULL,
    true
)
ON CONFLICT (code) DO NOTHING;
