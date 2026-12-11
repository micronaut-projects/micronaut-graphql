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
package io.micronaut.graphql.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Resolves a {@link Field} for every object of a request in one call.
 *
 * <p>The {@link Source} parameter is a {@code List} of objects. The method returns a {@code Map}
 * from each object to its value, or a {@code List} of values in the order of the objects,
 * directly or in a {@code CompletionStage} or {@code Publisher}. A {@code DataLoader} is
 * registered for the field, so the call is made once per request, however many objects
 * the response contains.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
public @interface Batched {

    /**
     * @return the maximum number of objects per call, or 0 for no limit
     */
    int maxBatchSize() default 0;
}
