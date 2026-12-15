/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.graphql;

import graphql.ExceptionWhileDataFetching;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The environments of the fields of an execution whose data fetchers failed, by the error that
 * GraphQL Java made of the exception, for the {@link GraphQLError} methods that take the
 * environment. The {@link OperationTypeInstrumentation} records them when the execution's
 * {@link graphql.GraphQLContext} holds this under {@link #KEY}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class FetchEnvironments implements InstrumentationState {

    /**
     * The {@link graphql.GraphQLContext} key under which the environments are recorded.
     */
    static final String KEY = FetchEnvironments.class.getName();

    private final Map<graphql.GraphQLError, DataFetchingEnvironment> environments = Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * Records the environment of a field whose data fetcher failed, for the errors that the
     * {@link GraphQLErrorMapper} resolves and so takes the environment of: those of the
     * {@link ExceptionWhileDataFetching} type. Another error, which a custom
     * {@link graphql.execution.DataFetcherExceptionHandler} may make, is reported as it is, and
     * its environment, which nothing would take, is not recorded.
     *
     * @param errors      the errors that GraphQL Java made of the exception
     * @param environment the environment of the field
     */
    void record(List<graphql.GraphQLError> errors, DataFetchingEnvironment environment) {
        for (graphql.GraphQLError error : errors) {
            if (error instanceof ExceptionWhileDataFetching) {
                environments.put(error, environment);
            }
        }
    }

    /**
     * Takes the environment of the field that an error was made for.
     *
     * @param error the error
     * @return the environment, if it was recorded
     */
    @Nullable DataFetchingEnvironment remove(graphql.GraphQLError error) {
        return environments.remove(error);
    }

    /**
     * @return the number of environments that are recorded
     */
    int size() {
        return environments.size();
    }
}
