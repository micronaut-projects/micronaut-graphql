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
import io.micronaut.graphql.annotation.GraphQLName;

/**
 * Maps {@code @JsonbProperty} of JSON-B, which MicroProfile GraphQL reads as {@code @Name}. The
 * mapping happens before the annotation processor of Micronaut Serialization replaces the
 * annotations of JSON-B with its own. An element that has {@code @Name} too is named by it, as
 * MicroProfile GraphQL names it, whichever of the two it declares first: see
 * {@link NamePrecedenceVisitor}.
 *
 * @since 6.0.0
 */
@Internal
public final class JsonbPropertyMapper extends MicroProfileAnnotationMapper {

    /**
     * The mapper.
     */
    public JsonbPropertyMapper() {
        super("jakarta.json.bind.annotation.JsonbProperty", GraphQLName.class, true);
    }

    @Override
    boolean acceptsEmptyValue() {
        return false;
    }
}
