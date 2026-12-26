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

import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.graphql.annotation.GraphQLDirectives;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;

/**
 * Warns of the annotations of a {@link io.micronaut.graphql.annotation.GraphQLApi} class that
 * are for an element of the schema, such as its name, its description or its scalar, which the class
 * is not: its methods are the fields of the schema, and have annotations of their own.
 *
 * @since 6.0.0
 */
final class ApiClassAnnotations {

    /**
     * The annotations of MicroProfile GraphQL that its mappers map onto those of Micronaut GraphQL.
     */
    private static final String MICROPROFILE_DESCRIPTION = "org.eclipse.microprofile.graphql.Description";
    private static final String MICROPROFILE_NAME = "org.eclipse.microprofile.graphql.Name";

    private ApiClassAnnotations() {
    }

    /**
     * @param api     a {@code @GraphQLApi} class that is not a type of the schema as well
     * @param context the visitor context
     */
    static void warn(ClassElement api, VisitorContext context) {
        if (api.hasDeclaredAnnotation(GraphQLDescription.class)) {
            String annotation = api.hasDeclaredAnnotation(MICROPROFILE_DESCRIPTION) ? "@Description" : "@GraphQLDescription";
            warn(annotation, "Put it on the methods whose fields it describes", api, context);
        }
        if (api.hasDeclaredAnnotation(GraphQLDirective.class) || api.hasDeclaredAnnotation(GraphQLDirectives.class)) {
            warn("@GraphQLDirective", "Put it on the methods whose fields it applies to", api, context);
        }
        if (api.hasDeclaredAnnotation(GraphQLScalar.class)) {
            warn("@GraphQLScalar", "Put it on the methods whose values it maps to the scalar", api, context);
        }
        if (api.hasDeclaredAnnotation(MICROPROFILE_NAME)) {
            warn("@Name", "Put it on the methods whose fields it names", api, context);
        } else if (api.hasDeclaredAnnotation(GraphQLName.class)) {
            // a method is not named by @GraphQLName either
            warn("@GraphQLName", "Name a field in the @Query, @Mutation, @Subscription or @Field of its method", api, context);
        }
    }

    private static void warn(String annotation, String advice, ClassElement api, VisitorContext context) {
        context.warn(annotation + " on the @GraphQLApi class " + api.getName() + " has no effect, as the class is not a type of"
                + " the GraphQL schema. " + advice, api);
    }
}
