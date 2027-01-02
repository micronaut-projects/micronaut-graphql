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
package example.observability;

import graphql.ExecutionResult;
import graphql.GraphqlErrorBuilder;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Refuses the requests that have the {@value #REFUSE} or {@value #REFUSE_WITH_STATUS}
 * extension, without executing them, and
 * passes on a request of its own, built from the document of one that has the {@value #REBUILD}
 * extension.
 */
@Singleton
public class RefusingInterceptor implements GraphQLInterceptor {

    /**
     * The extension of the requests that are refused.
     */
    public static final String REFUSE = "refuse";

    /**
     * The extension of the requests that are refused with an exception.
     */
    public static final String REFUSE_WITH_STATUS = "refuseWithStatus";

    /**
     * The extension of the requests that are passed on as a request of the interceptor's own.
     */
    public static final String REBUILD = "rebuild";

    @Override
    public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
        if (request.getExtensions().containsKey(REFUSE)) {
            return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                    .addError(GraphqlErrorBuilder.newError().message("Refused").errorType(GraphQLErrorType.FORBIDDEN).build())
                    .build());
        }
        if (request.getExtensions().containsKey(REFUSE_WITH_STATUS)) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "Refused");
        }
        if (request.getExtensions().containsKey(REBUILD)) {
            return chain.proceed(GraphQLRequest.builder(request.getDocument())
                    .operationName(request.getOperationName())
                    .variables(request.getVariables())
                    .build());
        }
        return chain.proceed(request);
    }
}
