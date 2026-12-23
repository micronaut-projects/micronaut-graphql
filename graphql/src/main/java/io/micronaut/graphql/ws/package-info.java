/*
 * Copyright 2017-2020 original authors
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
 * Micronaut GraphQL web socket integration.
 *
 * @author Jeremy Grelle
 * @since 4.0
 */
@NullMarked
@Configuration
@RequiresGraphQL
@RequiresGraphQLWs
package io.micronaut.graphql.ws;

import io.micronaut.context.annotation.Configuration;
import io.micronaut.graphql.RequiresGraphQL;
import org.jspecify.annotations.NullMarked;
