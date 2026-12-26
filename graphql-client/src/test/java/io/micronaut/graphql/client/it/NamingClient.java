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
package io.micronaut.graphql.client.it;

import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.serde.config.naming.SnakeCaseStrategy;
import org.jspecify.annotations.Nullable;

/**
 * A client whose classes have a naming strategy, of a service that answers with the variables it was sent.
 */
@GraphQLClient(value = "/", path = "/canned", schema = "naming.graphqls")
public interface NamingClient {

    @GraphQLOperation("query ($kind: String!, $person: PersonInput!) { value(kind: $kind, person: $person) { person { first_name nick } } }")
    Echo echo(String kind, Person person);

    /**
     * What the service was sent.
     *
     * @param person the person
     */
    @Serdeable
    record Echo(@Nullable Person person) {
    }

    /**
     * A person.
     *
     * @param firstName the name, {@code first_name} for the service
     * @param nick      another name
     */
    @Serdeable(naming = SnakeCaseStrategy.class)
    record Person(String firstName, @Nullable String nick) {
    }
}
