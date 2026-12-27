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
import jakarta.validation.constraints.NotBlank;

/**
 * An input object whose property, and not the parameter of its constructor, has the name of the input field.
 */
@Introspected
public class NoticeInput {

    private final String text;

    public NoticeInput(String text) {
        this.text = text;
    }

    @GraphQLName(value = "text", input = "message")
    @NotBlank
    public String getText() {
        return text;
    }
}
