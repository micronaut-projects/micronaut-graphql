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
 * OpenTelemetry spans of GraphQL operations and data fetchers, recorded when the application has
 * an {@code OpenTelemetry} bean, as Micronaut Tracing provides, unless
 * {@code graphql.tracing.enabled} is {@code false}.
 *
 * @since 6.0.0
 */
@Configuration
@NullMarked
@Requires(property = GraphQLConfiguration.ENABLED_CONFIG, notEquals = StringUtils.FALSE)
@Requires(classes = OpenTelemetry.class)
@Requires(beans = OpenTelemetry.class)
@Requires(property = GraphQLTracingConfiguration.ENABLED_CONFIG, notEquals = StringUtils.FALSE)
package io.micronaut.graphql.tracing;

import io.micronaut.context.annotation.Configuration;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.GraphQLConfiguration;
import io.opentelemetry.api.OpenTelemetry;
import org.jspecify.annotations.NullMarked;
