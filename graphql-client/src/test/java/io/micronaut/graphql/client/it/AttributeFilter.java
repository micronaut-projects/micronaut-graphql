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
package io.micronaut.graphql.client.it;

import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.client.GraphQLClientAttributes;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.RequestFilter;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Records the operation attributes of each request.
 */
@Requires(property = "spec.name", value = "GraphQLClientAttributesSpec")
@ClientFilter
class AttributeFilter {

    final List<String> seen = new CopyOnWriteArrayList<>();

    @RequestFilter
    void record(MutableHttpRequest<?> request) {
        seen.add(request.getAttribute(GraphQLClientAttributes.OPERATION_TYPE, String.class).orElse(null) + " "
            + request.getAttribute(GraphQLClientAttributes.OPERATION_NAME, String.class).orElse(null));
    }
}
