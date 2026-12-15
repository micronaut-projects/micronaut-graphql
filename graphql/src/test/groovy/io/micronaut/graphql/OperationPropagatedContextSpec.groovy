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

import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import spock.lang.Specification

class OperationPropagatedContextSpec extends Specification {

    void "the elements added on top of the context of an operation are taken"() {
        given:
        PropagatedContext operation = OperationPropagatedContext.start(PropagatedContext.empty().plus(new Element("request")))
        Element span = new Element("span")

        expect:
        within(operation.plus(span)) { OperationPropagatedContext.withCurrent(operation) }.allElements == operation.allElements + [span]
    }

    void "the elements of a context that is not built on that of the operation are not taken"() {
        given:
        PropagatedContext operation = OperationPropagatedContext.start(null)

        expect:
        within(PropagatedContext.empty().plus(new Element("other request"))) { OperationPropagatedContext.withCurrent(operation) }.is(operation)
    }

    void "the elements of an operation started within another are not the outer operation's, and the inner one takes its own"() {
        given: "an operation, and another one started in the context of a field of it"
        PropagatedContext outer = OperationPropagatedContext.start(PropagatedContext.empty().plus(new Element("request")))
        Element outerSpan = new Element("outer span")
        PropagatedContext inner = OperationPropagatedContext.start(outer.plus(outerSpan))
        Element innerSpan = new Element("inner span")
        PropagatedContext current = inner.plus(innerSpan)

        expect: "a data fetcher of the outer operation, run in the context of the inner one, takes none of its elements"
        within(current) { OperationPropagatedContext.withCurrent(outer) }.is(outer)

        and: "one of the inner operation takes those added on top of it"
        within(current) { OperationPropagatedContext.withCurrent(inner) }.allElements == inner.allElements + [innerSpan]
    }

    private static PropagatedContext within(PropagatedContext context, Closure<PropagatedContext> action) {
        try (PropagatedContext.Scope ignored = context.propagate()) {
            return action.call()
        }
    }

    private static final class Element implements PropagatedContextElement {
        final String name

        Element(String name) {
            this.name = name
        }

        @Override
        String toString() {
            return name
        }
    }
}
