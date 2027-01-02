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
package io.micronaut.graphql.binding;

import graphql.ExecutionResult;
import graphql.GraphQL;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An application that names its SDL files parses them, rather than build the schema from the
 * generated class of the module, and still binds the resolver methods that the class lists.
 */
@MicronautTest
@Property(name = "graphql.schema.locations", value = "classpath:graphql/schema.graphqls")
class ExplicitLocationsTest {

    @Inject
    GraphQL graphQL;

    @Test
    void theNamedFilesAreParsed() {
        assertNotNull(graphQL.getGraphQLSchema().getQueryType().getDefinition().getSourceLocation());

        ExecutionResult result = graphQL.execute("{ books(first: 1) { title } }");

        assertTrue(result.getErrors().isEmpty(), () -> result.getErrors().toString());
        assertEquals(Map.of("books", List.of(Map.of("title", "Dune"))), result.getData());
    }
}
