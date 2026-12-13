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
package io.micronaut.graphql.binding;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class InputConverterGenericsTest {

    @Test
    @SuppressWarnings("unchecked")
    void bindsGenericRecordAndBeanInputs() {
        InputConverter converter = new InputConverter(ConversionService.SHARED);
        Argument<?> arg = Argument.of(GenericBox.class, Integer.class);

        GenericBox<Integer> converted = (GenericBox<Integer>) converter.convert(Map.of("value", "42"), arg);
        GenericBox<Integer> empty = (GenericBox<Integer>) converter.convert(Map.of(), arg);

        assertEquals(Integer.valueOf(42), converted.value());
        assertNull(empty.value());
    }

    @Introspected
    record GenericBox<T>(@Nullable T value) {
    }
}
