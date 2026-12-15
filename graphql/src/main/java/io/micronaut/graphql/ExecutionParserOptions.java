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
package io.micronaut.graphql;

import graphql.parser.ParserOptions;
import io.micronaut.core.annotation.Internal;

/**
 * The parser options that the executor parses a document with, which the other places that parse
 * a document before it is executed, such as the validation of persisted documents, use too.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class ExecutionParserOptions {

    private ExecutionParserOptions() {
    }

    /**
     * The parser options that the limits of an execution configuration set: its maximum number of
     * tokens, which, when it is disabled, does not limit the number of tokens, rather than leave
     * GraphQL Java's default limit.
     *
     * @param configuration the execution configuration
     * @return the parser options
     */
    public static ParserOptions of(GraphQLExecutionConfiguration configuration) {
        Integer maxTokens = configuration.getLimits().getMaxTokens();
        int tokens = maxTokens == null ? Integer.MAX_VALUE : maxTokens;
        ParserOptions defaults = ParserOptions.getDefaultOperationParserOptions();
        return tokens == defaults.getMaxTokens() ? defaults : defaults.transform(b -> b.maxTokens(tokens));
    }
}
