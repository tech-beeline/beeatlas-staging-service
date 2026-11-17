/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.migration;

import ru.beeline.staging.sparx.dto.SourceMetricRow;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public final class SourceMetricKeyParser {

    private static final Pattern GUID_PATTERN = Pattern.compile("^\\{[0-9A-Fa-f-]{36}}$");

    private final Map<String, String> productAliasesByNormalized;

    public SourceMetricKeyParser(Collection<String> productAliases) {
        Map<String, String> aliases = new LinkedHashMap<>();
        if (productAliases != null) {
            for (String alias : productAliases) {
                String trimmed = trimToNull(alias);
                if (trimmed != null) {
                    aliases.putIfAbsent(normalize(trimmed), trimmed);
                }
            }
        }
        this.productAliasesByNormalized = aliases;
    }

    public SourceMetricKey parse(SourceMetricRow row, String level) {
        String uid = trimToNull(row.getUid());
        if (uid == null) {
            return unresolved(level, null, null, "empty uid");
        }
        if (SourceMetricEntityTypeResolver.PRODUCT.equals(level)) {
            return new SourceMetricKey(level, uid, null, uid, uid, false, false, null);
        }
        if (GUID_PATTERN.matcher(uid).matches()) {
            return new SourceMetricKey(level, null, null, uid, uid, true, false, null);
        }

        ProductAliasMatch productMatch = findProductAlias(uid);
        if (productMatch == null) {
            return unresolved(level, uid, uid, "product alias is not found in fdm-products");
        }
        String remainder = stripTrailingDot(uid.substring(0, uid.length() - productMatch.alias().length()));
        if (remainder == null) {
            return unresolved(level, uid, productMatch.alias(), "container/interface code is empty");
        }
        if (SourceMetricEntityTypeResolver.CONTAINER.equals(level)) {
            return new SourceMetricKey(level, productMatch.alias(), remainder, remainder, remainder,
                    false, false, null);
        }
        return new SourceMetricKey(level, productMatch.alias(), null, null, remainder, false, false, null);
    }

    public SourceMetricKey resolveContainer(SourceMetricKey key, Collection<String> containerCodes) {
        if (key == null || key.unresolved() || key.guidOnly() || key.rawSuffix() == null) {
            return key;
        }
        ContainerMatch match = findContainerCode(key.rawSuffix(), containerCodes);
        if (match == null) {
            return unresolved(key.level(), key.rawSuffix(), key.productAlias(),
                    "container code is not found in fdm-products for product=" + key.productAlias());
        }
        if (SourceMetricEntityTypeResolver.CONTAINER.equals(key.level())) {
            if (!normalize(key.rawSuffix()).equals(normalize(match.code()))) {
                return unresolved(key.level(), key.rawSuffix(), key.productAlias(),
                        "container alias has unexpected prefix before container code=" + match.code());
            }
            return new SourceMetricKey(key.level(), key.productAlias(), match.code(), match.code(),
                    key.rawSuffix(), false, false, null);
        }
        String interfaceCode = stripTrailingDot(
                key.rawSuffix().substring(0, key.rawSuffix().length() - match.code().length()));
        if (interfaceCode == null) {
            return unresolved(key.level(), key.rawSuffix(), key.productAlias(),
                    "interface code is empty before container code=" + match.code());
        }
        return new SourceMetricKey(key.level(), key.productAlias(), match.code(), interfaceCode,
                key.rawSuffix(), false, false, null);
    }

    private ProductAliasMatch findProductAlias(String uid) {
        String[] parts = uid.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            String suffix = String.join(".", java.util.Arrays.copyOfRange(parts, i, parts.length));
            String actual = productAliasesByNormalized.get(normalize(suffix));
            if (actual != null) {
                return new ProductAliasMatch(actual, suffix);
            }
        }
        return null;
    }

    private ContainerMatch findContainerCode(String remainder, Collection<String> containerCodes) {
        if (containerCodes == null || containerCodes.isEmpty()) {
            return null;
        }
        String[] parts = remainder.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            String suffix = String.join(".", java.util.Arrays.copyOfRange(parts, i, parts.length));
            for (String code : containerCodes) {
                String trimmed = trimToNull(code);
                if (trimmed != null && normalize(trimmed).equals(normalize(suffix))) {
                    return new ContainerMatch(trimmed, suffix);
                }
            }
        }
        return null;
    }

    private static SourceMetricKey unresolved(String level, String rawSuffix, String productAlias, String reason) {
        return new SourceMetricKey(level, productAlias, null, null, rawSuffix, false, true, reason);
    }

    private static String stripTrailingDot(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value;
        if (trimmed.endsWith(".")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isBlank() ? null : trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private record ProductAliasMatch(String alias, String suffix) {
    }

    private record ContainerMatch(String code, String suffix) {
    }
}
