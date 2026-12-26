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
package example.scalars;

import graphql.schema.DataFetchingEnvironment;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@GraphQLApi
@Requires(property = "spec.name", value = "ExtendedScalarsSpec")
class EchoApi {

    static final String SECRET = "s3cret";

    private static final List<String> SCALARS = List.of("yearMonth", "year", "duration", "period", "url", "uuid",
            "locale", "currency", "positiveInt", "negativeInt", "nonPositiveInt", "nonNegativeInt", "positiveFloat",
            "negativeFloat", "nonPositiveFloat", "nonNegativeFloat");

    @Query
    YearMonth yearMonth(YearMonth value) {
        return value;
    }

    @Query
    Year year(Year value) {
        return value;
    }

    @Query
    Duration duration(Duration value) {
        return value;
    }

    @Query
    Period period(Period value) {
        return value;
    }

    @Query
    URL url(URL value) {
        return value;
    }

    @Query
    UUID uuid(UUID value) {
        return value;
    }

    // a Locale parameter is the locale of the request, so the argument is read from the environment
    @Query
    Locale locale(DataFetchingEnvironment environment) {
        return environment.getArgument("value");
    }

    @Query
    Currency currency(Currency value) {
        return value;
    }

    @Query
    Integer positiveInt(Integer value) {
        return value;
    }

    @Query
    Integer negativeInt(Integer value) {
        return value;
    }

    @Query
    Integer nonPositiveInt(Integer value) {
        return value;
    }

    @Query
    Integer nonNegativeInt(Integer value) {
        return value;
    }

    @Query
    Double positiveFloat(Double value) {
        return value;
    }

    @Query
    Double negativeFloat(Double value) {
        return value;
    }

    @Query
    Double nonPositiveFloat(Double value) {
        return value;
    }

    @Query
    Double nonNegativeFloat(Double value) {
        return value;
    }

    @Query
    @Nullable Object json(@Nullable Object value) {
        return value;
    }

    @Query
    String jsonClass(Object value) {
        return switch (value) {
            case Map<?, ?> map -> "map";
            case List<?> list -> "list";
            default -> value.getClass().getSimpleName();
        };
    }

    @Query
    @Nullable Map<String, Object> jsonObject(@Nullable Map<String, Object> value) {
        return value;
    }

    @Query
    JsonFields jsonFields(JsonFields value) {
        return value;
    }

    // each field of the result is given the same value, which its scalar cannot write
    @Query
    Map<String, Object> unwritable(String kind) {
        Object value = switch (kind) {
            case "text" -> SECRET;
            case "long text" -> SECRET.repeat(100);
            case "empty text" -> "";
            case "entity" -> new Account(SECRET);
            case "entity whose toString fails" -> new Account(null);
            case "relative URI" -> URI.create(SECRET);
            case "anonymous class" -> new Object() {
                @Override
                public String toString() {
                    return SECRET;
                }
            };
            default -> throw new IllegalArgumentException(kind);
        };
        return SCALARS.stream().collect(Collectors.toMap(name -> name, name -> value));
    }

    @Introspected
    record JsonFields(@Nullable Object any, @Nullable Map<String, Object> object) {
    }

    record Account(@Nullable String password) {

        @Override
        public String toString() {
            return "Account " + Objects.requireNonNull(password, SECRET);
        }
    }
}
