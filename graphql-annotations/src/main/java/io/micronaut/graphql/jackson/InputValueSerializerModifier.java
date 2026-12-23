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
package io.micronaut.graphql.jackson;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.InputValue;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.PropertyName;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;

import java.util.List;

/**
 * Writes an {@link InputValue} with Jackson Databind: a property whose value is omitted is left
 * out, whatever its inclusion, an explicit {@code null} is written as {@code null}, and a value as
 * the value itself.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
@Requires(classes = ValueSerializerModifier.class)
final class InputValueSerializerModifier extends ValueSerializerModifier {

    private static final long serialVersionUID = 1L;

    @Override
    public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription.Supplier beanDescription,
                                                     List<BeanPropertyWriter> properties) {
        properties.replaceAll(property -> property.getType().hasRawClass(InputValue.class) ? new PropertyWriter(property) : property);
        return properties;
    }

    @Override
    public ValueSerializer<?> modifySerializer(SerializationConfig config, BeanDescription.Supplier beanDescription,
                                               ValueSerializer<?> serializer) {
        return beanDescription.getBeanClass() == InputValue.class ? new InputValueWriter(null) : serializer;
    }

    /**
     * Writes a property unless its value is omitted. It reads the property once, as a getter may
     * give a value only the first time, so it does not leave the writing to the superclass, which
     * reads it as well.
     */
    private static final class PropertyWriter extends BeanPropertyWriter {

        private static final long serialVersionUID = 1L;

        private PropertyWriter(BeanPropertyWriter property) {
            super(property);
        }

        private PropertyWriter(BeanPropertyWriter property, PropertyName name) {
            super(property, name);
        }

        @Override
        protected BeanPropertyWriter _new(PropertyName newName) {
            return new PropertyWriter(this, newName);
        }

        @Override
        public void serializeAsProperty(Object bean, JsonGenerator generator, SerializationContext context) throws Exception {
            if (get(bean) instanceof InputValue<?> value) {
                if (!value.isOmitted() && (_suppressableValue == null || !_suppressableValue.equals(value))) {
                    generator.writeName(_name);
                    write(value, generator, context);
                }
            } else if (_nullSerializer != null
                    && (_suppressableValue == null || !context.includeFilterSuppressNulls(_suppressableValue))) {
                generator.writeName(_name);
                _nullSerializer.serialize(null, generator, context);
            }
        }

        private void write(InputValue<?> value, JsonGenerator generator, SerializationContext context) {
            ValueSerializer<Object> serializer = _serializer == null ? _dynamicSerializers.serializerFor(InputValue.class) : _serializer;
            if (serializer == null) {
                serializer = _findAndAddDynamic(_dynamicSerializers, InputValue.class, context);
            }
            if (_typeSerializer == null) {
                serializer.serialize(value, generator, context);
            } else {
                serializer.serializeWithType(value, generator, context, _typeSerializer);
            }
        }
    }

    /**
     * Writes the value itself, as the property that holds it declares, such as with a format.
     */
    private static final class InputValueWriter extends ValueSerializer<InputValue<?>> {

        private final @Nullable BeanProperty property;

        private InputValueWriter(@Nullable BeanProperty property) {
            this.property = property;
        }

        @Override
        public ValueSerializer<?> createContextual(SerializationContext context, @Nullable BeanProperty property) {
            return new InputValueWriter(property);
        }

        @Override
        public boolean isEmpty(SerializationContext context, InputValue<?> value) {
            return value.isOmitted();
        }

        @Override
        public void serialize(InputValue<?> value, JsonGenerator generator, SerializationContext context) {
            Object present = value.orElse(null);
            if (present == null) {
                generator.writeNull();
            } else {
                context.findPrimaryPropertySerializer(present.getClass(), property).serialize(present, generator, context);
            }
        }
    }
}
