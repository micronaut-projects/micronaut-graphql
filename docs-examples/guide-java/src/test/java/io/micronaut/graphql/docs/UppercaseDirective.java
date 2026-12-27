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
package io.micronaut.graphql.docs;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactories;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaDirectiveWiring;
import graphql.schema.idl.SchemaDirectiveWiringEnvironment;
import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
import jakarta.inject.Singleton;

import java.util.Locale;

@Singleton
public class UppercaseDirective implements RuntimeWiringConfigurer {

    @Override
    public void configure(RuntimeWiring.Builder builder) {
        builder.directive("uppercase", new Moved());
        builder.directive("uppercaseBeforeMoving", new BeforeMoving());
    }

    private static final class BeforeMoving implements SchemaDirectiveWiring {
        // tag::before[]
        @Override
        public GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> environment) {
            DataFetcher<?> fetcher = environment.getFieldDataFetcher();
            environment.setFieldDataFetcher(field ->
                    String.valueOf(fetcher.get(field)).toUpperCase(Locale.ROOT)); // <1>
            return environment.getElement();
        }
        // end::before[]
    }

    private static final class Moved implements SchemaDirectiveWiring {
        // tag::after[]
        @Override
        public GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> environment) {
            environment.setFieldDataFetcher(DataFetcherFactories.wrapDataFetcher(environment.getFieldDataFetcher(),
                    (field, value) -> value == null ? null : value.toString().toUpperCase(Locale.ROOT))); // <1>
            return environment.getElement();
        }
        // end::after[]
    }
}
