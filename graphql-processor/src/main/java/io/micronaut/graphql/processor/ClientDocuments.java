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
package io.micronaut.graphql.processor;

import graphql.language.Document;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import io.micronaut.core.annotation.Internal;

/**
 * Parses the documents of GraphQL client methods. It is apart from {@link GraphQLClientVisitor} so
 * that the visitor, which the compiler loads with every other visitor, loads without GraphQL Java:
 * the exception type of a catch clause is loaded when its class is verified, and a Groovy build may
 * have the processor, but not GraphQL Java, on its compile classpath.
 *
 * @since 6.0.0
 */
@Internal
final class ClientDocuments {

    private ClientDocuments() {
    }

    /**
     * @param document the text of a GraphQL document
     * @return the parsed document
     * @throws IllegalArgumentException with the parser's message, if the document is not valid
     */
    static Document parse(String document) {
        try {
            return Parser.parse(document);
        } catch (InvalidSyntaxException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }
}
