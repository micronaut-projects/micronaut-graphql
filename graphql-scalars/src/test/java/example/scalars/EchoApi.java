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
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import org.jspecify.annotations.Nullable;

import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@GraphQLApi
@Requires(property = "spec.name", value = "ExtendedScalarsSpec")
class EchoApi {

    @Query
    Instant instant(Instant value) {
        return value;
    }

    @Query
    LocalDate localDate(LocalDate value) {
        return value;
    }

    @Query
    LocalTime localTime(LocalTime value) {
        return value;
    }

    @Query
    OffsetTime offsetTime(OffsetTime value) {
        return value;
    }

    @Query
    OffsetDateTime offsetDateTime(OffsetDateTime value) {
        return value;
    }

    @Query
    ZonedDateTime zonedDateTime(ZonedDateTime value) {
        return value;
    }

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
        return value instanceof Map ? "map" : value.getClass().getSimpleName();
    }

    @Query
    Map<String, Object> jsonObject(Map<String, Object> value) {
        return value;
    }

    @Query
    Instant stamp() {
        return Instant.parse("2026-12-11T10:15:30Z");
    }
}
