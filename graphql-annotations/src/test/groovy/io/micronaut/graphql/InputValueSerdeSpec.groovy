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
package io.micronaut.graphql

import io.micronaut.context.ApplicationContext
import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.annotation.Serdeable
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class InputValueSerdeSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    @Shared
    ObjectMapper objectMapper = context.getBean(ObjectMapper)

    void "InputValue distinguishes omitted, explicit null, and value when serialized with Serde"() {
        given:
        def patch = new Patch(
            InputValue.omitted(),
            InputValue.nullValue(),
            InputValue.of("Dune"),
            InputValue.of(null)
        )

        when:
        String json = objectMapper.writeValueAsString(patch)

        then:
        json == '{"cleared":null,"title":"Dune","explicitNull":null}'
    }

    void "InputValue handles nested objects, lists, and untyped Object values"() {
        given:
        def nested = new ComplexPatch(
            InputValue.of(new Nested("desc")),
            InputValue.of(["a", null, "b"]),
            InputValue.omitted(),
            InputValue.of(42),
            InputValue.nullValue()
        )

        when:
        String json = objectMapper.writeValueAsString(nested)

        then:
        json == '{"nested":{"name":"desc"},"tags":["a",null,"b"],"dynamic":42,"dynamicNull":null}'
    }

    void "nullValue equals of(null) and differs from omitted"() {
        expect:
        InputValue.nullValue() == InputValue.of(null)
        InputValue.nullValue() != InputValue.omitted()
        InputValue.nullValue().isPresent()
        InputValue.nullValue().isNull()
        !InputValue.nullValue().isOmitted()
        InputValue.omitted().isOmitted()
        !InputValue.omitted().isPresent()
        !InputValue.omitted().isNull()
    }

    @Serdeable
    static record Patch(
        InputValue<String> omitted,
        InputValue<String> cleared,
        InputValue<String> title,
        InputValue<String> explicitNull
    ) {
    }

    @Serdeable
    static record Nested(String name) {
    }

    @Serdeable
    static record ComplexPatch(
        InputValue<Nested> nested,
        InputValue<List<String>> tags,
        InputValue<List<String>> omittedList,
        InputValue<Object> dynamic,
        InputValue<Object> dynamicNull
    ) {
    }
}
