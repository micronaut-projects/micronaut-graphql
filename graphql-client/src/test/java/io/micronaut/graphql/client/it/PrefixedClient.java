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
import io.micronaut.http.client.HttpVersionSelection.PlaintextMode;
import io.micronaut.http.client.annotation.Client;

/**
 * A client of {@code BindingApi} whose HTTP client has settings that {@code @GraphQLClient} lacks.
 */
@FirstBinding
@Client(path = "/bindings", plaintextMode = PlaintextMode.HTTP_1)
@GraphQLClient(value = "bindings", schema = "")
public interface PrefixedClient {

    @GraphQLOperation("{ seen }")
    String seen();

    @Client(path = "/bindings/elsewhere")
    @GraphQLOperation("{ seen }")
    String elsewhere();
}
