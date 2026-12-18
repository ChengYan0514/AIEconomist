package com.paperflow.settings;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;

/** Source information travels with the exact settings cached by this instance. */
public record SettingsSnapshot(ServiceSettings current, ServiceSettings defaults, Set<String> stored, boolean invalid) {
    static SettingsSnapshot initial(ServiceSettings defaults, boolean invalid) {
        return new SettingsSnapshot(defaults, defaults, Set.of(), invalid);
    }

    static SettingsSnapshot loaded(ServiceSettings current, ServiceSettings defaults, JsonNode root) {
        Set<String> fields = new HashSet<>();
        root.fields().forEachRemaining(group -> group.getValue().fields().forEachRemaining(field -> {
            String name = field.getKey();
            JsonNode value = field.getValue();
            boolean used = switch (name) {
                case "url", "defaultMode", "thinkingStyle" -> !value.asText("").isBlank();
                case "enabled", "enableThinking" -> value.asBoolean(true) == value.asBoolean(false);
                case "timeoutSeconds", "maxCalls" -> value.asInt(0) == value.asInt(1);
                case "baseUrl", "model" -> !group.getKey().equals("vector") || !value.isNull();
                case "tier", "apiKeyEnc" -> true;
                default -> false;
            };
            if (used) fields.add(group.getKey() + "." + name);
        }));
        return new SettingsSnapshot(current, defaults, Set.copyOf(fields), false);
    }
}
