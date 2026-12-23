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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.InputValueEncoder;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Keys;
import io.micronaut.serde.KeysAwareEncoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.exceptions.SerdeException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;

/**
 * Writes the variables of an operation with Micronaut Serialization, leaving out each omitted
 * {@link io.micronaut.graphql.InputValue} of the input objects they hold. The requests are written
 * with every property included, so that the inclusion cannot tell an omitted value from a
 * {@code null}, which is sent.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
@Requires(classes = Serializer.class)
final class OperationVariablesSerializer implements Serializer<OperationVariables> {

    private static final Argument<Map<String, @Nullable Object>> VARIABLES = Argument.mapOf(String.class, Object.class);

    @Override
    public Serializer<OperationVariables> createSpecific(EncoderContext context, Argument<? extends OperationVariables> type) throws SerdeException {
        Serializer<? super Map<String, @Nullable Object>> serializer = context.findSerializer(VARIABLES).createSpecific(context, VARIABLES);
        return (encoder, encoderContext, variablesType, variables) ->
            serializer.serialize(new OmittingEncoder(encoder), encoderContext, VARIABLES, variables);
    }

    @Override
    public void serialize(Encoder encoder, EncoderContext context, Argument<? extends OperationVariables> type,
                          OperationVariables value) throws IOException {
        createSpecific(context, type).serialize(encoder, context, type, value);
    }

    /**
     * Holds each key back until its value is encoded, and drops it when the value is omitted.
     */
    private static final class OmittingEncoder implements KeysAwareEncoder, InputValueEncoder {

        private final KeysAwareEncoder delegate;
        // the key held back: a name, or one of a set of keys
        private @Nullable String key;
        private @Nullable Keys keys;
        private int keyIndex;

        private OmittingEncoder(Encoder delegate) {
            this.delegate = KeysAwareEncoder.of(delegate);
        }

        /**
         * @return the encoder to encode a value with, once the key of the value is encoded
         */
        private KeysAwareEncoder value() throws IOException {
            if (keys != null) {
                delegate.encodeKey(keys, keyIndex);
                keys = null;
            } else if (key != null) {
                delegate.encodeKey(key);
                key = null;
            }
            return delegate;
        }

        @Override
        public void encodeOmitted() throws IOException {
            if (keys == null && key == null) {
                // an element of an array
                delegate.encodeNull();
            }
            keys = null;
            key = null;
        }

        @Override
        public void encodeKey(String key) {
            this.key = key;
        }

        @Override
        public void encodeKey(Keys keys, int index) {
            this.keys = keys;
            this.keyIndex = index;
        }

        @Override
        public Encoder encodeArray(Argument<?> type) throws IOException {
            return new OmittingEncoder(value().encodeArray(type));
        }

        @Override
        public Encoder encodeObject(Argument<?> type) throws IOException {
            return new OmittingEncoder(value().encodeObject(type));
        }

        @Override
        public void finishStructure() throws IOException {
            delegate.finishStructure();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public void encodeString(String value) throws IOException {
            value().encodeString(value);
        }

        @Override
        public void encodeBoolean(boolean value) throws IOException {
            value().encodeBoolean(value);
        }

        @Override
        public void encodeByte(byte value) throws IOException {
            value().encodeByte(value);
        }

        @Override
        public void encodeShort(short value) throws IOException {
            value().encodeShort(value);
        }

        @Override
        public void encodeChar(char value) throws IOException {
            value().encodeChar(value);
        }

        @Override
        public void encodeInt(int value) throws IOException {
            value().encodeInt(value);
        }

        @Override
        public void encodeLong(long value) throws IOException {
            value().encodeLong(value);
        }

        @Override
        public void encodeFloat(float value) throws IOException {
            value().encodeFloat(value);
        }

        @Override
        public void encodeDouble(double value) throws IOException {
            value().encodeDouble(value);
        }

        @Override
        public void encodeBigInteger(BigInteger value) throws IOException {
            value().encodeBigInteger(value);
        }

        @Override
        public void encodeBigDecimal(BigDecimal value) throws IOException {
            value().encodeBigDecimal(value);
        }

        @Override
        public void encodeBinary(byte[] data) throws IOException {
            value().encodeBinary(data);
        }

        @Override
        public void encodeNull() throws IOException {
            value().encodeNull();
        }

        @Override
        public String currentPath() {
            return delegate.currentPath();
        }
    }
}
