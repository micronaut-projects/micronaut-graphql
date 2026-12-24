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

import graphql.GraphQL;
import io.micronaut.context.BeanContext;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.value.PropertyResolver;
import jakarta.inject.Singleton;

/**
 * Fails the startup of an application whose {@code graphql.execution.field-timeouts} name no field
 * of the schema, or have a value that is no duration, which binding the map would drop. When fields
 * are named, every {@code GraphQL} bean is built at startup, so that the names are checked then:
 * each bean must have all the fields named. A bean that is built again, such as a refreshable one,
 * is checked again when it is.
 */
@Singleton
@RequiresGraphQL
final class FieldTimeoutCheck implements ApplicationEventListener<StartupEvent> {

    private static final String KEY = GraphQLExecutionConfiguration.PREFIX + ".field-timeouts";

    private final BeanContext beanContext;
    private final PropertyResolver properties;
    private final GraphQLExecutionConfiguration configuration;

    FieldTimeoutCheck(BeanContext beanContext, PropertyResolver properties, GraphQLExecutionConfiguration configuration) {
        this.beanContext = beanContext;
        this.properties = properties;
        this.configuration = configuration;
    }

    @Override
    public void onApplicationEvent(StartupEvent event) {
        for (String coordinate : properties.getProperties(KEY, StringConvention.RAW).keySet()) {
            if (!configuration.getFieldTimeouts().containsKey(coordinate)) {
                throw new ConfigurationException(KEY + "." + coordinate + " is not a duration, such as 500ms or 2s");
            }
        }
        if (!configuration.getFieldTimeouts().isEmpty()) {
            // asking for the schema builds a bean that is behind a proxy, such as a refreshable one
            beanContext.getBeansOfType(GraphQL.class).forEach(GraphQL::getGraphQLSchema);
        }
    }
}
