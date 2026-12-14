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
package example.security;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import jakarta.annotation.security.RolesAllowed;

/**
 * An account, whose balance only an administrator may read.
 *
 * @param owner   the name of its owner
 * @param balance its balance
 */
@Introspected
public record Account(String owner, @Nullable Integer balance) {

    @Override
    @RolesAllowed("ADMIN")
    public @Nullable Integer balance() {
        return balance;
    }
}
