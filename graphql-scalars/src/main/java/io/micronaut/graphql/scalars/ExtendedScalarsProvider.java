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
package io.micronaut.graphql.scalars;

import graphql.scalars.ExtendedScalars;
import graphql.schema.GraphQLScalarType;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.binding.GraphQLScalarProvider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Supplies the scalars of this module. It has the lowest precedence, so that a provider of higher
 * precedence that supplies a scalar of the same name wins. Between it and a provider that also has
 * {@link #LOWEST_PRECEDENCE}, which one wins is not defined.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class ExtendedScalarsProvider implements GraphQLScalarProvider {

    private static final List<GraphQLScalarType> SCALARS = List.of(
            // toString of Year and YearMonth does not write a year as parse reads it
            IsoCoercing.scalar("YearMonth", "An ISO-8601 month of a year, such as 2026-12",
                    YearMonth.class, YearMonth::parse, DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT)::format),
            IsoCoercing.scalar("Year", "An ISO-8601 year, such as 2026",
                    Year.class, Year::parse, DateTimeFormatter.ofPattern("uuuu", Locale.ROOT)::format),
            IsoCoercing.scalar("Duration", "An ISO-8601 duration of time, such as PT1H30M",
                    Duration.class, Duration::parse, Duration::toString),
            IsoCoercing.scalar("Period", "An ISO-8601 period of years, months and days, such as P1Y2M3D",
                    Period.class, Period::parse, Period::toString),
            ExtendedScalars.Json,
            // the output errors of these two show the value
            OutputErrorCoercing.scalar("a Url", ExtendedScalars.Url),
            OutputErrorCoercing.scalar("a Currency", ExtendedScalars.Currency),
            ExtendedScalars.UUID,
            ExtendedScalars.Locale,
            ExtendedScalars.PositiveInt,
            ExtendedScalars.NegativeInt,
            ExtendedScalars.NonPositiveInt,
            ExtendedScalars.NonNegativeInt,
            ExtendedScalars.PositiveFloat,
            ExtendedScalars.NegativeFloat,
            ExtendedScalars.NonPositiveFloat,
            ExtendedScalars.NonNegativeFloat);

    @Override
    public Collection<GraphQLScalarType> getScalars() {
        return SCALARS;
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }
}
