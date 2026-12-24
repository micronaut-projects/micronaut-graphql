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

import graphql.schema.DataFetcher;
import io.micronaut.core.order.Ordered;

/**
 * Decorates the {@link DataFetcher} of each annotated resolver field once at schema build time,
 * with access to the field's schema coordinate and resolver method metadata.
 *
 * <p>Decorators run inside any {@link graphql.schema.idl.SchemaDirectiveWiring} and inside
 * access-annotation checks ({@code @Secured}, {@code @RolesAllowed}, {@code @PermitAll},
 * {@code @DenyAll}), so security enforcement always runs before custom decorators. Multiple
 * decorators are ordered via {@link Ordered}: the decorator with the lowest {@link #getOrder()}
 * wraps outermost and therefore runs first.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLFieldDecorator extends Ordered {

    /**
     * Decorates the data fetcher of an annotated resolver field.
     *
     * @param field       metadata describing the field and its resolver method
     * @param dataFetcher the underlying data fetcher
     * @return the decorated (or original) data fetcher
     */
    @SuppressWarnings("java:S1452") // the type of the value is that of the resolver method
    DataFetcher<?> decorate(GraphQLFieldDescriptor field, DataFetcher<?> dataFetcher);
}
