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
package io.micronaut.graphql.generator;

import java.io.Serial;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Thrown when GraphQL sources cannot be processed, carrying the problems that were found.
 *
 * @since 6.0.0
 */
public final class GraphQLSourceException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient List<Problem> problems;

    /**
     * @param summary  the summary of the failure
     * @param problems the problems that were found
     */
    public GraphQLSourceException(String summary, List<Problem> problems) {
        super(summary + System.lineSeparator() + problems.stream()
            .map(Problem::format)
            .collect(Collectors.joining(System.lineSeparator())));
        this.problems = List.copyOf(problems);
    }

    /**
     * @return the problems that were found
     */
    public List<Problem> getProblems() {
        return problems;
    }
}
