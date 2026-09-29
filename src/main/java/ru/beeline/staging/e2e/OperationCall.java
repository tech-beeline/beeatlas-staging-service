/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.e2e;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record OperationCall(String type, String name) {

    public static final String UNKNOWN_TYPE = "UNKNOWN";

    private static final Pattern TYPED_CALL = Pattern.compile(
            "(?i)\\b(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS|SOAP|GRPC)\\s+(\\S+)");
    private static final int MAX_NAME_LENGTH = 255;

    public static OperationCall parse(String label) {
        Matcher matcher = TYPED_CALL.matcher(label == null ? "" : label);
        if (!matcher.find()) {
            return new OperationCall(UNKNOWN_TYPE, truncate(label));
        }
        return new OperationCall(canonicalType(matcher.group(1)), matcher.group(2));
    }

    public boolean unknown() {
        return UNKNOWN_TYPE.equals(type);
    }

    private static String canonicalType(String raw) {
        String upper = raw.toUpperCase(Locale.ROOT);
        return "GRPC".equals(upper) ? "gRPC" : upper;
    }

    private static String truncate(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.length() <= MAX_NAME_LENGTH ? trimmed : trimmed.substring(0, MAX_NAME_LENGTH);
    }
}
