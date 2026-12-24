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

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientConfiguration;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.Optional;

/**
 * A client configuration that gives up on a response after a short time.
 */
@Requires(property = "spec.name", value = "GraphQLClientBindingSpec")
@Singleton
class ImpatientClientConfiguration extends HttpClientConfiguration {

    private final ConnectionPoolConfiguration pool = new DefaultHttpClientConfiguration.DefaultConnectionPoolConfiguration();

    ImpatientClientConfiguration() {
        setReadTimeout(Duration.ofMillis(200));
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return pool;
    }
}
