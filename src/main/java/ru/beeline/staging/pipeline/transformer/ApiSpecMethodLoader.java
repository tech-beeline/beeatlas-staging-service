/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.pipeline.transformer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Читает имена методов интерфейса из его спецификации так же, как ApiLoader structurizr-backend:
 * rest — OpenAPI/Swagger (JSON, затем YAML), grpc — proto ({service}.{rpc}), soap/wsdl — WSDL ({service}.{operation}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ApiSpecMethodLoader {

    public enum Status { OK, LOCAL, UNREADABLE, UNSUPPORTED_PROTOCOL }

    public record SpecMethods(Status status, List<String> methodNames, String reason) {

        static SpecMethods ok(List<String> names) { return new SpecMethods(Status.OK, names, null); }

        static SpecMethods local(String reason) { return new SpecMethods(Status.LOCAL, List.of(), reason); }

        static SpecMethods unreadable(String reason) { return new SpecMethods(Status.UNREADABLE, List.of(), reason); }

        static SpecMethods unsupported() { return new SpecMethods(Status.UNSUPPORTED_PROTOCOL, List.of(), null); }
    }

    private static final Set<String> OPENAPI_HTTP_METHODS = Set.of(
            "get", "post", "put", "delete", "patch", "head", "options");

    private static final Pattern PROTO_SERVICE_PATTERN = Pattern.compile("service\\s+(\\w+)\\s*\\{");
    private static final Pattern PROTO_RPC_PATTERN = Pattern.compile("rpc\\s+(\\w+)");

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private final YAMLMapper yamlMapper = new YAMLMapper();

    public SpecMethods load(String protocol, String specification) {
        String proto = protocol == null ? "" : protocol.strip().toLowerCase(Locale.ROOT);
        if (!proto.equals("rest") && !proto.equals("grpc") && !proto.equals("soap") && !proto.equals("wsdl")) {
            return SpecMethods.unsupported();
        }
        String url = specification.strip();
        if (!url.toLowerCase(Locale.ROOT).startsWith("http://") && !url.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return SpecMethods.local("Спецификация указывает на локальный файл, методы из неё не читались: " + url);
        }

        String body;
        try {
            body = restTemplate.getForObject(url, String.class);
        } catch (Exception e) {
            return SpecMethods.unreadable("Спецификация не скачалась: " + url + " — " + e.getMessage());
        }
        if (body == null || body.isBlank()) {
            return SpecMethods.unreadable("Спецификация пуста: " + url);
        }

        try {
            return switch (proto) {
                case "rest" -> SpecMethods.ok(restMethods(body));
                case "grpc" -> SpecMethods.ok(grpcMethods(body));
                default -> SpecMethods.ok(wsdlMethods(body));
            };
        } catch (Exception e) {
            return SpecMethods.unreadable("Спецификация не разобралась: " + url + " — " + e.getMessage());
        }
    }

    /** OpenAPI/Swagger: JSON, затем YAML; имя метода — «GET /path» (метод верхним регистром, путь как в спецификации). */
    private List<String> restMethods(String body) throws Exception {
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception jsonError) {
            root = yamlMapper.readTree(body);
        }
        JsonNode paths = root.path("paths");
        if (!paths.isObject()) {
            throw new IllegalStateException("в спецификации нет paths");
        }
        List<String> names = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> pathEntries = paths.fields();
        while (pathEntries.hasNext()) {
            Map.Entry<String, JsonNode> pathEntry = pathEntries.next();
            Iterator<Map.Entry<String, JsonNode>> operations = pathEntry.getValue().fields();
            while (operations.hasNext()) {
                String httpMethod = operations.next().getKey();
                if (OPENAPI_HTTP_METHODS.contains(httpMethod.toLowerCase(Locale.ROOT))) {
                    names.add(httpMethod.toUpperCase(Locale.ROOT) + " " + pathEntry.getKey());
                }
            }
        }
        return names;
    }

    /** proto: «{service}.{rpc}» для каждого rpc внутри блока service. */
    private List<String> grpcMethods(String body) {
        List<String> names = new ArrayList<>();
        Matcher service = PROTO_SERVICE_PATTERN.matcher(body);
        while (service.find()) {
            String serviceName = service.group(1);
            int blockStart = body.indexOf('{', service.end() - 1);
            int blockEnd = closingBraceOf(body, blockStart);
            if (blockStart < 0 || blockEnd < 0) {
                continue;
            }
            Matcher rpc = PROTO_RPC_PATTERN.matcher(body.substring(blockStart, blockEnd));
            while (rpc.find()) {
                names.add(serviceName + "." + rpc.group(1));
            }
        }
        if (names.isEmpty()) {
            throw new IllegalStateException("в proto не найдено ни одного rpc");
        }
        return names;
    }

    private static int closingBraceOf(String text, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i >= 0 && i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') depth++;
            if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    /** WSDL: «{service}.{operation}» — имя сервиса и операции portType (без portType — операции binding). */
    private List<String> wsdlMethods(String body) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder()
                .parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));

        String serviceName = firstAttributeNamed(document, "service");
        if (serviceName == null) {
            throw new IllegalStateException("в WSDL нет service с name");
        }
        Set<String> operations = operationNamesOf(document, "portType");
        if (operations.isEmpty()) {
            operations = operationNamesOf(document, "binding");
        }
        if (operations.isEmpty()) {
            throw new IllegalStateException("в WSDL не найдено ни одной operation");
        }
        return operations.stream().map(operation -> serviceName + "." + operation).toList();
    }

    private static String firstAttributeNamed(Document document, String localName) {
        NodeList nodes = document.getElementsByTagNameNS("*", localName);
        for (int i = 0; i < nodes.getLength(); i++) {
            String name = ((Element) nodes.item(i)).getAttribute("name");
            if (!name.isBlank()) {
                return name;
            }
        }
        return null;
    }

    private static Set<String> operationNamesOf(Document document, String parentLocalName) {
        Set<String> names = new LinkedHashSet<>();
        NodeList parents = document.getElementsByTagNameNS("*", parentLocalName);
        for (int i = 0; i < parents.getLength(); i++) {
            for (Node child = parents.item(i).getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element element && "operation".equals(element.getLocalName())) {
                    String name = element.getAttribute("name");
                    if (!name.isBlank()) {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }
}
