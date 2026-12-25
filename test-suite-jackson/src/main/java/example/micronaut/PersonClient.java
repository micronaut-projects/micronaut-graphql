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
package example.micronaut;

import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.serde.config.naming.SnakeCaseStrategy;
import org.jspecify.annotations.Nullable;

/**
 * A client that Jackson Databind writes and reads the class of, whose naming strategy is one of
 * Micronaut Serialization.
 */
@GraphQLClient(value = "/", path = "/echo/person", schema = "person.graphqls")
public interface PersonClient {

    /**
     * @param person a person
     * @return the person, as the service was sent it
     */
    @GraphQLOperation("query ($person: PersonInput!) { echo(person: $person) { firstName } }")
    Person echo(Person person);

    /**
     * @param person a person, of a class without annotations of Micronaut Serialization
     * @return the person, as the service was sent it
     */
    @GraphQLOperation("query ($person: PersonInput!) { echo(person: $person) { firstName } }")
    PlainPerson echoPlain(PlainPerson person);

    /**
     * @param contact one of the ways to contact a person
     * @return the names of the fields that the service was sent
     */
    @GraphQLOperation("query ($contact: ContactInput!) { contact(contact: $contact) }")
    String contact(Contact contact);

    /**
     * A class that applications with either JSON mapper share.
     *
     * @param firstName {@code firstName} for Jackson Databind, and {@code first_name} for Micronaut
     *                  Serialization
     */
    @Serdeable(naming = SnakeCaseStrategy.class)
    @ReflectiveAccess
    record Person(String firstName) {
    }

    /**
     * A class for Jackson Databind only.
     *
     * @param firstName the first name
     */
    @ReflectiveAccess
    record PlainPerson(String firstName) {
    }

    /**
     * Jackson Databind leaves out the one without a value, as the inclusion is NON_EMPTY by default.
     *
     * @param email the email address, or null
     * @param phone the phone number, or null
     */
    @ReflectiveAccess
    record Contact(@Nullable String email, @Nullable String phone) {
    }
}
