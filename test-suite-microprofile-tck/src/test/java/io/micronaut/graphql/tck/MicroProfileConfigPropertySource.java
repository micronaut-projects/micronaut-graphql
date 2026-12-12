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
package io.micronaut.graphql.tck;

import io.micronaut.context.env.MapPropertySource;
import io.micronaut.context.env.PropertySource;
import org.eclipse.microprofile.graphql.ConfigKey;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * The {@code microprofile-config.properties} of a TCK deployment, as a property source: each key
 * as it is, and the {@code mp.graphql} keys that have an equivalent in the configuration of
 * Micronaut GraphQL under that equivalent too.
 *
 * <ul>
 *     <li>{@value ConfigKey#DEFAULT_ERROR_MESSAGE}: {@code graphql.execution.errors.default-message}</li>
 *     <li>{@value ConfigKey#EXCEPTION_WHITE_LIST}: {@code graphql.execution.errors.show-messages-for}</li>
 *     <li>{@value ConfigKey#EXCEPTION_BLACK_LIST}: {@code graphql.execution.errors.hide-messages-for}</li>
 * </ul>
 *
 * <p>The semantics differ where Micronaut GraphQL has no equivalent: MicroProfile GraphQL shows
 * the message of a checked exception unless it is in the black list, Micronaut GraphQL hides the
 * message of any exception not in {@code show-messages-for}.</p>
 */
final class MicroProfileConfigPropertySource {

    private static final String NAME = "microprofile-config";
    private static final String ERRORS = "graphql.execution.errors.";
    private static final Map<String, String> EQUIVALENTS = Map.of(
        ConfigKey.DEFAULT_ERROR_MESSAGE, ERRORS + "default-message",
        ConfigKey.EXCEPTION_WHITE_LIST, ERRORS + "show-messages-for",
        ConfigKey.EXCEPTION_BLACK_LIST, ERRORS + "hide-messages-for");

    private MicroProfileConfigPropertySource() {
    }

    /**
     * @param properties the properties of {@code microprofile-config.properties}
     * @return the property source
     */
    static PropertySource of(Properties properties) {
        Map<String, Object> values = new HashMap<>();
        for (String key : properties.stringPropertyNames()) {
            String value = properties.getProperty(key);
            values.put(key, value);
            String equivalent = EQUIVALENTS.get(key);
            if (equivalent != null) {
                values.put(equivalent, equivalent.equals(ERRORS + "default-message") ? value : list(value));
            }
        }
        return new MapPropertySource(NAME, values);
    }

    private static List<String> list(String value) {
        return Arrays.stream(value.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
