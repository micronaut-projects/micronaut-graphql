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
package io.micronaut.graphql.microprofile;

import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.Subscription;

/**
 * Maps {@code @Subscription} of SmallRye GraphQL, which MicroProfile GraphQL 2.0 does not have.
 *
 * @since 6.0.0
 */
@Internal
public final class SmallRyeSubscriptionMapper extends MicroProfileAnnotationMapper {

    /**
     * The name of the annotation.
     */
    static final String SUBSCRIPTION = "io.smallrye.graphql.api.Subscription";

    /**
     * The mapper.
     */
    public SmallRyeSubscriptionMapper() {
        super(SUBSCRIPTION, Subscription.class, true);
    }
}
