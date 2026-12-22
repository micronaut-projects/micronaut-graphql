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
package io.micronaut.graphql.binding

import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetcher
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaDirectiveWiring
import graphql.schema.idl.SchemaDirectiveWiringEnvironment
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.security.annotation.Secured
import jakarta.inject.Singleton
import spock.lang.Specification

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import java.util.concurrent.CompletionStage

class GraphQLFieldDecoratorSpec extends Specification {

    static final String SPEC = "GraphQLFieldDecoratorSpec"

    void "decorators receive metadata, respect order, and run inside directives and security checks"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        context.getBean(GraphQL)
        Trace trace = context.getBean(Trace)

        when: "unauthenticated call hits secured field"
        def denied = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ secret }").build())
            .toCompletableFuture()
            .join()

        then: "security check blocks before decorators run"
        !denied.errors.isEmpty()
        trace.calls.isEmpty()

        when: "normal decorated field runs"
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ greet }").build())
            .toCompletableFuture()
            .join()

        then: "directive wraps outer, then lowest-order decorator, then inner decorator, then resolver"
        result.errors.isEmpty()
        result.getData() == [greet: "directive(outer(inner(hello)))"]
        trace.decorated.contains("Query.greet")
        trace.sawTagAnnotation
        trace.calls == ["directive", "outer", "inner"]

        cleanup:
        context.close()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface Tag {
        String value()
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Trace {
        List<String> decorated = []
        List<String> calls = []
        boolean sawTagAnnotation
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                directive @wrap on FIELD_DEFINITION
                type Query {
                    greet: String! @wrap
                    secret: String!
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        @Tag("tagged")
        String greet() {
            return "hello"
        }

        @Query
        @Secured("ROLE_ADMIN")
        String secret() {
            return "classified"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class NoRolesResolver implements GraphQLRolesResolver {
        @Override
        Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
            return null
        }
    }

    static Object wrapResult(Object value, Closure<String> transform) {
        return value instanceof CompletionStage<?> stage ? stage.thenApply(transform) : transform(value)
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class OuterDecorator implements GraphQLFieldDecorator {
        private final Trace trace

        OuterDecorator(Trace trace) {
            this.trace = trace
        }

        @Override
        int getOrder() {
            return 10
        }

        @Override
        DataFetcher<?> decorate(GraphQLFieldDescriptor field, DataFetcher<?> dataFetcher) {
            trace.decorated << field.coordinate()
            if (field.annotationMetadata().stringValue(Tag).orElse(null) == "tagged") {
                trace.sawTagAnnotation = true
            }
            return { env ->
                trace.calls << "outer"
                wrapResult(dataFetcher.get(env)) { "outer(" + it + ")" }
            } as DataFetcher<?>
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class InnerDecorator implements GraphQLFieldDecorator {
        private final Trace trace

        InnerDecorator(Trace trace) {
            this.trace = trace
        }

        @Override
        int getOrder() {
            return 20
        }

        @Override
        DataFetcher<?> decorate(GraphQLFieldDescriptor field, DataFetcher<?> dataFetcher) {
            return { env ->
                trace.calls << "inner"
                wrapResult(dataFetcher.get(env)) { "inner(" + it + ")" }
            } as DataFetcher<?>
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class WrapDirective implements RuntimeWiringConfigurer {
        private final Trace trace

        WrapDirective(Trace trace) {
            this.trace = trace
        }

        @Override
        void configure(RuntimeWiring.Builder wiring) {
            wiring.directive("wrap", new SchemaDirectiveWiring() {
                @Override
                GraphQLFieldDefinition onField(SchemaDirectiveWiringEnvironment<GraphQLFieldDefinition> env) {
                    DataFetcher<?> original = env.getFieldDataFetcher()
                    env.setFieldDataFetcher({ dfe ->
                        trace.calls << "directive"
                        wrapResult(original.get(dfe)) { "directive(" + it + ")" }
                    } as DataFetcher<?>)
                    return env.getElement()
                }
            })
        }
    }
}
