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
package io.micronaut.graphql.microprofile;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.graphql.binding.GraphQLScalarProvider;
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration;
import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
import jakarta.inject.Singleton;

import java.util.List;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import java.util.function.Function;

/**
 * Wires the {@code DateTime} scalar of a module that maps the scalars as MicroProfile GraphQL
 * does, with the annotation processor option
 * {@code micronaut.graphql.microprofile.scalars=microprofile}:
 * it takes and gives a {@code LocalDateTime}, which the option maps to {@code DateTime}, as an
 * ISO-8601 date and time without an offset, as well as an {@code OffsetDateTime},
 * {@code ZonedDateTime} or {@code Instant} with one. The {@code BigInteger} scalar of Micronaut
 * GraphQL, which the option maps {@code long} and {@code Long} to, already takes and gives them.
 *
 * <p>The processor writes {@value #RESOURCE} for such a module; without it, the {@code DateTime}
 * scalar of Micronaut GraphQL is left as it is. A {@link RuntimeWiringConfigurer} of the
 * application that wires a {@code DateTime} replaces this one.</p>
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = RuntimeWiringConfigurer.class)
@Requires(resources = "classpath:" + MicroProfileScalarsConfigurer.RESOURCE)
final class MicroProfileScalarsConfigurer implements RuntimeWiringConfigurer {

    /**
     * The resource that the processor writes for a module that maps the scalars as MicroProfile
     * GraphQL does: {@code GraphQLApiVisitor.MICROPROFILE_SCALARS_RESOURCE}.
     */
    static final String RESOURCE = "META-INF/micronaut/graphql/microprofile/spec-scalars";

    static final GraphQLScalarType DATE_TIME = GraphQLScalarType.newScalar()
        .name("DateTime")
        .description("An ISO-8601 date and time, with an offset, such as 2026-12-11T10:15:30Z, or without one, such as 2026-12-11T10:15:30")
        .coercing(new Coercing<Object, String>() {
            @Override
            public String serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
                return switch (dataFetcherResult) {
                    case OffsetDateTime dateTime -> write(dateTime);
                    case ZonedDateTime dateTime -> write(dateTime.toOffsetDateTime());
                    case Instant instant -> write(atUtc(instant));
                    case LocalDateTime dateTime -> write(dateTime);
                    case String text -> write(parse(text, message -> unwritable(text)));
                    default -> throw unwritable(dataFetcherResult);
                };
            }

            @Override
            public Object parseValue(Object input, GraphQLContext context, Locale locale) {
                if (input instanceof OffsetDateTime || input instanceof ZonedDateTime || input instanceof Instant
                    || input instanceof LocalDateTime) {
                    return input;
                }
                if (input instanceof String text) {
                    return parse(text, CoercingParseValueException::new);
                }
                throw new CoercingParseValueException("Expected a DateTime string but was " + describe(input));
            }

            @Override
            public Object parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                if (input instanceof StringValue text) {
                    return parse(text.getValue(), CoercingParseLiteralException::new);
                }
                throw new CoercingParseLiteralException("Expected a DateTime string but was " + describe(input));
            }

            @Override
            public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
                return new StringValue(serialize(input, context, locale));
            }
        })
        .build();

    private static final int MAX_DESCRIBED = 64;

    private final GraphQLSchemaConfiguration schemaConfiguration;
    private final List<GraphQLScalarProvider> scalarProviders;

    MicroProfileScalarsConfigurer(GraphQLSchemaConfiguration schemaConfiguration, List<GraphQLScalarProvider> scalarProviders) {
        this.schemaConfiguration = schemaConfiguration;
        this.scalarProviders = scalarProviders;
    }

    @Override
    public void configure(RuntimeWiring.Builder builder) {
        GraphQLSchemaConfiguration.ScalarsConfiguration scalars = schemaConfiguration.getScalars();
        if (scalars.getDisabled().contains("DateTime") || scalars.getAliases().containsKey("DateTime")) {
            return;
        }
        for (GraphQLScalarProvider provider : scalarProviders) {
            if (provider.getScalars().stream().anyMatch(scalar -> "DateTime".equals(scalar.getName()))) {
                return;
            }
        }
        if (!builder.build().getScalars().containsKey("DateTime")) {
            builder.scalar(DATE_TIME);
        }
    }

    @Override
    public int getOrder() {
        // last, so that a configurer, provider, or alias of the application wins over the default
        return Ordered.LOWEST_PRECEDENCE;
    }

    private static OffsetDateTime atUtc(Instant instant) {
        try {
            return instant.atOffset(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            // beyond the years that a date and time has
            throw unwritable(instant);
        }
    }

    /**
     * As the built-in scalars write it: {@code toString}, but with the seconds also when they and
     * the fraction are zero, which {@code toString} leaves out.
     */
    private static String write(TemporalAccessor value) {
        return value.get(ChronoField.SECOND_OF_MINUTE) == 0 && value.get(ChronoField.NANO_OF_SECOND) == 0
                ? DateTimeFormatter.ISO_DATE_TIME.format(value)
                : value.toString();
    }

    /**
     * @return the date and time with an offset, or else without one, as MicroProfile GraphQL maps
     * both to {@code DateTime}
     */
    private static TemporalAccessor parse(String value, Function<String, RuntimeException> error) {
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException withoutOffset) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException e) {
                String snippet = value.length() > MAX_DESCRIBED ? value.substring(0, MAX_DESCRIBED) + "..." : value;
                throw error.apply("Expected an ISO-8601 DateTime but was " + snippet);
            }
        }
    }

    /**
     * @param value the value of the server that the scalar cannot write
     * @return the error, which the client receives: it has the type of the value, but not the value
     */
    private static CoercingSerializeException unwritable(Object value) {
        String type = value.getClass().getSimpleName();
        if (type.isEmpty()) {
            // an anonymous class
            type = value.getClass().getName();
        }
        return new CoercingSerializeException("Expected an ISO-8601 DateTime but was "
                + (value instanceof String ? "a String that is not one" : type));
    }

    private static String describe(Object value) {
        String text = String.valueOf(value);
        return value.getClass().getSimpleName() + " " + (text.length() > MAX_DESCRIBED ? text.substring(0, MAX_DESCRIBED) + "..." : text);
    }
}
