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
import io.micronaut.inject.annotation.NamedAnnotationTransformer;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.List;

/**
 * Replaces a scope of CDI, which a MicroProfile GraphQL application puts on its {@code @GraphQLApi}
 * classes and their dependencies, with the Micronaut scope that has the same lifecycle, by name,
 * so that the application needs the CDI API only on the compile classpath. The scope of CDI is
 * removed, rather than kept beside, since Micronaut would take one that is a {@code @Scope}, such
 * as {@code @Dependent}, for a scope of its own.
 *
 * @since 6.0.0
 */
@Internal
abstract class CdiScopeTransformer implements NamedAnnotationTransformer {

    /**
     * The package of the scopes of CDI.
     */
    static final String PACKAGE = "jakarta.enterprise.context.";

    /**
     * The name of {@code @Prototype} of Micronaut.
     */
    static final String PROTOTYPE = "io.micronaut.context.annotation.Prototype";

    private final String name;
    private final String target;

    /**
     * @param name   the simple name of the CDI scope
     * @param target the name of the Micronaut scope it maps onto
     */
    CdiScopeTransformer(String name, String target) {
        this.name = PACKAGE + name;
        this.target = target;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public List<AnnotationValue<?>> transform(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        return List.of(AnnotationValue.builder(target).build());
    }
}
