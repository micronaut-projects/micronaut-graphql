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
package io.micronaut.graphql.microprofile;

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.List;

/**
 * Replaces {@code @Dependent} of CDI with {@code @Prototype}: a new instance for each injection
 * point. A {@code @GraphQLApi} class is the exception, which MicroProfile GraphQL treats as if
 * it were a singleton: {@link #DEPENDENT} marks the class, so that
 * {@link MicroProfileGraphQLVisitor} makes it a {@code @Singleton}.
 *
 * @since 6.0.0
 */
@Internal
public final class DependentTransformer extends CdiScopeTransformer {

    /**
     * The name of the annotation that marks a class that had {@code @Dependent}, which has no
     * class: it is read by name.
     */
    static final String DEPENDENT = "io.micronaut.graphql.microprofile.Dependent";

    /**
     * The mapper.
     */
    public DependentTransformer() {
        super("Dependent", PROTOTYPE);
    }

    @Override
    public List<AnnotationValue<?>> transform(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        return List.of(AnnotationValue.builder(PROTOTYPE).build(), AnnotationValue.builder(DEPENDENT).build());
    }
}
