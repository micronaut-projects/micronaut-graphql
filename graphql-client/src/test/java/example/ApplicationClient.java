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
package example;

import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import reactor.core.publisher.Flux;

import java.util.Map;

/**
 * A client of the canned service, outside the packages of Micronaut GraphQL, as that of an
 * application is.
 */
@GraphQLClient(value = "/", path = "/canned", webSocketPath = "/canned-ws", schema = "")
public interface ApplicationClient {

    @GraphQLOperation("query ($kind: String!, $input: BookPatch) { value }")
    Map<String, Object> send(String kind, BookPatch input);

    @GraphQLOperation("subscription ($kind: String!) { value }")
    Flux<String> values(String kind);

    /**
     * An input object that tells a field to clear from one with a value.
     *
     * @param title    the title
     * @param subtitle the subtitle
     */
    @Serdeable
    record BookPatch(InputValue<String> title, InputValue<String> subtitle) {
    }
}
