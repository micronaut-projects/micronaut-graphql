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
package io.micronaut.graphql.scalars;

import io.micronaut.graphql.annotation.GraphQLScalars;

/**
 * The scalars of this module that code-first schema generation gives to Java types, which are
 * those that no built-in scalar covers. The {@code micronaut.graphql.schema.scalars} option of the
 * annotation processor and {@code @GraphQLScalar} replace a mapping of this class. If another
 * library maps the same type, choose with one of them.
 *
 * @since 6.0.0
 */
@GraphQLScalars({
    "java.net.URL=Url",
    "java.time.Duration=Duration",
    "java.time.Period=Period",
    "java.time.Year=Year",
    "java.time.YearMonth=YearMonth",
    "java.util.Currency=Currency",
    "java.util.Locale=Locale"
})
public final class ExtendedScalarsDescriptor {

    private ExtendedScalarsDescriptor() {
    }
}
