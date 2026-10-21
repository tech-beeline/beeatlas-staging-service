INSERT INTO staging.data_types (code, description)
VALUES ('structurizr-architecture',
        'Выгрузка контейнеров, интерфейсов, методов, технических возможностей и технологий из workspace.json Structurizr')
ON CONFLICT (code) DO NOTHING;

INSERT INTO staging.configurations (code, artifact_type, data_type_id, source_system_id, schedule_interval_seconds, is_active)
VALUES (
    'structurizr-architecture-manual',
    'structurizr-architecture',
    (SELECT id FROM staging.data_types WHERE code = 'structurizr-architecture'),
    (SELECT id FROM staging.source_systems WHERE code = 'beeatlas-ui'),
    NULL,
    true
)
ON CONFLICT (code) DO NOTHING;
