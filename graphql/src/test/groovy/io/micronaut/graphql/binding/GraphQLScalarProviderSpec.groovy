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

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.StringValue
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.CoercingParseLiteralException
import graphql.schema.CoercingParseValueException
import graphql.schema.CoercingSerializeException
import graphql.schema.GraphQLScalarType
import graphql.schema.GraphQLSchema
import graphql.schema.idl.NoopWiringFactory
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.ScalarWiringEnvironment
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.time.LocalDate

class GraphQLScalarProviderSpec extends Specification {

    static final String SPEC = "GraphQLScalarProviderSpec"

    void "GraphQLScalarProvider registers scalars declared in SDL and ignores undeclared ones"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

        when:
        GraphQL graphQL = context.getBean(GraphQL)
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ tag }").build())
            .toCompletableFuture()
            .join()

        then:
        result.errors.isEmpty()
        result.getData() == [tag: "HI:world"]
        graphQL.getGraphQLSchema().getType("Tag") instanceof GraphQLScalarType
        graphQL.getGraphQLSchema().getType("UnusedScalar") == null

        cleanup:
        context.close()
    }

    void "effectiveScalars respects provider order and overrides built-in scalars"() {
        given:
        def low = scalar("Tag", "LOW")
        def high = scalar("Tag", "HIGH")
        def overrideDate = scalar("Date", "CUSTOM_DATE")
        GraphQLScalarProvider lowProvider = new OrderedProvider(100, [low])
        GraphQLScalarProvider highProvider = new OrderedProvider(10, [high, overrideDate])

        when:
        def resolved = GraphQLApiFactory.effectiveScalars(
            new GraphQLSchemaConfiguration.ScalarsConfiguration(),
            [lowProvider, highProvider]
        ).types()

        then:
        resolved["Tag"].is(high)
        resolved["Date"].is(overrideDate)
    }

    void "a warning names providers of equal order that disagree on a scalar of the schema: #description"() {
        given:
        Logger log = (Logger) LoggerFactory.getLogger(GraphQLApiFactory)
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        log.addAppender(logged)
        def shared = scalar("Tag", "T")
        def providers = orders.collect { new OrderedProvider(it, [same ? shared : scalar(name, "T")]) }
        def wiring = RuntimeWiring.newRuntimeWiring()
        if (configured) {
            wiring.scalar(scalar("Tag", "CONFIGURER"))
        }

        when:
        GraphQLApiFactory.wireScalars(new SchemaParser().parse("scalar Tag type Query { tag: Tag }"),
            GraphQLApiFactory.effectiveScalars(new GraphQLSchemaConfiguration.ScalarsConfiguration(), providers),
            wiring)

        then:
        logged.list.size() == warnings
        logged.list.every { it.formattedMessage.contains(OrderedProvider.name) && it.formattedMessage.contains("'Tag'") }

        cleanup:
        log.detachAppender(logged)

        where:
        description                          | orders    | name    | same  | configured | warnings
        "equal order"                        | [1, 1]    | "Tag"   | false | false      | 1
        "different order"                    | [1, 2]    | "Tag"   | false | false      | 0
        "a tie beneath a provider that wins" | [2, 2, 1] | "Tag"   | false | false      | 0
        "the same instance"                  | [1, 1]    | "Tag"   | true  | false      | 0
        "a scalar the schema never declares" | [1, 1]    | "Other" | false | false      | 0
        "a scalar that a configurer wires"   | [1, 1]    | "Tag"   | false | true       | 0
    }

    void "a tie of providers that read a source once is warned of"() {
        given:
        Logger log = (Logger) LoggerFactory.getLogger(GraphQLApiFactory)
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        log.addAppender(logged)
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC + "Once"])

        when:
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ day }").build())
            .toCompletableFuture()
            .join()
        String used = result.getData().day == "FIRST:monday" ? FirstOnce.name : SecondOnce.name

        then:
        result.errors.isEmpty()
        logged.list.size() == 1
        logged.list[0].formattedMessage.contains(FirstOnce.name)
        logged.list[0].formattedMessage.contains(SecondOnce.name)
        logged.list[0].formattedMessage.contains("the one of " + used + " is used")

        cleanup:
        context.close()
        log.detachAppender(logged)
    }

    void "a built-in scalar that is disabled as well as renamed is not reported as renamed"() {
        when:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC + "Disabled",
            "graphql.schema.scalars.disabled": ["Date"],
            "graphql.schema.scalars.aliases.Date": "LocalDate"
        ])
        context.getBean(GraphQL)

        then: "the alias has no scalar either, so to declare it would not help"
        def e = thrown(BeanInstantiationException)
        e.message.contains("'Date'")
        !e.message.contains("renames")

        cleanup:
        context?.close()
    }

    void "RuntimeWiringConfigurer overrides GraphQLScalarProvider"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.override": "true"
        ])

        when:
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ tag }").build())
            .toCompletableFuture()
            .join()

        then:
        result.errors.isEmpty()
        result.getData() == [tag: "CONFIGURER:world"]

        cleanup:
        context.close()
    }

    void "built-in scalars can be disabled and aliased"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC + "Aliases",
            "graphql.schema.scalars.disabled": ["LocalDateTime"],
            "graphql.schema.scalars.aliases.Date": "LocalDate"
        ])

        when:
        def config = context.getBean(GraphQLSchemaConfiguration).getScalars()
        def resolved = GraphQLApiFactory.effectiveScalars(config, []).types()
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ today }").build())
            .toCompletableFuture()
            .join()

        then:
        !resolved.containsKey("LocalDateTime")
        !resolved.containsKey("Date")
        resolved.containsKey("LocalDate")
        result.errors.isEmpty()
        result.getData() == [today: "2026-12-22"]

        cleanup:
        context.close()
    }

    void "unknown built-in scalar alias fails fast"() {
        given:
        def config = new GraphQLSchemaConfiguration.ScalarsConfiguration()
        config.setAliases(["NoSuchScalar": "Alias"])

        when:
        GraphQLApiFactory.effectiveScalars(config, [])

        then:
        thrown(ConfigurationException)
    }

    void "a custom ExecutableSchemaFactory may provide the scalar that an alias renamed"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC + "Factory",
            "graphql.schema.scalars.aliases.Date": "LocalDate"
        ])

        when:
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ day }").build())
            .toCompletableFuture()
            .join()

        then:
        result.errors.isEmpty()
        result.getData() == [day: "FACTORY:monday"]

        cleanup:
        context.close()
    }

    void "a WiringFactory that extends NoopWiringFactory may provide the scalar that an alias renamed"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC + "Wiring",
            "graphql.schema.scalars.aliases.Date": "LocalDate"
        ])

        when:
        def result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("{ day }").build())
            .toCompletableFuture()
            .join()

        then:
        result.errors.isEmpty()
        result.getData() == [day: "WIRING:monday"]

        cleanup:
        context.close()
    }

    static GraphQLScalarType scalar(String name, String prefix) {
        return GraphQLScalarType.newScalar()
            .name(name)
            .coercing(new Coercing<String, String>() {
                @Override
                String serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) throws CoercingSerializeException {
                    return prefix + ":" + dataFetcherResult
                }

                @Override
                String parseValue(Object input, GraphQLContext context, Locale locale) throws CoercingParseValueException {
                    return input.toString()
                }

                @Override
                String parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) throws CoercingParseLiteralException {
                    if (input instanceof StringValue sv) {
                        return sv.getValue()
                    }
                    throw new CoercingParseLiteralException("Expected string")
                }
            })
            .build()
    }

    static final class OrderedProvider implements GraphQLScalarProvider {
        private final int order
        private final List<GraphQLScalarType> scalars

        OrderedProvider(int order, List<GraphQLScalarType> scalars) {
            this.order = order
            this.scalars = scalars
        }

        @Override
        int getOrder() {
            return order
        }

        @Override
        Collection<GraphQLScalarType> getScalars() {
            return scalars
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class TagProvider implements GraphQLScalarProvider {
        @Override
        Collection<GraphQLScalarType> getScalars() {
            return [scalar("Tag", "HI"), scalar("UnusedScalar", "UNUSED")]
        }
    }

    @Singleton
    @Requires(property = "spec.override", value = "true")
    static class TagConfigurer implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder wiring) {
            wiring.scalar(scalar("Tag", "CONFIGURER"))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                scalar Tag
                type Query {
                    tag: Tag!
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String tag() {
            return "world"
        }
    }

    /**
     * Gives its scalars the first time it is asked, as one that reads a stream does.
     */
    static abstract class OnceProvider implements GraphQLScalarProvider {
        private List<GraphQLScalarType> scalars

        OnceProvider(String prefix) {
            scalars = [scalar("Day", prefix)]
        }

        @Override
        Collection<GraphQLScalarType> getScalars() {
            def given = scalars
            scalars = []
            return given
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecOnce")
    static class FirstOnce extends OnceProvider {
        FirstOnce() {
            super("FIRST")
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecOnce")
    static class SecondOnce extends OnceProvider {
        SecondOnce() {
            super("SECOND")
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecOnce")
    static class OnceSchema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("scalar Day type Query { day: Day! }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecOnce")
    static class OnceApi {
        @Query
        String day() {
            return "monday"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecDisabled")
    static class DisabledSchema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("scalar Date type Query { day: Date! }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecDisabled")
    static class DisabledApi {
        @Query
        String day() {
            return "monday"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecFactory")
    static class FactorySchema implements TypeDefinitionRegistryConfigurer, ExecutableSchemaFactory {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                scalar Date
                type Query {
                    day: Date!
                }
            """))
        }

        @Override
        GraphQLSchema build(TypeDefinitionRegistry registry, RuntimeWiring wiring) {
            new SchemaGenerator().makeExecutableSchema(registry,
                RuntimeWiring.newRuntimeWiring(wiring).scalar(scalar("Date", "FACTORY")).build())
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecFactory")
    static class FactoryApi {
        @Query
        String day() {
            return "monday"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecWiring")
    static class WiringSchema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                scalar Date
                type Query {
                    day: Date!
                }
            """))
        }

        @Override
        void configure(RuntimeWiring.Builder wiring) {
            wiring.wiringFactory(new NoopWiringFactory() {
                @Override
                boolean providesScalar(ScalarWiringEnvironment environment) {
                    environment.scalarTypeDefinition.name == "Date"
                }

                @Override
                GraphQLScalarType getScalar(ScalarWiringEnvironment environment) {
                    scalar("Date", "WIRING")
                }
            })
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecWiring")
    static class WiringApi {
        @Query
        String day() {
            return "monday"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecAliases")
    static class AliasSchema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                scalar LocalDate
                type Query {
                    today: LocalDate!
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "GraphQLScalarProviderSpecAliases")
    static class AliasApi {
        @Query
        LocalDate today() {
            return LocalDate.of(2026, 12, 22)
        }
    }
}
