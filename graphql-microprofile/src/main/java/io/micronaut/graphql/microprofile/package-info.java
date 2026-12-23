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
 * Maps the annotations of MicroProfile GraphQL onto those of Micronaut GraphQL when the
 * application compiles, so that a {@code @GraphQLApi} written for MicroProfile GraphQL is bound
 * by the annotation processor of Micronaut GraphQL. Put this module on the annotation processor
 * path, next to {@code micronaut-graphql-processor}.
 *
 * @since 6.0.0
 */
@Configuration
@NullMarked
@RequiresGraphQL
package io.micronaut.graphql.microprofile;

import io.micronaut.context.annotation.Configuration;
import io.micronaut.graphql.RequiresGraphQL;
import org.jspecify.annotations.NullMarked;
