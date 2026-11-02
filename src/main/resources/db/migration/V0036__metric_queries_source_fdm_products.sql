-- ============================================================
-- V0036: metric-queries — источник метаданных fdm-products (ADR-033)
-- ============================================================
-- Pipeline metric-queries больше не сканирует Sparx EA (property api-metric-template):
-- метаданные приходят из fdm-products (GET /api/v1/source-metric, source_metric = URL Grafana).
-- Схема таблиц не меняется; обновляются seed-данные и комментарии.
-- ============================================================

-- 1. Новый источник данных
INSERT INTO staging.source_systems (code, name)
VALUES ('fdm-products', 'fdm-products')
ON CONFLICT (code) DO NOTHING;

-- 2. Конфигурация metric-queries-default ссылается на fdm-products
UPDATE staging.configurations
   SET source_system_id = (SELECT id FROM staging.source_systems WHERE code = 'fdm-products'),
       updated_at       = now()
 WHERE code = 'metric-queries-default';

-- 3. Описание data_type
UPDATE staging.data_types
   SET description = 'Metric queries from fdm-products (source_metric) + Grafana targets'
 WHERE code = 'metric-queries';

-- 4. Комментарии канонической модели
COMMENT ON COLUMN staging.metric_query_templates.uid IS
    'Идентификатор носителя source_metric (alias продукта / code контейнера или интерфейса fdm-products); дедупликация по uid; исторические ea_guid сохраняются (ADR-033)';
COMMENT ON COLUMN staging.metric_query_templates.entity_type IS
    'Тип сущности-носителя: product/container/interface (исторически object)';
COMMENT ON TABLE staging.metric_query_templates IS
    'Канонический справочник сущностей запросов метрик — носителей source_metric (ADR-012, ADR-033, REQ-staging-007)';
COMMENT ON COLUMN staging.metric_query_template_versions.raw_data_context_id IS
    'Корневой контекст сырых данных (метаданные fdm-products + targets Grafana)';
