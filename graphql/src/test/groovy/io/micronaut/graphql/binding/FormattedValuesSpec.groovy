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
package io.micronaut.graphql.binding

import graphql.ExecutionResult
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.format.Format
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLFormatLocale
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * The value of a field whose method or property has {@code @Format} is formatted into a string,
 * and that of an argument or an input field is parsed from it.
 */
class FormattedValuesSpec extends Specification {

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": FormattedValuesSpec.simpleName])

    void "a field with @Format is formatted, as are the elements of its list, and an argument with @Format is parsed"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            {
                today
                later
                amounts
                event { day price }
                parse(day: "24/12/2023", amount: "12")
                parseAll(days: ["01/02/2003"])
                send(event: {day: "31/01/2020", price: "7 EUR"})
            }
            ''').build()).toCompletableFuture().join()

        then:
        result.errors.empty
        result.getData() == [
            today   : "16/08/2016",
            later   : "2016/08",
            amounts : ["0012", null, "0003"],
            event   : [day: "01/03/2021", price: "2 EUR"],
            parse   : "2023-12-24 12",
            parseAll: ["2003-02-01"],
            send    : "2020-01-31 7"]
    }

    void "the value that an InputValue holds is parsed from the format of its argument or its field, as that of an Optional is"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()

        then:
        result.errors*.message == errors
        result.getData() == [patch: data]

        where:
        query                                                                     | data                                       | errors
        '{ patch(patch: {price: "1.234,50"}, day: "24/12/2023") }'                | "price=1234.50 days=- names=- day=2023-12-24" | []
        '{ patch(patch: {price: "1.234", days: ["01/02/2003", null]}) }'          | "price=1234 days=[2003-02-01, null] names=- day=-" | []
        '{ patch(patch: {price: null, days: null, names: ["a"]}, day: null) }'    | "price=null days=null names=[a] day=null"  | []
        '{ patch(patch: {}) }'                                                    | "price=- days=- names=- day=-"             | []
        '{ patch(patch: {price: "1.234,5 EUR"}) }'                                | null | ["Invalid value for patch.price: '1.234,5 EUR' does not match the number format '#,##0.00'"]
        '{ patch(patch: {days: ["01/02/2003", "2003-02-01"]}) }'                  | null | ["Invalid value for patch.days[1]: Text '2003-02-01' could not be parsed at index 2"]
        '{ patch(patch: {}, day: "2023-12-24") }'                                 | null | ["Invalid value for day: Text '2023-12-24' could not be parsed at index 2"]
    }

    void "the values of an array, an Optional and a result with errors are formatted"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            { days numbers found missing partial }
            ''').build()).toCompletableFuture().join()

        then:
        result.getData() == [
            days   : ["16/08/2016", null],
            numbers: ["0012", "0003"],
            found  : "16/08/2016",
            missing: null,
            partial: ["16/08/2016"]]
        result.errors*.message == ["Not every day was found"]
    }

    void "the values of a batch are formatted one by one, those of a result with errors too"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ event { ends reminders } }")
                .build()).toCompletableFuture().join()

        then:
        result.getData() == [event: [ends: "02/03/2021", reminders: ["27/02/2021", "28/02/2021"]]]
        result.errors*.message == ["One reminder is missing"]
    }

    void "@GraphQLFormatLocale sets the locale of the format of a field, a property, an argument and an input field"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            {
                prices
                event { total }
                pay(amount: "1.234,5")
                send(event: {day: "31/01/2020", price: "7 EUR", total: "9.876,54 EUR"})
            }
            ''').build()).toCompletableFuture().join()

        then:
        result.errors.empty
        result.getData() == [
            prices: ["1.234,50", "0,10"],
            event : [total: "1.000,25 EUR"],
            pay   : "1234.5",
            send  : "2020-01-31 7 9876.54"]
    }

    void "the format and the locale of a constructor's argument format the property of its name, unless the property has its own"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            { invoice { price total due } }
            ''').build()).toCompletableFuture().join()

        then:
        result.errors.empty
        result.getData() == [invoice: [price: "1.234,50", total: "1234.50", due: "1.234,5"]]
    }

    void "a property and a field method formatted in the default locale use the default locale as it is when they are read"() {
        given:
        Locale initial = Locale.getDefault()
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        def read = { ->
            ExecutionResult result = executor.execute(GraphQLRequest.builder("{ invoice { local } localTotal }").build()).toCompletableFuture().join()
            assert result.errors.empty
            return result.getData()
        }

        when:
        Locale.setDefault(Locale.US)
        def before = read()
        Locale.setDefault(Locale.GERMANY)
        def after = read()

        then:
        before == [invoice: [local: "1,234.50"], localTotal: "1,234.50"]
        after == [invoice: [local: "1.234,50"], localTotal: "1.234,50"]

        cleanup:
        Locale.setDefault(initial)
    }

    void "a value that does not match the format of its argument is the client's error, with the message of the parse error: #query"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()

        then: "not an internal error, whose message would be hidden"
        result.errors.size() == 1
        result.errors[0].errorType == GraphQLErrorType.BAD_REQUEST
        result.errors[0].message == message
        result.errors[0].path == [field]
        result.errors[0].extensions.argument == message.substring("Invalid value for ".length(), message.indexOf(":"))
        result.getData() == [(field): null]

        where:
        query                                                         | field      | message
        '{ parse(day: "2023-12-24", amount: "1") }'                   | "parse"    | "Invalid value for day: Text '2023-12-24' could not be parsed at index 2"
        '{ parse(day: "24/12/2023", amount: "1x") }'                  | "parse"    | "Invalid value for amount: '1x' does not match the number format '#0'"
        '{ parseAll(days: ["01/02/2003", "tomorrow"]) }'              | "parseAll" | "Invalid value for days[1]: Text 'tomorrow' could not be parsed at index 0"
        '{ send(event: {day: "31/01/2020", price: "seven EUR"}) }'    | "send"     | "Invalid value for event.price: 'seven EUR' does not match the number format '0 EUR'"
        '{ small(v: "300") }'                                         | "small"    | "Invalid value for v: 300 is not a value of the type byte"
        '{ large(v: "99999999999999999999") }'                        | "large"    | "Invalid value for v: 99999999999999999999 is not a value of the type long"
        '{ whole(v: "1.5") }'                                         | "whole"    | "Invalid value for v: 1.5 is not a value of the type Integer"
        '{ integers(v: ["1.0", "1.5"]) }'                             | "integers" | "Invalid value for v[1]: 1.5 is not a value of the type BigInteger"
        '{ decimal(v: "1E400") }'                                     | "decimal"  | "Invalid value for v: 1E+400 is not a value of the type double"
    }

    void "a formatted number of more digits than the limit is refused at once: #description"() {
        when:
        long start = System.nanoTime()
        ExecutionResult result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder(query).variables([v: text]).build()).toCompletableFuture().join()

        then:
        result.errors*.message == [message]
        result.errors[0].errorType == GraphQLErrorType.BAD_REQUEST
        // a slow machine takes far less, and reading or writing all the digits far more
        Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)

        where:
        description          | query                                       | text            | message
        "many digits"        | 'query($v: String) { large(v: $v) }'        | "9" * 1_000_000 | "Invalid value for v: A number has 1016 characters at most"
        "a large integer"    | 'query($v: String) { integers(v: [$v]) }'   | "1E100000000"   | "Invalid value for v[0]: 1E+100000000 is not a value of the type BigInteger"
        "a large decimal"    | 'query($v: String) { pay(amount: $v) }'     | "1E5000"        | "Invalid value for amount: '1E5000' has more than 1000 digits"
        "a small decimal"    | 'query($v: String) { pay(amount: $v) }'     | "1E-5000"       | "Invalid value for amount: '1E-5000' has more than 1000 digits"
    }

    void "a number of more digits than the limit is not formatted: #description"() {
        when:
        FormattedValues.format(value, new FormattedValues.Formatting(AnnotationMetadata.EMPTY_METADATA, "0.00", Locale.ENGLISH), ConversionService.SHARED)

        then:
        def e = thrown(IllegalStateException)
        e.message == "Cannot format a number of more than 1000 digits"

        where:
        description                | value
        "a large decimal"          | new BigDecimal("1E5000")
        "a large negative decimal" | new BigDecimal("-1.5E5000")
        "a small decimal"          | new BigDecimal("1E-5000")
        "a decimal of many digits" | 10.0G.pow(1000) + 0.5G
        "a large integer"          | 10G ** 1000
        "an element of a list"     | [1G, new BigDecimal("1E5000")]
        "an element of an array"   | [new BigDecimal("1E5000")] as BigDecimal[]
        "an optional number"       | Optional.of(new BigDecimal("1E5000"))
    }

    void "a number of as many digits as the limit is formatted: #description"() {
        expect:
        FormattedValues.format(value, new FormattedValues.Formatting(AnnotationMetadata.EMPTY_METADATA, "0.0", Locale.ENGLISH), ConversionService.SHARED) == expected

        where:
        description         | value                     | expected
        "a decimal"         | new BigDecimal("1E1000")  | "1" + "0" * 1000 + ".0"
        "a small decimal"   | new BigDecimal("1E-1000") | "0.0"
        "an integer"        | 10G ** 999                | "1" + "0" * 999 + ".0"
        "a double"          | Double.MAX_VALUE          | "17976931348623157" + "0" * 292 + ".0"
        "an infinite value" | Double.POSITIVE_INFINITY  | "\u221E"
        "a long"            | Long.MIN_VALUE            | "-9223372036854775808.0"
    }

    void "a number of more digits than the limit is an error of its field"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder('{ today exact(v: "1E5000") }').build()).toCompletableFuture().join()

        then:
        result.getData() == [today: "16/08/2016", exact: null]
        result.errors*.path == [["exact"]]
    }

    void "a formatted number that its Java type can hold is parsed"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder('''
            {
                small(v: "-128")
                large(v: "9223372036854775807")
                whole(v: "3.0")
                integers(v: ["99999999999999999999.0"])
                decimal(v: "25E-1")
            }
            ''').build()).toCompletableFuture().join()

        then:
        result.errors.empty
        result.getData() == [small: "-128", large: "9223372036854775807", whole: "3", integers: "[99999999999999999999]", decimal: "2.5"]
    }

    @Singleton
    @Requires(property = "spec.name", value = "FormattedValuesSpec")
    static class FormatSchema implements TypeDefinitionRegistryConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                type Query {
                    today: String
                    later: String
                    amounts: [String]
                    event: Event
                    parse(day: String, amount: String): String
                    parseAll(days: [String]): [String]
                    send(event: EventInput): String
                    prices: [String]
                    pay(amount: String): String
                    invoice: Invoice
                    localTotal: String
                    small(v: String): String
                    large(v: String): String
                    whole(v: String): String
                    integers(v: [String]): String
                    decimal(v: String): String
                    exact(v: String): String
                    days: [String]
                    numbers: [String]
                    found: String
                    missing: String
                    partial: [String]
                    patch(patch: PatchInput, day: String): String
                }
                input PatchInput {
                    price: String
                    days: [String]
                    names: [String]
                }
                type Invoice {
                    price: String
                    total: String
                    due: String
                    local: String
                }
                type Event {
                    day: String
                    price: String
                    total: String
                    ends: String
                    reminders: [String]
                }
                input EventInput {
                    day: String
                    price: String
                    total: String
                }
                '''))
        }
    }

    @Introspected
    static class Event {
        @Format("dd/MM/yyyy")
        LocalDate day
        @Format("0 EUR")
        BigDecimal price
        @Format("#,##0.00 EUR")
        @GraphQLFormatLocale("de-DE")
        BigDecimal total
    }

    @Introspected
    static class Patch {
        @Format("#,##0.00")
        @GraphQLFormatLocale("de-DE")
        InputValue<BigDecimal> price
        @Format("dd/MM/yyyy")
        InputValue<List<LocalDate>> days
        InputValue<List<String>> names
    }

    /**
     * The annotations of its properties are on the constructor's arguments, as Kotlin puts those
     * of a {@code val} of a primary constructor.
     */
    @Introspected
    static class Invoice {
        private final BigDecimal price
        private final BigDecimal total
        private final BigDecimal due

        Invoice(@Format("#,##0.00") @GraphQLFormatLocale("de-DE") BigDecimal price,
                @Format("#,##0.00") @GraphQLFormatLocale("de-DE") BigDecimal total,
                @GraphQLFormatLocale("de-DE") BigDecimal due) {
            this.price = price
            this.total = total
            this.due = due
        }

        BigDecimal getPrice() {
            return price
        }

        @Format("0.00")
        @GraphQLFormatLocale("en")
        BigDecimal getTotal() {
            return total
        }

        @Format("#,##0.0")
        BigDecimal getDue() {
            return due
        }

        @Format("#,##0.00")
        BigDecimal getLocal() {
            return price
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "FormattedValuesSpec")
    static class FormatApi {

        @Query
        @Format("dd/MM/yyyy")
        LocalDate today() {
            return LocalDate.parse("2016-08-16")
        }

        @Query
        String patch(Patch patch, @Format("dd/MM/yyyy") InputValue<LocalDate> day) {
            def text = { InputValue<?> value -> value.present ? "${value.get()}" : "-" }
            return "price=${text(patch.price)} days=${text(patch.days)} names=${text(patch.names)} day=${text(day)}"
        }

        @Query
        @Format("yyyy/MM")
        CompletionStage<LocalDate> later() {
            return CompletableFuture.completedFuture(LocalDate.parse("2016-08-16"))
        }

        @Query
        @Format("0000")
        List<Integer> amounts() {
            return [12, null, 3]
        }

        @Query
        @Format("dd/MM/yyyy")
        LocalDate[] days() {
            return [LocalDate.parse("2016-08-16"), null] as LocalDate[]
        }

        @Query
        @Format("0000")
        int[] numbers() {
            return [12, 3] as int[]
        }

        @Query
        @Format("dd/MM/yyyy")
        Optional<LocalDate> found() {
            return Optional.of(LocalDate.parse("2016-08-16"))
        }

        @Query
        @Format("dd/MM/yyyy")
        Optional<LocalDate> missing() {
            return Optional.empty()
        }

        @Query
        @Format("dd/MM/yyyy")
        DataFetcherResult<List<LocalDate>> partial() {
            return DataFetcherResult.<List<LocalDate>> newResult()
                    .data([LocalDate.parse("2016-08-16")])
                    .error(GraphqlErrorBuilder.newError().message("Not every day was found").build())
                    .build()
        }

        @Field
        @Batched
        @Format("dd/MM/yyyy")
        List<LocalDate> ends(@Source List<Event> events) {
            return events.collect { it.day.plusDays(1) }
        }

        @Field
        @Batched
        @Format("dd/MM/yyyy")
        List<DataFetcherResult<List<LocalDate>>> reminders(@Source List<Event> events) {
            return events.collect {
                DataFetcherResult.<List<LocalDate>> newResult()
                        .data([it.day.minusDays(2), it.day.minusDays(1)])
                        .error(GraphqlErrorBuilder.newError().message("One reminder is missing").build())
                        .build()
            }
        }

        @Query
        Event event() {
            return new Event(day: LocalDate.parse("2021-03-01"), price: new BigDecimal("2"), total: new BigDecimal("1000.25"))
        }

        @Query
        String parse(@Format("dd/MM/yyyy") LocalDate day, @Format("#0") BigDecimal amount) {
            return day.toString() + " " + amount.toPlainString()
        }

        @Query
        List<String> parseAll(@Format("dd/MM/yyyy") List<LocalDate> days) {
            return days*.toString()
        }

        @Query
        String send(Event event) {
            return event.day.toString() + " " + event.price.toPlainString() + (event.total == null ? "" : " " + event.total.toPlainString())
        }

        @Query
        @Format("#,##0.00")
        @GraphQLFormatLocale("de-DE")
        List<BigDecimal> prices() {
            return [new BigDecimal("1234.5"), new BigDecimal("0.1")]
        }

        @Query
        @Format("#,##0.00")
        BigDecimal localTotal() {
            return new BigDecimal("1234.5")
        }

        @Query
        Invoice invoice() {
            return new Invoice(new BigDecimal("1234.5"), new BigDecimal("1234.5"), new BigDecimal("1234.5"))
        }

        @Query
        String small(@Format("0") byte v) {
            return v as String
        }

        @Query
        String large(@Format("0") long v) {
            return v as String
        }

        @Query
        String whole(@Format("0.0") @GraphQLFormatLocale("en") Integer v) {
            return v as String
        }

        @Query
        String integers(@Format("0.0") @GraphQLFormatLocale("en") List<BigInteger> v) {
            return v as String
        }

        @Query
        @Format("0.00")
        BigDecimal exact(BigDecimal v) {
            return v
        }

        @Query
        String decimal(@Format("0E0") @GraphQLFormatLocale("en") double v) {
            return v as String
        }

        @Query
        String pay(@Format("#,##0.0") @GraphQLFormatLocale("de-DE") BigDecimal amount) {
            return amount.toPlainString()
        }
    }
}
