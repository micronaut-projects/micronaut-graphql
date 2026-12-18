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

import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

/**
 * A search whose fields have the default values of {@code @Bindable}, which the generated schema
 * gives the input fields, and Micronaut Serialization the properties of JSON.
 */
@Serdeable
public record BookSearch(@Bindable(defaultValue = "Dune") @Nullable String title,
                         @Bindable(defaultValue = "2") int limit,
                         @Bindable(defaultValue = "SCIFI") @Nullable Genre genre,
                         @Bindable(defaultValue = "1900-01-01") @Nullable LocalDate after) {
}
