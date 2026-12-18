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
package io.micronaut.configuration.graphql;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.Map;

/**
 * Represents the data to execute a GraphQL query.
 * <p>
 * This class should be treated as Immutable.
 *
 * @author Marcel Overdijk
 * @since 1.0
 */
public class GraphQLInvocationData {

    private final String query;
    @Nullable
    private final String operationName;
    private final Map<String, Object> variables;
    private final boolean queryOnly;

    /**
     * Default constructor.
     *
     * @param query         the query
     * @param operationName the operation name
     * @param variables     the variables
     */
    public GraphQLInvocationData(String query, @Nullable String operationName, @Nullable Map<String, Object> variables) {
        this(query, operationName, variables, false);
    }

    /**
     * Constructor that states whether only a query operation may be executed.
     *
     * @param query         the query
     * @param operationName the operation name
     * @param variables     the variables
     * @param queryOnly     whether only a query operation may be executed, as for a request received over {@code GET}
     * @since 5.2.0
     */
    public GraphQLInvocationData(String query, @Nullable String operationName, @Nullable Map<String, Object> variables, boolean queryOnly) {
        this.query = query;
        this.operationName = operationName;
        this.variables = variables != null ? variables : Collections.emptyMap();
        this.queryOnly = queryOnly;
    }

    /**
     * Returns the query.
     *
     * @return the query
     */
    public String getQuery() {
        return query;
    }

    /**
     * Returns the operation name.
     *
     * @return the operation name
     */
    @Nullable
    public String getOperationName() {
        return operationName;
    }

    /**
     * Returns the variables.
     *
     * @return the variables
     */
    public Map<String, Object> getVariables() {
        return variables;
    }

    /**
     * Returns whether only a query operation may be executed. This holds for a request received
     * over {@code GET}: a {@link GraphQLInvocation} must then not execute a mutation or
     * subscription, including one that a {@link GraphQLExecutionInputCustomizer} put in place of
     * the original query.
     *
     * @return whether only a query operation may be executed
     * @since 5.2.0
     */
    public boolean isQueryOnly() {
        return queryOnly;
    }
}
