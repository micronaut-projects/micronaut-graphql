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
package io.micronaut.graphql;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/**
 * The call of the data fetcher of a field that has a timeout. A resolver tells it which pending
 * value was made for that field alone, so that the timeout may cancel it, however an
 * instrumentation wraps the value on its way. Another pending value, such as that of a data
 * loader, may be shared, and is left alone.
 */
@Internal
public final class FieldFetch {

    private static final ScopedValue<FieldFetch> CURRENT = ScopedValue.newInstance();

    private @Nullable CompletableFuture<?> own;

    /**
     * Records the value that was made for the field that is being fetched on this thread, if that
     * field has a timeout.
     *
     * @param value the value
     * @param <T>   the type of the value
     * @return the value
     */
    public static <T> CompletableFuture<T> own(CompletableFuture<T> value) {
        if (CURRENT.isBound()) {
            CURRENT.get().own = value;
        }
        return value;
    }

    @Nullable Object call(DataFetcher<?> dataFetcher, DataFetchingEnvironment environment) throws Exception {
        return ScopedValue.where(CURRENT, this).<Object, Exception>call(() -> dataFetcher.get(environment));
    }

    void cancel() {
        if (own != null) {
            own.cancel(true);
        }
    }
}
