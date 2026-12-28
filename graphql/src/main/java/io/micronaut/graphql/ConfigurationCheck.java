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
package io.micronaut.graphql;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.env.Environment;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.ws.GraphQLWsConfiguration;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/**
 * Stops an application from starting with a value that a setting cannot have. Micronaut gives a
 * setting that may be {@code null} no value when it cannot convert the one that is configured, and
 * {@code null} turns a timeout, a limit or a keep-alive off, or stands for the default.
 *
 * @since 6.0.0
 */
@Context
@Internal
@RequiresGraphQL
final class ConfigurationCheck {

    private static final String LIMITS = GraphQLExecutionConfiguration.PREFIX + "."
            + GraphQLExecutionConfiguration.LimitsConfiguration.PREFIX + ".";
    private static final String GRAPHQL_WS = GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PREFIX + ".";

    /**
     * The settings that may be {@code null}.
     */
    private static final List<Setting> SETTINGS = List.of(
            new Setting(GraphQLExecutionConfiguration.PREFIX + ".timeout", Duration.class),
            new Setting(GraphQLExecutionConfiguration.PREFIX + ".field-timeout", Duration.class),
            new Setting(LIMITS + "max-depth", Integer.class),
            new Setting(LIMITS + "max-complexity", Integer.class),
            new Setting(LIMITS + "max-tokens", Integer.class),
            new Setting(LIMITS + "max-document-length", Integer.class),
            new Setting(LIMITS + "max-errors", Integer.class),
            new Setting(GraphQLHttpConfiguration.PREFIX + ".execution-rejected-status", Integer.class),
            new Setting(GraphQLHttpConfiguration.PREFIX + "." + GraphQLHttpConfiguration.SseConfiguration.PREFIX + ".keep-alive", Duration.class),
            new Setting(GRAPHQL_WS + "keep-alive", Duration.class),
            new Setting(GRAPHQL_WS + "idle-timeout", Duration.class));

    ConfigurationCheck(Environment environment) {
        for (Setting setting : SETTINGS) {
            // an empty value stands for none
            String value = environment.getProperty(setting.key, String.class).orElse("");
            if (!value.isEmpty() && environment.getProperty(setting.key, setting.type)
                    .filter(converted -> isExact(environment, setting, value, converted)).isEmpty()) {
                throw new ConfigurationException(setting.key + ": \"" + value + "\" is no " + setting.type.getSimpleName());
            }
        }
    }

    /**
     * @return whether an integer is the number that is configured. Micronaut makes one of any number,
     * as YAML gives it: a larger one may become negative, or a fraction zero, which turns a limit off
     */
    private static boolean isExact(Environment environment, Setting setting, String value, Object converted) {
        if (!(converted instanceof Integer integer)) {
            return true;
        }
        // the text of a Float may have fewer digits than its value
        Object number = environment.getProperty(setting.key, Object.class).orElse(value);
        try {
            BigDecimal configured = number instanceof Float single
                    ? BigDecimal.valueOf(single.doubleValue())
                    : new BigDecimal(value);
            return configured.compareTo(BigDecimal.valueOf(integer)) == 0;
        } catch (NumberFormatException e) {
            // such as an infinite one
            return false;
        }
    }

    /**
     * @param key  the key of the setting
     * @param type the type of its value
     */
    private record Setting(String key, Class<?> type) {
    }
}
