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
package io.micronaut.graphql.generator.diff;

/**
 * The severity of a schema change for the clients of the schema.
 *
 * @since 6.0.0
 */
public enum ChangeSeverity {
    /**
     * A change that breaks existing clients, such as a removed field or a field whose type changed.
     */
    BREAKING,
    /**
     * A change that does not break queries but may break clients, such as a new enum value that an
     * exhaustive switch does not handle.
     */
    DANGEROUS,
    /**
     * A change that existing clients do not notice, such as a new field.
     */
    SAFE
}
