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
package io.micronaut.graphql.benchmarks;

import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/**
 * The smallest application: a {@code GraphQL} bean of its own with one field, {@code ping}. It uses
 * only GraphQL Java and Micronaut, no Micronaut GraphQL type, so that the same class compiles
 * against Micronaut GraphQL 5.x, for the 5.x comparison of {@link HttpEndToEndBenchmark} that the
 * README describes.
 */
@Factory
@Requires(property = "benchmark.api", value = "ping")
public class PingGraphQLFactory {

    /**
     * @return the GraphQL bean
     */
    @Singleton
    GraphQL graphQL() {
        TypeDefinitionRegistry types = new SchemaParser().parse("type Query { ping: String! }");
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type.dataFetcher("ping", environment -> "pong"))
                .build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(types, wiring)).build();
    }
}
