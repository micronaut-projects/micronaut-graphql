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
import graphql.schema.GraphQLSchema;
import io.micronaut.context.BeanContext;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.value.PropertyResolver;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.TreeSet;

/**
 * Fails the startup of an application whose {@code graphql.execution.field-timeouts} name no field
 * of the schema, or have a value that is no duration, which binding the map would drop. When fields
 * are named, every {@code GraphQL} bean is built at startup, so that the names are checked then:
 * the schema of at least one bean must have each field named.
 *
 * <p>In development mode a schema that does not have them, or that cannot be built, is logged instead. What applies the
 * next change of the schema is a bean, so an application that did not start would not start again once the schema is
 * mended either.</p>
 */
@Singleton
@RequiresGraphQL
final class FieldTimeoutCheck implements ApplicationEventListener<StartupEvent> {

    private static final Logger LOG = LoggerFactory.getLogger(FieldTimeoutCheck.class);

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
        properties.getProperties(KEY, StringConvention.RAW).forEach((coordinate, value) -> {
            // an empty value stands for none
            if (!configuration.getFieldTimeouts().containsKey(coordinate) && !value.toString().isEmpty()) {
                throw new ConfigurationException(KEY + "." + coordinate + " is not a duration, such as 500ms, or 0s for no timeout");
            }
        });
        if (configuration.getFieldTimeouts().isEmpty()) {
            return;
        }
        try {
            checkFields();
        } catch (RuntimeException e) {
            if (!DevelopmentMode.isEnabled(properties)) {
                throw e;
            }
            LOG.error("The application would not start outside development mode: {}. It runs on, for a change of the schema or of {}"
                    + " to be applied", e.getMessage(), KEY, e);
        }
    }

    private void checkFields() {
        // asking for the schema builds a bean that is behind a proxy, such as a refreshable one
        List<GraphQLSchema> schemas = beanContext.getBeansOfType(GraphQL.class).stream().map(GraphQL::getGraphQLSchema).toList();
        for (String coordinate : new TreeSet<>(configuration.getFieldTimeouts().keySet())) {
            if (!schemas.isEmpty() && schemas.stream().noneMatch(schema -> FieldTimeoutInstrumentation.hasField(schema, coordinate))) {
                throw new ConfigurationException(KEY + " names " + coordinate + ", which is no field of the schema. "
                        + "Name a field as Type.field, where Type is an object type or an interface; names are case-sensitive");
            }
        }
    }
}
