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
/**
 * Persisted documents: automatic persisted queries, and documents that the application trusts,
 * from a manifest, which a request names by an identifier instead of sending the document. They
 * are turned on by {@code graphql.persisted-documents.enabled}, or by
 * {@code graphql.persisted-documents.trusted-only}, which implies it.
 *
 * @since 6.0.0
 */
@Configuration
@NullMarked
@Requires(property = GraphQLConfiguration.ENABLED_CONFIG, notEquals = StringUtils.FALSE)
@Requires(condition = PersistedDocumentsCondition.class)
package io.micronaut.graphql.persisted;

import io.micronaut.context.annotation.Configuration;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.GraphQLConfiguration;
import org.jspecify.annotations.NullMarked;
