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

import graphql.language.OperationDefinition;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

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
    private final Map<String, @Nullable Object> variables;
    private final Set<OperationDefinition.Operation> allowedOperations;

    /**
     * Default constructor.
     *
     * @param query         the query
     * @param operationName the operation name
     * @param variables     the variables
     */
    public GraphQLInvocationData(String query, @Nullable String operationName, @Nullable Map<String, @Nullable Object> variables) {
        this(query, operationName, variables, EnumSet.allOf(OperationDefinition.Operation.class));
    }

    /**
     * Constructor that limits the operation types the request may execute.
     *
     * @param query             the query
     * @param operationName     the operation name
     * @param variables         the variables
     * @param allowedOperations the operation types the request may execute
     * @since 6.0.0
     */
    public GraphQLInvocationData(String query,
                                 @Nullable String operationName,
                                 @Nullable Map<String, @Nullable Object> variables,
                                 Set<OperationDefinition.Operation> allowedOperations) {
        this.query = query;
        this.operationName = operationName;
        this.variables = variables != null ? variables : Collections.emptyMap();
        // EnumSet.copyOf rejects an empty collection that is not an EnumSet
        EnumSet<OperationDefinition.Operation> allowed = EnumSet.noneOf(OperationDefinition.Operation.class);
        allowed.addAll(allowedOperations);
        this.allowedOperations = Collections.unmodifiableSet(allowed);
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
    public Map<String, @Nullable Object> getVariables() {
        return variables;
    }

    /**
     * Returns the operation types the request may execute. A {@code GET} request may only
     * execute queries; {@link DefaultGraphQLInvocation} has GraphQL Java refuse any other
     * operation.
     *
     * @return the allowed operation types
     * @since 6.0.0
     */
    public Set<OperationDefinition.Operation> getAllowedOperations() {
        return allowedOperations;
    }
}
