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

import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import jakarta.annotation.security.RolesAllowed;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Lists the ledgers, with a field that is resolved for all of them at once.
 */
@GraphQLApi
public class LedgerApi {

    /**
     * @return the ledgers
     */
    @Query
    public List<Ledger> ledgers() {
        return List.of(new Ledger("sales", "eve"), new Ledger("costs", "mallory"));
    }

    /**
     * @param ledgers the ledgers
     * @return the total of each
     */
    @Field
    @Batched
    @RolesAllowed("ADMIN")
    public List<@Nullable Integer> total(@Source List<Ledger> ledgers) {
        return ledgers.stream().map(ledger -> ledger.title().length()).toList();
    }
}
