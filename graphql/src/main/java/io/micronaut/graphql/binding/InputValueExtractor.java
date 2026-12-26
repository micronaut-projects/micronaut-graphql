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

import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.InputValue;
import jakarta.inject.Singleton;
import jakarta.validation.valueextraction.ExtractedValue;
import jakarta.validation.valueextraction.ValueExtractor;

/**
 * Extracts the present value of an {@link InputValue} for Jakarta Validation so constraints on
 * {@code InputValue<@NotBlank String>} and {@code InputValue<@Valid Input>} are checked when
 * present and skipped when omitted. A {@code @Valid InputValue<Input>} is not: it validates the
 * {@code InputValue}, and not the value in it.
 *
 * @since 6.0.0
 */
@Singleton
@Requires(classes = ValueExtractor.class)
final class InputValueExtractor implements ValueExtractor<InputValue<@ExtractedValue ?>> {

    @Override
    public void extractValues(InputValue<?> originalValue, ValueReceiver receiver) {
        if (originalValue.isPresent()) {
            receiver.value(null, originalValue.get());
        }
    }
}
