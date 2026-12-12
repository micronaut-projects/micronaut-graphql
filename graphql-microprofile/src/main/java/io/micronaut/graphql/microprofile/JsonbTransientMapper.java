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
import java.lang.annotation.RetentionPolicy;
import java.util.List;

/**
 * Keeps {@code @JsonbTransient} of JSON-B, which MicroProfile GraphQL reads as {@code @Ignore},
 * under a name of its own, for the {@link MicroProfileGraphQLVisitor} to read where it is placed:
 * the annotation processor of Micronaut Serialization replaces the annotations of JSON-B with its
 * own before the visitor runs. The annotation it keeps has source retention.
 *
 * @since 6.0.0
 */
@Internal
public final class JsonbTransientMapper implements NamedAnnotationMapper {

    /**
     * The name the annotation is kept under.
     */
    static final String KEPT = "io.micronaut.graphql.microprofile.JsonbTransient";

    /**
     * The mapper.
     */
    public JsonbTransientMapper() {
    }

    @Override
    public String getName() {
        return "jakarta.json.bind.annotation.JsonbTransient";
    }

    @Override
    public List<AnnotationValue<?>> map(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        return List.of(AnnotationValue.builder(KEPT, RetentionPolicy.SOURCE).build());
    }
}
