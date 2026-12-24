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
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration;
import jakarta.inject.Singleton;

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
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Supplies the scalars of this module. It has the lowest precedence, so that a provider of higher
 * precedence that supplies a scalar of the same name wins. Between it and a provider that also has
 * {@link #LOWEST_PRECEDENCE}, which one wins is not defined. It leaves out a name that
 * {@code graphql.schema.scalars.aliases} gives to a built-in scalar, which stays that scalar.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class ExtendedScalarsProvider implements GraphQLScalarProvider {

    private static final List<GraphQLScalarType> SCALARS = List.of(
            IsoCoercing.scalar("Instant", "An ISO-8601 instant, such as 2026-12-11T10:15:30Z",
                    Instant.class, Instant::parse, Instant::toString),
            IsoCoercing.scalar("LocalDate", "An ISO-8601 date, such as 2026-12-11",
                    LocalDate.class, LocalDate::parse, LocalDate::toString),
            IsoCoercing.scalar("LocalTime", "An ISO-8601 time without an offset, such as 10:15:30",
                    LocalTime.class, LocalTime::parse, DateTimeFormatter.ISO_LOCAL_TIME::format),
            IsoCoercing.scalar("OffsetTime", "An ISO-8601 time with an offset, such as 10:15:30+01:00",
                    OffsetTime.class, OffsetTime::parse, DateTimeFormatter.ISO_OFFSET_TIME::format),
            IsoCoercing.scalar("OffsetDateTime", "An ISO-8601 date and time with an offset, such as 2026-12-11T10:15:30+01:00",
                    OffsetDateTime.class, OffsetDateTime::parse, DateTimeFormatter.ISO_OFFSET_DATE_TIME::format),
            IsoCoercing.scalar("ZonedDateTime", "An ISO-8601 date and time with an offset and a time zone, such as 2026-12-11T10:15:30+01:00[Europe/Paris]",
                    ZonedDateTime.class, ZonedDateTime::parse, DateTimeFormatter.ISO_ZONED_DATE_TIME::format),
            // toString of Year and YearMonth does not write a year as parse reads it
            IsoCoercing.scalar("YearMonth", "An ISO-8601 month of a year, such as 2026-12",
                    YearMonth.class, YearMonth::parse, DateTimeFormatter.ofPattern("uuuu-MM")::format),
            IsoCoercing.scalar("Year", "An ISO-8601 year, such as 2026",
                    Year.class, Year::parse, DateTimeFormatter.ofPattern("uuuu")::format),
            IsoCoercing.scalar("Duration", "An ISO-8601 duration of time, such as PT1H30M",
                    Duration.class, Duration::parse, Duration::toString),
            IsoCoercing.scalar("Period", "An ISO-8601 period of years, months and days, such as P1Y2M3D",
                    Period.class, Period::parse, Period::toString),
            ExtendedScalars.Json,
            ExtendedScalars.Url,
            ExtendedScalars.UUID,
            ExtendedScalars.Locale,
            ExtendedScalars.Currency,
            ExtendedScalars.PositiveInt,
            ExtendedScalars.NegativeInt,
            ExtendedScalars.NonPositiveInt,
            ExtendedScalars.NonNegativeInt,
            ExtendedScalars.PositiveFloat,
            ExtendedScalars.NegativeFloat,
            ExtendedScalars.NonPositiveFloat,
            ExtendedScalars.NonNegativeFloat);

    private final List<GraphQLScalarType> scalars;

    ExtendedScalarsProvider(GraphQLSchemaConfiguration configuration) {
        GraphQLSchemaConfiguration.ScalarsConfiguration builtIn = configuration.getScalars();
        // a provider overrides the built-in scalars, under their aliases too
        Set<String> aliases = builtIn.getAliases().entrySet().stream()
                .filter(alias -> !builtIn.getDisabled().contains(alias.getKey()))
                .map(alias -> alias.getValue().strip())
                .collect(Collectors.toSet());
        this.scalars = SCALARS.stream().filter(scalar -> !aliases.contains(scalar.getName())).toList();
    }

    @Override
    public Collection<GraphQLScalarType> getScalars() {
        return scalars;
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }
}
