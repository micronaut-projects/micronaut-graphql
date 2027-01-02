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
import io.micronaut.inject.annotation.NamedAnnotationMapper;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.List;

/**
 * Maps an annotation of MicroProfile GraphQL, by its name, so that the application needs its API
 * only on the compile classpath, onto an annotation of Micronaut GraphQL, with the same value.
 *
 * @since 6.0.0
 */
@Internal
abstract class MicroProfileAnnotationMapper implements NamedAnnotationMapper {

    /**
     * The package of the annotations of MicroProfile GraphQL.
     */
    static final String PACKAGE = "org.eclipse.microprofile.graphql.";

    private final String name;
    private final Class<? extends Annotation> target;
    private final boolean withValue;

    /**
     * @param name      the simple name of the MicroProfile annotation
     * @param target    the annotation it maps onto
     * @param withValue whether its value is the target's value
     */
    MicroProfileAnnotationMapper(String name, Class<? extends Annotation> target, boolean withValue) {
        this.name = name.contains(".") ? name : PACKAGE + name;
        this.target = target;
        this.withValue = withValue;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public List<AnnotationValue<?>> map(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        String value = annotation.stringValue().orElse("");
        if (withValue && value.isEmpty() && !acceptsEmptyValue()) {
            // as MicroProfile GraphQL reads it: no value leaves the default name
            return List.of();
        }
        AnnotationValue<?> mapped = withValue && !value.isEmpty()
            ? AnnotationValue.builder(target).value(value).build()
            : AnnotationValue.builder(target).build();
        return List.of(mapped);
    }

    /**
     * @return whether the target is added when the annotation has no value
     */
    boolean acceptsEmptyValue() {
        return true;
    }
}
