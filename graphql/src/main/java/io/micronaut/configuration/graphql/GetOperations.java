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
package io.micronaut.configuration.graphql;

import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.util.List;

/**
 * Checks that a request received over {@code GET} can only execute a query operation.
 *
 * @author Graeme Rocher
 * @since 5.2.0
 */
final class GetOperations {

    /**
     * The message reported when a {@code GET} request would execute a mutation or subscription.
     */
    static final String NOT_ALLOWED_MESSAGE =
            "Only query operations can be executed over GET, use POST to execute a mutation or subscription";

    private GetOperations() {
    }

    /**
     * Parses an operation document as GraphQL Java parses it for execution.
     *
     * @param query the GraphQL document
     * @return the parsed document
     * @throws InvalidSyntaxException if the document is not valid GraphQL
     */
    static Document parse(String query) {
        return Parser.parse(ParserEnvironment.newParserEnvironment()
                .document(query)
                .parserOptions(ParserOptions.getDefaultOperationParserOptions())
                .build());
    }

    /**
     * Whether a GET request can only execute a query operation. This fails closed: unless the
     * document holds only queries, the operation the request selects must be found without doubt,
     * so a document that GraphQL Java could resolve to a mutation or subscription is never
     * executed.
     *
     * @param document      the parsed GraphQL document
     * @param operationName the requested operation name
     * @return whether the request executes a query, or fails without executing anything
     */
    static boolean isQueryOnly(Document document, @Nullable String operationName) {
        List<OperationDefinition> operations = document.getDefinitionsOfType(OperationDefinition.class);
        if (operations.stream().allMatch(operation -> operation.getOperation() == OperationDefinition.Operation.QUERY)) {
            // whatever is selected is a query, or execution fails
            return true;
        }
        List<OperationDefinition> selected;
        if (operationName == null) {
            selected = operations;
        } else {
            selected = operations.stream()
                    .filter(operation -> operationName.equals(operation.getName()))
                    .toList();
        }
        return selected.size() == 1 && selected.getFirst().getOperation() == OperationDefinition.Operation.QUERY;
    }

    /**
     * Signals that a request received over {@code GET} would execute a mutation or subscription,
     * for example because a {@link GraphQLExecutionInputCustomizer} replaced its query. Nothing was
     * executed. {@link GraphQLController} answers it with {@code 405 Method Not Allowed}.
     */
    static final class NotAllowedException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * Default constructor.
         */
        NotAllowedException() {
            // a signal to the controller, so no stack trace is needed
            super(NOT_ALLOWED_MESSAGE, null, false, false);
        }
    }
}
