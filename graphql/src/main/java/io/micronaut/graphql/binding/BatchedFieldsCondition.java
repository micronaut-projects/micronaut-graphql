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

import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;

/**
 * Matches when a {@link GraphQLApi} bean has a {@link Batched} method.
 *
 * @since 6.0.0
 */
@Internal
public final class BatchedFieldsCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context) {
        for (BeanDefinition<?> definition : context.getBeanContext().getBeanDefinitions(Qualifiers.byStereotype(GraphQLApi.class))) {
            if (definition.getExecutableMethods().stream().anyMatch(method -> method.hasAnnotation(Batched.class))) {
                return true;
            }
        }
        return false;
    }
}
