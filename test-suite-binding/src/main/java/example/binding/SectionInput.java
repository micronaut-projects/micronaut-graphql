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
package example.binding;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.GraphQLName;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * An input whose fields have other names in the schema than in Java.
 *
 * @param title the section's title, the input field {@code heading}
 * @param tags  its tags, the input field {@code labels}
 * @param child the section within it, the input field {@code sub}
 */
@Introspected
public record SectionInput(@GraphQLName("heading") @NotBlank String title,
                           @GraphQLName("labels") @Nullable List<@NotBlank String> tags,
                           @GraphQLName("sub") @Valid @Nullable SectionInput child) {
}
