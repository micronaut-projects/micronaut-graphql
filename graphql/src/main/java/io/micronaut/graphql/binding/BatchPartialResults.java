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

import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.Batched;
import org.jspecify.annotations.Nullable;

/**
 * Reads the values that a {@link Batched} method gave with the exception it failed with, such as
 * the partial results of the {@code GraphQLException} of MicroProfile GraphQL, so that each object
 * gets its own. The bean of this type, if there is one, is asked when a batch method fails.
 *
 * @since 6.0.0
 */
@Internal
@FunctionalInterface
public interface BatchPartialResults {

    /**
     * @param exception the exception of a batch method
     * @return what the method would have returned: a list of the value of each object, in their
     * order, or a map of the values by object, or {@code null} if the exception has no values
     */
    @Nullable Object read(Throwable exception);
}
