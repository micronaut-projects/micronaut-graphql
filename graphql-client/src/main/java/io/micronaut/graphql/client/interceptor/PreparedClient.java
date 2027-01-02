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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * What the GraphQL processor compiled a GraphQL client with. The processor adds it to the client;
 * it is not for applications to use.
 *
 * @since 6.0.0
 */
@Internal
@Documented
@Retention(RUNTIME)
@Target(ElementType.TYPE)
public @interface PreparedClient {

    /**
     * @return SHA-256 hex digest of the schema that the documents of the client were validated against:
     * that of the digests of its files, sorted and joined by line feeds. Development mode finds by it
     * that the schema changed since.
     */
    String schemaSha256();
}
