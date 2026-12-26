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

// tag::imports[]
import graphql.ExecutionResult;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;

import java.util.Map;
import java.util.concurrent.CompletionStage;
// end::imports[]

@Requires(property = "spec.name", value = "TenantInterceptorTest")
// tag::clazz[]
@Singleton
public class TenantInterceptor implements GraphQLInterceptor {

    @Override
    public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
        Object tenant = request.getExtensions().get("tenant");
        if (tenant == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "A tenant is required");
        }
        request.configureExecutionInput(input -> input.graphQLContext(Map.of("tenant", tenant)));
        return chain.proceed(request);
    }
}
// end::clazz[]
