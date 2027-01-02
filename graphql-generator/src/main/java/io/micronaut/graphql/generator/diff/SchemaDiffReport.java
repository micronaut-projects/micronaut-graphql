/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.generator.diff;

import java.util.List;

/**
 * The changes between a baseline schema and the current schema.
 *
 * @param baseline the display path of the baseline
 * @param changes  the changes, breaking ones first
 * @since 6.0.0
 */
public record SchemaDiffReport(String baseline, List<SchemaChange> changes) {

    /**
     * @param severity a severity
     * @return the changes of that severity
     */
    public List<SchemaChange> changes(ChangeSeverity severity) {
        return changes.stream().filter(change -> change.severity() == severity).toList();
    }

    /**
     * @return whether a change breaks existing clients
     */
    public boolean hasBreakingChanges() {
        return changes.stream().anyMatch(change -> change.severity() == ChangeSeverity.BREAKING);
    }

    /**
     * @return the report as text
     */
    public String toText() {
        StringBuilder sb = new StringBuilder();
        sb.append("GraphQL schema changes against ").append(baseline).append(": ")
            .append(changes(ChangeSeverity.BREAKING).size()).append(" breaking, ")
            .append(changes(ChangeSeverity.DANGEROUS).size()).append(" dangerous, ")
            .append(changes(ChangeSeverity.SAFE).size()).append(" safe").append('\n');
        for (ChangeSeverity severity : ChangeSeverity.values()) {
            List<SchemaChange> list = changes(severity);
            if (list.isEmpty()) {
                continue;
            }
            sb.append('\n').append(title(severity)).append(" (").append(list.size()).append("):\n");
            for (SchemaChange change : list) {
                sb.append("  - [").append(change.category()).append("] ").append(change.coordinate())
                    .append(": ").append(change.message()).append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * @return the report as JSON
     */
    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"baseline\": ").append(quote(baseline)).append(",\n");
        sb.append("  \"breaking\": ").append(changes(ChangeSeverity.BREAKING).size()).append(",\n");
        sb.append("  \"dangerous\": ").append(changes(ChangeSeverity.DANGEROUS).size()).append(",\n");
        sb.append("  \"safe\": ").append(changes(ChangeSeverity.SAFE).size()).append(",\n");
        sb.append("  \"changes\": [");
        for (int i = 0; i < changes.size(); i++) {
            SchemaChange change = changes.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            sb.append("    {\"severity\": ").append(quote(change.severity().name()))
                .append(", \"category\": ").append(quote(change.category()))
                .append(", \"type\": ").append(quote(change.typeName()))
                .append(", \"member\": ").append(change.member() == null ? "null" : quote(change.member()))
                .append(", \"message\": ").append(quote(change.message()))
                .append('}');
        }
        sb.append(changes.isEmpty() ? "]\n" : "\n  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String title(ChangeSeverity severity) {
        return switch (severity) {
            case BREAKING -> "Breaking changes";
            case DANGEROUS -> "Dangerous changes";
            case SAFE -> "Safe changes";
        };
    }

    private static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
