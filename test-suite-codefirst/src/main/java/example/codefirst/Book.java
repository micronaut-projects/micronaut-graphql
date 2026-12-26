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
package example.codefirst;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLDirective;
import io.micronaut.graphql.annotation.GraphQLId;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;

@Introspected
@GraphQLDescription("A published book")
@GraphQLDirective("@key(fields: \"id\")")
public record Book(@GraphQLId @NonNull String id,
                   @NonNull String title,
                   @Nullable Genre genre,
                   LocalDate published,
                   long sold,
                   @NonNull List<@NonNull String> tags) implements Media {
}
