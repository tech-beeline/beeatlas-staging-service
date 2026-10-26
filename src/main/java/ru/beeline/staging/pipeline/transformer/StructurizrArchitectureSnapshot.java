/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Канонический снимок выгрузки архитектуры продукта из workspace.json Structurizr.
 * Коды контейнеров и интерфейсов — полные (до укорочения при публикации);
 * коды технических возможностей — без префикса мнемоники, его добавляет publisher.
 * Плоские capabilities и technologies читают saver и publisher; technologies на контейнере —
 * только для показа дерева на паузе (SFDM-4267), saver и publisher её не читают.
 */
@Data
public class StructurizrArchitectureSnapshot {

    private ProductDraft           product;
    private List<ContainerDraft>   containers   = new ArrayList<>();
    private List<CapabilityDraft>  capabilities = new ArrayList<>();
    private List<TechnologyDraft>  technologies = new ArrayList<>();

    @Data
    public static class ProductDraft {
        private String uid;
        private String name;
        private String description;
        private String version;
        private String author;
    }

    @Data
    public static class ContainerDraft {
        private String code;
        private String name;
        private String description;
        private String version;
        private String extUid;
        /** Технологии, определившиеся по полю technology этого контейнера, в порядке его фрагментов. */
        private List<TechnologyDraft> technologies = new ArrayList<>();
        private List<InterfaceDraft> interfaces = new ArrayList<>();
    }

    @Data
    public static class InterfaceDraft {
        private String code;
        private String name;
        private String description;
        private String version;
        private String protocol;
        private String specification;
        private String capabilityCode;
        private String extUid;
        private List<MethodDraft> methods = new ArrayList<>();
    }

    @Data
    public static class MethodDraft {
        private String name;
        private String description;
        private Double rps;
        private Double latency;
        private Double errorRate;
        private String capabilityCode;
    }

    @Data
    public static class CapabilityDraft {
        private String code;
        private String name;
        private String description;
        private String author;
        private String owner;
        private String status;
        private List<String> parents = new ArrayList<>();
        private String version;
        private String goalFrom;
        private String goalTo;
        private String extUid;
    }

    @Data
    public static class TechnologyDraft {
        private Long id;
        private String label;
    }
}
