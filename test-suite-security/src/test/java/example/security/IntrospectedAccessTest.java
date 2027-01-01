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
package example.security;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.binding.PropertyAccess;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The access annotations that an introspection has, of types that the GraphQL annotation processor did not
 * check, as those of the tests. They are compared with those that reflection finds, in a native image, too.
 */
class IntrospectedAccessTest {

    @Test
    void theAnnotationOfTheGetterTakesPrecedenceOverThatOfTheType() {
        assertEquals(List.of("ADMIN"), readers(new Strongbox()));
        assertEquals(List.of("ADMIN"), readers(new Coffer()));
    }

    @Test
    void anAnnotationWithTheRuleOfTheTypeRestrictsNobodyElse() {
        assertEquals(List.of("USER"), readers(new Till()));
    }

    @Test
    void anAnnotationThatTheIntrospectionDoesNotHaveDeniesTheProperty() {
        assertEquals(List.of(), readers(new Stash()));
    }

    /**
     * @return the roles that a user may read the content with
     */
    private static List<String> readers(Object source) {
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(source.getClass());
        assertFalse(introspection.hasDeclaredAnnotation(GraphQLAccessChecked.class));
        return Stream.of("USER", "ADMIN").filter(role -> isRead(introspection, source, role)).toList();
    }

    @SuppressWarnings("unchecked")
    private static boolean isRead(BeanIntrospection<?> introspection, Object source, String role) {
        BeanProperty<Object, String> property = (BeanProperty<Object, String>) introspection.getRequiredProperty("content", String.class);
        PropertyAccess access = PropertyAccess.of(introspection, property,
                () -> PropertyAccess.isRestricted(source.getClass(), "content", null) ? PropertyAccess.denyAll() : null);
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", builder -> builder.dataFetcher("content", environment -> {
                    Object denied = access == null ? null : access.check((request, context) -> List.of(role), environment);
                    return denied == null ? property.get(source) : denied;
                }))
                .build();
        String query = "{ content }";
        ExecutionResult result = GraphQL.newGraphQL(new SchemaGenerator()
                        .makeExecutableSchema(new SchemaParser().parse("type Query { content: String }"), wiring)).build()
                .execute(ExecutionInput.newExecutionInput(query)
                        .graphQLContext(Map.of(GraphQLRequest.class, GraphQLRequest.builder(query).build())).build());
        Object content = result.<Map<String, Object>>getData().get("content");
        // a fetcher that fails gives no value either
        assertEquals(content == null ? List.of(List.of("content")) : List.of(), result.getErrors().stream().map(GraphQLError::getPath).toList());
        assertEquals(content == null ? List.of(GraphQLErrorType.FORBIDDEN) : List.of(), result.getErrors().stream().map(GraphQLError::getErrorType).toList());
        return content != null;
    }
}
