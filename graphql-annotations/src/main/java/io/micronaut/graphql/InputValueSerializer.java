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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.exceptions.SerdeException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;

/**
 * Micronaut Serialization serializer for {@link InputValue}: omitted values are reported as
 * empty/absent so enclosing properties are skipped, explicit {@code null} values are encoded as
 * JSON {@code null}, and present non-null values delegate to the inner type's serializer.
 */
@Internal
@Singleton
@Requires(classes = Serializer.class)
final class InputValueSerializer implements Serializer<InputValue<@Nullable Object>> {

    @Override
    public Serializer<InputValue<@Nullable Object>> createSpecific(EncoderContext context,
                                                                   Argument<? extends InputValue<@Nullable Object>> type) throws SerdeException {
        Argument<?> valueType = type.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
        if (valueType.getType() == Object.class) {
            return this;
        }
        Serializer<?> innerSerializer = context.findSerializer(valueType).createSpecific(context, castArgument(valueType));
        return new SpecificSerializer(valueType, innerSerializer);
    }

    @Override
    public void serialize(Encoder encoder,
                          EncoderContext context,
                          Argument<? extends InputValue<@Nullable Object>> type,
                          InputValue<@Nullable Object> value) throws IOException {
        if (value.isOmitted() || value.isNull()) {
            encoder.encodeNull();
            return;
        }
        Object inner = value.get();
        if (inner == null) {
            encoder.encodeNull();
            return;
        }
        Argument<?> valueType = type.getFirstTypeVariable()
            .filter(arg -> arg.getType() != Object.class)
            .orElseGet(() -> Argument.of(inner.getClass()));
        serializeWith(encoder, context, valueType, context.findSerializer(valueType).createSpecific(context, castArgument(valueType)), inner);
    }

    @Override
    public boolean isEmpty(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
        return value == null || value.isOmitted();
    }

    @Override
    public boolean isAbsent(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
        return value == null || value.isOmitted();
    }

    @Override
    public boolean isDefault(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
        return value == null || value.isOmitted();
    }

    @SuppressWarnings("unchecked")
    private static <T> Argument<T> castArgument(Argument<?> argument) {
        return (Argument<T>) argument;
    }

    @SuppressWarnings("unchecked")
    private static <T> void serializeWith(Encoder encoder,
                                          EncoderContext context,
                                          Argument<?> valueType,
                                          Serializer<?> serializer,
                                          Object value) throws IOException {
        ((Serializer<T>) serializer).serialize(encoder, context, (Argument<? extends T>) valueType, (T) value);
    }

    private static final class SpecificSerializer implements Serializer<InputValue<@Nullable Object>> {

        private final Argument<?> valueType;
        private final Serializer<?> innerSerializer;

        private SpecificSerializer(Argument<?> valueType, Serializer<?> innerSerializer) {
            this.valueType = valueType;
            this.innerSerializer = innerSerializer;
        }

        @Override
        public void serialize(Encoder encoder,
                              EncoderContext context,
                              Argument<? extends InputValue<@Nullable Object>> type,
                              InputValue<@Nullable Object> value) throws IOException {
            if (value.isOmitted() || value.isNull()) {
                encoder.encodeNull();
                return;
            }
            Object inner = value.get();
            if (inner == null) {
                encoder.encodeNull();
                return;
            }
            serializeWith(encoder, context, valueType, innerSerializer, inner);
        }

        @Override
        public boolean isEmpty(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
            return value == null || value.isOmitted();
        }

        @Override
        public boolean isAbsent(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
            return value == null || value.isOmitted();
        }

        @Override
        public boolean isDefault(EncoderContext context, @Nullable InputValue<@Nullable Object> value) {
            return value == null || value.isOmitted();
        }
    }
}
