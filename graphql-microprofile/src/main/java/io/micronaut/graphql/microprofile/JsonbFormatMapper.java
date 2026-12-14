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
import io.micronaut.core.annotation.AnnotationValueBuilder;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.NamedAnnotationMapper;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.lang.annotation.RetentionPolicy;
import java.util.List;

/**
 * Keeps {@code @JsonbDateFormat} or {@code @JsonbNumberFormat} of JSON-B, which MicroProfile
 * GraphQL applies as it does {@code @DateFormat} and {@code @NumberFormat}, under a name of its
 * own, with its pattern and its locale, for {@link FormatMapping} to read where it is placed: the
 * annotation processor of Micronaut Serialization replaces the annotations of JSON-B with its own
 * before the visitors run. The annotation it keeps has source retention.
 *
 * @since 6.0.0
 */
@Internal
public abstract sealed class JsonbFormatMapper implements NamedAnnotationMapper {

    private final String name;
    private final String kept;

    private JsonbFormatMapper(String name, String kept) {
        this.name = name;
        this.kept = kept;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public List<AnnotationValue<?>> map(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        AnnotationValueBuilder<Annotation> builder = AnnotationValue.builder(kept, RetentionPolicy.SOURCE);
        annotation.stringValue().ifPresent(builder::value);
        annotation.stringValue("locale").ifPresent(locale -> builder.member("locale", locale));
        return List.of(builder.build());
    }

    /**
     * Keeps {@code @JsonbDateFormat}.
     */
    public static final class DateFormat extends JsonbFormatMapper {

        /**
         * The name the annotation is kept under.
         */
        static final String KEPT = "io.micronaut.graphql.microprofile.JsonbDateFormat";

        /**
         * The mapper.
         */
        public DateFormat() {
            super("jakarta.json.bind.annotation.JsonbDateFormat", KEPT);
        }
    }

    /**
     * Keeps {@code @JsonbNumberFormat}.
     */
    public static final class NumberFormat extends JsonbFormatMapper {

        /**
         * The name the annotation is kept under.
         */
        static final String KEPT = "io.micronaut.graphql.microprofile.JsonbNumberFormat";

        /**
         * The mapper.
         */
        public NumberFormat() {
            super("jakarta.json.bind.annotation.JsonbNumberFormat", KEPT);
        }
    }
}
