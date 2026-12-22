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
package io.micronaut.graphql.microprofile

import graphql.ExecutionResult
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.AutoCleanup
import spock.lang.Shared

import java.nio.file.Path

/**
 * The opt-in format of the errors of a request that fails validation that the MicroProfile GraphQL TCK expects.
 */
class MicroProfileLegacyValidationErrorsSpec extends CompilingSpec {

    private static final String API = '''
        package test;

        import java.time.LocalDate;
        import org.eclipse.microprofile.graphql.*;

        enum ShirtSize { S, M, L }

        @io.micronaut.core.annotation.Introspected
        class Hero {
            @NonNull
            private String name;
            private ShirtSize shirtSize;

            public String getName() { return name; }
            public void setName(String name) { this.name = name; }
            public ShirtSize getShirtSize() { return shirtSize; }
            public void setShirtSize(ShirtSize shirtSize) { this.shirtSize = shirtSize; }
        }

        @GraphQLApi
        public class Api {
            @Query
            public Hero hero() { Hero hero = new Hero(); hero.setName("Starlord"); return hero; }

            @Query
            public Integer count(int count) { return count; }

            @Query
            public String checkIn(LocalDate date) { return date.toString(); }

            @Mutation
            public Hero createHero(Hero hero) { return hero; }
        }
        '''

    @Shared
    Path api

    @Shared
    @AutoCleanup
    ApplicationContext legacy

    @Shared
    @AutoCleanup
    ApplicationContext current

    void setupSpec() {
        api = compile("test.Api", API)
        legacy = start(["graphql.microprofile.legacy-validation-errors": true], api)
        current = start([:], api)
    }

    void "without the option, a request that fails validation has today's messages and no data"() {
        when:
        ExecutionResult result = execute(current, document)

        then:
        !result.dataPresent
        !result.toSpecification().containsKey("data")
        result.errors*.message == [message]

        where:
        document                                             | message
        '{ hero { name weakness } }'                         | "Validation error (FieldUndefined@[hero/weakness]) : Field 'weakness' in type 'Hero' is undefined"
        '{ unknown }'                                        | "Validation error (FieldUndefined@[unknown]) : Field 'unknown' in type 'Query' is undefined"
        'mutation { createHero(hero: {name: null}) { name } }' | "Validation error (WrongType@[createHero]) : argument 'hero.name' with value 'NullValue{}' must not be null"
        '{ count(count: "many") }'                           | "Validation error (WrongType@[count]) : argument 'count' with value 'StringValue{value='many'}' is not a valid 'Int' - Expected an AST type of 'IntValue' but it was a 'StringValue'"
    }

    void "with the option, a request that fails validation has the messages of an older graphql-java and a data entry"() {
        when:
        ExecutionResult result = execute(legacy, document)
        Map<String, Object> specification = result.toSpecification()

        then: "the result has no data, so that the status of the response does not change"
        !result.dataPresent
        specification.containsKey("data")
        specification.data == data
        result.errors*.message == [message]
        result.errors[0].locations*.line == [1]
        specification.errors*.message == [message]

        where:
        document                                               | data              | message
        '{ hero { name weakness } }'                           | null              | "Validation error of type FieldUndefined: Field 'weakness' in type 'Hero' is undefined @ 'hero/weakness'"
        'mutation { unknown }'                                 | null              | "Validation error of type FieldUndefined: Field 'unknown' in type 'Mutation' is undefined @ 'unknown'"
        'mutation { createHero(hero: {name: null}) { name } }' | null              | "Validation error of type WrongType: argument 'hero.name' with value 'NullValue{}' must not be null @ 'createHero'"
        'mutation { createHero(hero: {}) { name } }'           | null              | "Validation error of type WrongType: argument 'hero' with value 'ObjectValue{objectFields=[]}' is missing required fields '[name]' @ 'createHero'"
        'mutation { createHero(hero: {name: "Thor", shirtSize: XL}) { name } }' | null | "Validation error of type WrongType: argument 'hero.shirtSize' with value 'EnumValue{name='XL'}' is not a valid 'ShirtSize' - Expected enum literal value not in allowable values -  'EnumValue{name='XL'}'. @ 'createHero'"
        '{ count(count: "many") }'                             | [count: null]     | "Validation error of type WrongType: argument 'count' with value 'StringValue{value='many'}' is not a valid 'Int' @ 'count'"
        'mutation { createHero(hero: 5) { name } }'            | null              | "Validation error of type WrongType: argument 'hero' with value 'IntValue{value=5}' must be an object type @ 'createHero'"
        'query($times: Int) { hero { name } }'                 | null              | "Validation error of type UnusedVariable: Unused variable 'times'"
        '{ checkIn(date: "Today") }'                           | [checkIn: null]   | "Validation error of type WrongType: argument 'date' with value 'StringValue{value='Today'}' is not a valid 'Date' @ 'checkIn'"
    }

    void "with the option, each root field with a value that is not valid is null in the data entry"() {
        when:
        ExecutionResult result = execute(legacy, '{ count(count: "many") checkIn(date: "Today") hero { weakness } }')

        then:
        result.toSpecification().data == [count: null, checkIn: null]
        result.errors*.message as Set == [
            "Validation error of type WrongType: argument 'count' with value 'StringValue{value='many'}' is not a valid 'Int' @ 'count'",
            "Validation error of type WrongType: argument 'date' with value 'StringValue{value='Today'}' is not a valid 'Date' @ 'checkIn'",
            "Validation error of type FieldUndefined: Field 'weakness' in type 'Hero' is undefined @ 'hero/weakness'"] as Set
    }

    void "with the option and error codes, a request that fails validation has a data entry and the codes"() {
        given:
        ApplicationContext context = start(["graphql.microprofile.legacy-validation-errors": true,
                                            "graphql.execution.errors.code-extension"       : true], api)

        when:
        Map<String, Object> specification = execute(context, document).toSpecification()

        then:
        specification.containsKey("data")
        specification.data == data
        specification.errors*.message == [message]
        specification.errors*.extensions*.code == ["ValidationError"]

        cleanup:
        context.close()

        where:
        document                       | data          | message
        '{ hero { name weakness } }'   | null          | "Validation error of type FieldUndefined: Field 'weakness' in type 'Hero' is undefined @ 'hero/weakness'"
        '{ count(count: "many") }'     | [count: null] | "Validation error of type WrongType: argument 'count' with value 'StringValue{value='many'}' is not a valid 'Int' @ 'count'"
    }

    void "with the option, a request that validates, or that does not parse, is answered as it is without it"() {
        expect:
        execute(legacy, document).toSpecification() == execute(current, document).toSpecification()

        where:
        document << ['{ hero { name } count(count: 3) }', '{ checkIn(date: "2020-01-12") }', '{ hero {']
    }

    private static ExecutionResult execute(ApplicationContext context, String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture().get()
    }
}
