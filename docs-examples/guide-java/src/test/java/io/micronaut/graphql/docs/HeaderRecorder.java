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
package io.micronaut.graphql.docs;

import graphql.ExecutionResult;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpRequest;
import jakarta.inject.Singleton;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * Records the headers of the last request that BookHttpTest sends, as the server receives them.
 */
@Requires(property = "spec.name", value = "BookHttpTest")
@Singleton
public class HeaderRecorder implements GraphQLInterceptor {

    static final List<String> NAMES = List.of("X-Request-Id", "Accept-Language");

    private volatile Map<String, String> headers = Map.of();

    @Override
    public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
        HttpRequest<?> httpRequest = request.getHttpRequest();
        Map<String, String> seen = new LinkedHashMap<>();
        if (httpRequest != null) {
            for (String name : NAMES) {
                httpRequest.getHeaders().findFirst(name).ifPresent(value -> seen.put(name, value));
            }
        }
        headers = seen;
        return chain.proceed(request);
    }

    public Map<String, String> headers() {
        return headers;
    }
}
