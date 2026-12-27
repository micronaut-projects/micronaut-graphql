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
package io.micronaut.graphql.docs

import graphql.schema.DataFetcher
import graphql.schema.DataFetcherFactories
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaDirectiveWiring
import graphql.schema.idl.SchemaDirectiveWiringEnvironment
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import jakarta.inject.Singleton

@Singleton
class UppercaseDirective : RuntimeWiringConfigurer {

    override fun configure(builder: RuntimeWiring.Builder) {
        builder.directive("uppercase", Moved())
        builder.directive("uppercaseBeforeMoving", BeforeMoving())
    }

    private class BeforeMoving : SchemaDirectiveWiring {
        // tag::before[]
        override fun onField(environment: SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition>): GraphQLFieldDefinition {
            val fetcher = environment.fieldDataFetcher
            environment.setFieldDataFetcher(DataFetcher { field -> fetcher.get(field).toString().uppercase() }) // <1>
            return environment.element
        }
        // end::before[]
    }

    private class Moved : SchemaDirectiveWiring {
        // tag::after[]
        override fun onField(environment: SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition>): GraphQLFieldDefinition {
            environment.setFieldDataFetcher(DataFetcherFactories.wrapDataFetcher(environment.fieldDataFetcher) { _, value ->
                value?.toString()?.uppercase() // <1>
            })
            return environment.element
        }
        // end::after[]
    }
}
