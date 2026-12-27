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

import graphql.ExecutionResult
import graphql.GraphQLContext
import graphql.schema.CoercingSerializeException
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLJsonSerializer
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Instant

/**
 * The error of a value that a built-in scalar cannot write, which the client receives, has the
 * type of the server's value but not the value.
 */
class BuiltInScalarOutputErrorSpec extends Specification {

    static final String SECRET = "s3cret"

    static final Map<String, String> EXPECTED = [
            Long: "a Long", BigInteger: "a BigInteger", BigDecimal: "a BigDecimal", Date: "an ISO-8601 Date",
            Time: "an ISO-8601 Time", LocalDateTime: "an ISO-8601 LocalDateTime", DateTime: "an ISO-8601 DateTime"
    ]

    static final Map<String, Object> VALUES = [
            "text": SECRET,
            "long text": SECRET * 1000,
            "empty text": "",
            "entity": new Account(SECRET),
            "entity whose toString fails": new Account(null),
            "number whose toString fails": new Amount(),
            "value of another Java type": URI.create(SECRET),
            // an Instant has more years than a date and time with an offset
            "earliest instant": Instant.MIN,
            "latest instant": Instant.MAX,
            // of Java, as Groovy gives its own a simple name
            "anonymous class": Collections.enumeration([SECRET])
    ]

    static final Map<String, String> ACTUAL = [
            "text": "a String that is not one", "long text": "a String that is not one", "empty text": "a String that is not one",
            "entity": "Account", "entity whose toString fails": "Account", "number whose toString fails": "Amount",
            "value of another Java type": "URI", "earliest instant": "Instant", "latest instant": "Instant",
            "anonymous class": VALUES["anonymous class"].class.name
    ]

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": BuiltInScalarOutputErrorSpec.simpleName])

    void "the error of a #scalar that cannot write the server's #kind names its field and type, not its value"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ valid field: unwritable$scalar(kind: \"$kind\") }").build())
                .toCompletableFuture().join()

        then: "only the field fails"
        result.getData() == [valid: 7L, field: null]
        result.errors*.message == ["Can't serialize value (/field) : Expected ${EXPECTED[scalar]} but was ${ACTUAL[kind]}" as String]
        result.errors[0].path == ["field"]

        and: "nothing that a client receives has the value"
        !context.getBean(GraphQLJsonSerializer).serialize(result.toSpecification()).contains(SECRET)

        where:
        [scalar, kind] << [EXPECTED.keySet(), VALUES.keySet()].combinations()
    }

    void "the literal of a #kind that #scalar cannot write is an error without the value"() {
        when:
        BuiltInScalars.SCALARS[scalar].coercing.valueToLiteral(VALUES[kind], GraphQLContext.default, Locale.ROOT)

        then:
        def e = thrown(CoercingSerializeException)
        e.message == "Expected ${EXPECTED[scalar]} but was ${ACTUAL[kind]}"
        e.cause == null

        where:
        [scalar, kind] << [EXPECTED.keySet(), ["text", "entity"]].combinations()
    }

    static class Account {
        final String password

        Account(String password) {
            this.password = password
        }

        @Override
        String toString() {
            return "Account " + Objects.requireNonNull(password, SECRET)
        }
    }

    static class Amount extends Number {

        @Override
        int intValue() {
            return 7
        }

        @Override
        long longValue() {
            return 7
        }

        @Override
        float floatValue() {
            return 7
        }

        @Override
        double doubleValue() {
            return 7
        }

        @Override
        String toString() {
            throw new IllegalStateException(SECRET)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "BuiltInScalarOutputErrorSpec")
    static class Schema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                ${EXPECTED.keySet().collect { "scalar $it" }.join("\n")}
                type Query {
                    valid: Long
                    ${EXPECTED.keySet().collect { "unwritable$it(kind: String!): $it" }.join("\n")}
                }
                """))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query")
            EXPECTED.keySet().each { query.dataFetcher("unwritable$it", { VALUES[it.getArgument("kind")] }) }
            builder.type(query)
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "BuiltInScalarOutputErrorSpec")
    static class Api {

        @Query
        long valid() {
            return 7
        }
    }
}
