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
package io.micronaut.graphql.persisted;

import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.core.annotation.Internal;

/**
 * Matches when persisted documents are turned on, or when only trusted documents may be
 * executed, which turns them on: {@code trusted-only} is never ignored. When {@code enabled} is
 * {@code false} and {@code trusted-only} is {@code true}, it matches too, so that the application
 * fails to start rather than execute any document.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class PersistedDocumentsCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context) {
        return isTrue(context, PersistedDocumentsConfiguration.ENABLED_CONFIG)
                || isTrue(context, PersistedDocumentsConfiguration.TRUSTED_ONLY_CONFIG);
    }

    private static boolean isTrue(ConditionContext<?> context, String property) {
        return context.getProperty(property, Boolean.class).orElse(false);
    }
}
