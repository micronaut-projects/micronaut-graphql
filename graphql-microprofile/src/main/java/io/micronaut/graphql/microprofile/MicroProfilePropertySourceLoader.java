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
package io.micronaut.graphql.microprofile;

import io.micronaut.context.env.AbstractPropertySourceLoader;
import io.micronaut.context.env.ActiveEnvironment;
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySource;
import io.micronaut.context.env.PropertySourceLoader;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * The configuration that a MicroProfile GraphQL application runs with, as defaults that the
 * configuration of the application overrides:
 *
 * <ul>
 *     <li>the properties of {@value #CONFIG_FILE}, the file of MicroProfile Config, such as
 *     {@code mp.graphql.defaultErrorMessage}, which {@link MicroProfileErrorsConfigurer} maps;</li>
 *     <li>{@code graphql.http.legacy-status-codes}: responses have status 200, as MicroProfile
 *     GraphQL clients expect;</li>
 *     <li>{@code graphql.schema.printer.enabled}: the schema is served at the GraphQL path followed
 *     by {@code /schema.graphql}, where MicroProfile GraphQL serves it.</li>
 * </ul>
 *
 * @since 6.0.0
 */
@Internal
public final class MicroProfilePropertySourceLoader implements PropertySourceLoader {

    /**
     * The name of the property source.
     */
    public static final String NAME = "microprofile-graphql";

    /**
     * The file of MicroProfile Config.
     */
    public static final String CONFIG_FILE = "META-INF/microprofile-config.properties";

    /**
     * The position of the property source: before that of the configuration files of the
     * application, which override it.
     */
    public static final int POSITION = AbstractPropertySourceLoader.DEFAULT_POSITION - 100;

    @Override
    public Optional<PropertySource> load(String resourceName, ResourceLoader resourceLoader) {
        if (!Environment.DEFAULT_NAME.equals(resourceName)) {
            return Optional.empty();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        resourceLoader.getResourceAsStream(CONFIG_FILE).ifPresent(input -> values.putAll(read(CONFIG_FILE, input)));
        // defaults that the file of MicroProfile Config may set otherwise
        values.putIfAbsent("graphql.http.legacy-status-codes", true);
        values.putIfAbsent("graphql.schema.printer.enabled", true);
        return Optional.of(PropertySource.of(NAME, values, POSITION));
    }

    @Override
    public Optional<PropertySource> loadEnv(String resourceName, ResourceLoader resourceLoader, ActiveEnvironment activeEnvironment) {
        return Optional.empty();
    }

    @Override
    public Map<String, Object> read(String name, InputStream input) {
        Properties properties = new Properties();
        try (input) {
            properties.load(input);
        } catch (IOException e) {
            throw new ConfigurationException("Unable to read " + name + ": " + e.getMessage(), e);
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            values.put(key, properties.getProperty(key));
        }
        return values;
    }
}
