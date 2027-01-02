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

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonUnwrapped
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.Introspected
import spock.lang.Specification
import tools.jackson.databind.json.JsonMapper

import java.time.LocalDate

class InputValueJacksonSpec extends Specification {

    void "InputValue distinguishes omitted, explicit null, and value when serialized with Jackson Databind and the inclusion #inclusion"() {
        given:
        ApplicationContext context = ApplicationContext.run("jackson.serialization-inclusion": inclusion)
        JsonMapper mapper = context.getBean(JsonMapper)

        expect: "an empty string and an empty list are values"
        mapper.writeValueAsString(new Patch(InputValue.omitted(), InputValue.nullValue(), InputValue.of(""), InputValue.of([]))) ==
            '{"cleared":null,"title":"","tags":[]}'

        and: "whatever the inclusion of a property"
        mapper.writeValueAsString(new Always(InputValue.omitted(), InputValue.of(1954))) == '{"year":1954}'
        mapper.writeValueAsString(new Always(InputValue.nullValue(), InputValue.omitted())) == '{"name":null}'

        cleanup:
        context.close()

        where:
        inclusion << JsonInclude.Include.values().findAll { it in [JsonInclude.Include.ALWAYS, JsonInclude.Include.NON_NULL,
                                                                   JsonInclude.Include.NON_ABSENT, JsonInclude.Include.NON_EMPTY] }
    }

    void "the value of an InputValue is written by its own serializer, as its property declares"() {
        given:
        ApplicationContext context = ApplicationContext.run()
        JsonMapper mapper = context.getBean(JsonMapper)

        expect: "objects, lists and formats"
        mapper.writeValueAsString(new Nesting(InputValue.of(new Always(InputValue.omitted(), InputValue.of(1954))),
            InputValue.of([new Always(InputValue.of("a"), InputValue.omitted())]), InputValue.of(LocalDate.of(2026, 12, 23)))) ==
            '{"author":{"year":1954},"others":[{"name":"a"}],"day":"23/12/2026"}'

        and: "a property that is renamed as its object is unwrapped"
        mapper.writeValueAsString(new Unwrapping(new Always(InputValue.of("a"), InputValue.omitted()))) == '{"author_name":"a"}'

        and: "the elements of a list, which cannot be omitted"
        mapper.writeValueAsString([InputValue.of(1), InputValue.nullValue(), InputValue.omitted()]) == '[1,null,null]'

        cleanup:
        context.close()
    }

    void "a property is read once, as its getter may give a value only the first time, with the inclusion #inclusion"() {
        given:
        ApplicationContext context = ApplicationContext.run("jackson.serialization-inclusion": inclusion)
        JsonMapper mapper = context.getBean(JsonMapper)

        expect:
        mapper.writeValueAsString(new Draining(InputValue.of("a"))) == '{"title":"a"}'
        mapper.writeValueAsString(new Draining(InputValue.nullValue())) == '{"title":null}'
        mapper.writeValueAsString(new Draining(InputValue.omitted())) == '{}'

        and: "no InputValue is a null like any other"
        mapper.writeValueAsString(new Draining(null)) == none

        cleanup:
        context.close()

        where:
        inclusion                      || none
        JsonInclude.Include.ALWAYS     || '{"title":null}'
        JsonInclude.Include.NON_NULL   || '{}'
        JsonInclude.Include.NON_ABSENT || '{}'
        JsonInclude.Include.NON_EMPTY  || '{}'
    }

    @Introspected
    static class Draining {
        private InputValue<String> pending

        Draining(InputValue<String> pending) {
            this.pending = pending
        }

        InputValue<String> getTitle() {
            InputValue<String> value = pending
            pending = null
            return value
        }
    }

    @Introspected
    static record Patch(InputValue<String> omitted, InputValue<String> cleared, InputValue<String> title, InputValue<List<String>> tags) {
    }

    @Introspected
    @JsonInclude(JsonInclude.Include.ALWAYS)
    static record Always(InputValue<String> name, @JsonProperty("year") InputValue<Integer> born) {
    }

    @Introspected
    static record Nesting(InputValue<Always> author, InputValue<List<Always>> others,
                          @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "dd/MM/yyyy") InputValue<LocalDate> day) {
    }

    @Introspected
    static record Unwrapping(@JsonUnwrapped(prefix = "author_") Always author) {
    }
}
