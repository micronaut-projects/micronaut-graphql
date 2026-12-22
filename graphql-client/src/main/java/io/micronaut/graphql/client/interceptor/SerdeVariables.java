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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.context.BeanContext;
import io.micronaut.json.JsonMapper;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.serde.config.SerializationConfiguration;
import io.micronaut.serde.config.annotation.SerdeConfig;

import java.util.Set;

/**
 * Writes the requests with Micronaut Serialization, in a class of its own, which is only loaded
 * when it is on the classpath. Its default inclusion, {@code NON_EMPTY}, leaves out of an object
 * the properties that are null, empty strings or empty collections, so that an input meant to
 * clear a list, or set a field to null, would send nothing: the requests are written with a
 * mapper that includes every property, as the application gave it. A property's own inclusion,
 * such as {@code @JsonInclude(NON_NULL)}, still applies.
 *
 * @since 6.0.0
 */
final class SerdeVariables {

    private SerdeVariables() {
    }

    /**
     * @param jsonMapper  the application's mapper
     * @param beanContext gives the serialization configuration of the application
     * @return a mapper that writes every property, or the mapper if it is not Micronaut Serialization's
     */
    static JsonMapper includingEveryProperty(JsonMapper jsonMapper, BeanContext beanContext) {
        if (!(jsonMapper instanceof ObjectMapper objectMapper)) {
            return jsonMapper;
        }
        return beanContext.findBean(SerializationConfiguration.class)
            .<JsonMapper>map(configuration -> objectMapper.cloneWithConfiguration(null, new IncludeAlways(configuration), null))
            .orElse(jsonMapper);
    }

    /**
     * The application's serialization configuration, with the inclusion {@code ALWAYS}.
     *
     * @param delegate the application's configuration
     */
    private record IncludeAlways(SerializationConfiguration delegate) implements SerializationConfiguration {

        @Override
        public SerdeConfig.SerInclude getInclusion() {
            return SerdeConfig.SerInclude.ALWAYS;
        }

        @Override
        public boolean isAlwaysSerializeErrorsAsList() {
            return delegate.isAlwaysSerializeErrorsAsList();
        }

        @Override
        public boolean sortPropertiesAlphabetically() {
            return delegate.sortPropertiesAlphabetically();
        }

        @Override
        public boolean writeDateTimestampsAsNanoseconds() {
            return delegate.writeDateTimestampsAsNanoseconds();
        }

        @Override
        public boolean writeDatesWithZoneId() {
            return delegate.writeDatesWithZoneId();
        }

        @Override
        public boolean writeSingleElemArraysUnwrapped() {
            return delegate.writeSingleElemArraysUnwrapped();
        }

        @Override
        public boolean writeSortedMapEntries() {
            return delegate.writeSortedMapEntries();
        }

        @Override
        public boolean disableGeneratedSerializer() {
            return delegate.disableGeneratedSerializer();
        }

        @Override
        public Set<Feature> features() {
            return delegate.features();
        }
    }
}
