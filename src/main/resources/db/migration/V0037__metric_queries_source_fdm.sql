INSERT INTO staging.source_systems (code, name)
VALUES ('fdm-products', 'fdm-products')
    ON CONFLICT (code) DO NOTHING;

UPDATE staging.configurations
SET source_system_id = (SELECT id FROM staging.source_systems WHERE code = 'fdm-products')
WHERE code = 'metric-queries-default';

UPDATE staging.data_types
SET description = 'Grafana dashboard metric queries from fdm-products GET /api/v1/source-metric'
WHERE code = 'metric-queries';

