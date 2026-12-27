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
package io.micronaut.graphql.binding

import spock.lang.Specification

class InputValueSpec extends Specification {

    void "an input value tells what was sent: #value"() {
        expect:
        value.present == present
        value.omitted == !present
        value.isNull() == isNull
        value.orElse("other") == orElse
        value.toString() == text

        where:
        value                | present | isNull | orElse  | text
        InputValue.omitted() | false   | false  | "other" | "InputValue.omitted"
        InputValue.of(null)  | true    | true   | null    | "InputValue[null]"
        InputValue.of("a")   | true    | false  | "a"     | "InputValue[a]"
    }

    void "the value is that sent, and one that was omitted has none"() {
        expect:
        InputValue.of("a").get() == "a"
        InputValue.of(null).get() == null

        when:
        InputValue.omitted().get()

        then:
        def e = thrown(NoSuchElementException)
        e.message == "The value was omitted"
    }

    void "input values are equal when the same was sent"() {
        expect:
        InputValue.of("a") == InputValue.of("a")
        InputValue.of("a").hashCode() == InputValue.of("a").hashCode()
        InputValue.of("a") != InputValue.of("b")
        InputValue.of(null) != InputValue.omitted()
        InputValue.of(null).hashCode() != InputValue.omitted().hashCode()
    }
}
