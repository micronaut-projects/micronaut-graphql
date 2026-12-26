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
package io.micronaut.graphql.incremental

import org.gradle.testkit.runner.TaskOutcome

/**
 * With kapt no method of a Kotlin class takes annotations from an interface: javac does not see
 * every method that Kotlin implements, as for a {@code List<T>} parameter. The build fails for a
 * class that may expect it to, whether javac sees what it implements or not. KSP takes them. The
 * modules are code-first, in which nothing else would tell that a field is missing.
 */
class KotlinHiddenContractSpec extends AbstractSampleSpec {

    void sample(String tool) {
        settings()
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            kotlin.compiler.execution.strategy=in-process
            """)
        boolean ksp = tool == "ksp"
        file("build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}'
                id '${ksp ? "com.google.devtools.ksp" : "org.jetbrains.kotlin.kapt"}' version '${ksp ? kspVersion() : kotlinVersion()}'
            }
            dependencies {
                ${tool} ${files(ksp ? "ksp" : "processor")}
                implementation ${files("compile")}
                implementation ${files("runtime")}
            }
            ${ksp ? "ksp" : "kapt { arguments"} { arg('micronaut.graphql.schema.mode', 'code-first') }${ksp ? "" : " }"}
            """)
    }

    /**
     * @param repeated the annotations that the methods that implement a contract declare themselves
     * @param secured  the access annotation that they declare besides
     * @param getter   the annotations of a property that implements a getter of a contract
     */
    void sources(String repeated, String secured = "", String getter = "") {
        file("src/main/kotlin/app/Api.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            interface Listed<T> {
                @Query fun listed(ids: List<T>): String
            }

            interface Matched {
                @Query fun matched(ids: List<String>): String
            }

            interface Primitive<T> {
                @Query fun primitive(id: T): String
            }

            interface Suspended {
                @Query suspend fun suspended(id: String): String
            }

            interface ByDefault {
                @Query fun byDefault(id: String): String = id
            }

            interface Property {
                @get:Query val property: String
            }

            interface InBase<T> {
                @Query fun inBase(ids: List<T>): String
            }

            // a rule that javac does not tell the class of, and a contract that has none
            interface Weak {
                @Query fun weak(ids: List<String>): String
            }

            interface Admin<T> {
                @Secured("ADMIN") fun weak(ids: List<T>): String
            }

            interface Beside<T> {
                @Query fun beside(ids: List<T>): String
            }

            interface Described<T> {
                @Query fun described(ids: List<T>): String
            }

            interface Generic<T> {
                @Query fun redeclared(ids: List<T>): String
            }

            interface Redeclared : Generic<String> {
                @Query override fun redeclared(ids: List<String>): String
            }

            @GraphQLApi
            open class ListedApi : Listed<String> {
                ${repeated}
                override fun listed(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class MatchedApi : Matched {
                ${repeated}
                override fun matched(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class PrimitiveApi : Primitive<Int> {
                ${repeated}
                override fun primitive(id: Int): String = ""
            }

            @GraphQLApi
            open class SuspendedApi : Suspended {
                ${repeated}
                override suspend fun suspended(id: String): String = id
            }

            @GraphQLApi
            open class ByDefaultApi : ByDefault {
                ${repeated}
                override fun byDefault(id: String): String = id
            }

            @GraphQLApi
            open class PropertyApi : Property {
                ${getter}
                override val property: String = ""
            }

            open class PlainBase {
                ${repeated}
                fun inBase(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class BaseApi : PlainBase(), InBase<String>

            @Secured("isAnonymous()")
            @GraphQLApi
            open class WeakApi : Weak, Admin<String> {
                ${repeated} ${secured}
                override fun weak(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class BesideApi : Beside<String> {
                ${repeated}
                override fun beside(ids: List<String>): String = ""

                @Query("besideOther")
                open fun beside(id: Int): String = ""
            }

            interface Counted<T> {
                @Query fun counted(ids: List<T>): String
            }

            interface Uncounted {
                fun counted(): String
            }

            @GraphQLApi
            open class CountedApi : Counted<String>, Uncounted {
                ${repeated}
                override fun counted(ids: List<String>): String = ""

                override fun counted(): String = ""
            }

            @GraphQLApi
            open class DescribedApi : Described<String> {
                ${repeated}
                @GraphQLDescription("Described")
                override fun described(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class RedeclaredApi : Redeclared {
                ${repeated}
                override fun redeclared(ids: List<String>): String = ""
            }
            """)
    }

    // what repeating annotations does not help: kapt leaves out a method with a mangled name
    void unrepeatable() {
        file("src/main/kotlin/app/ValueApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @JvmInline
            value class Id(val value: String)

            interface Value<T> {
                @Query fun value(id: T): String
            }

            // javac does not match the override of this default method, and takes an annotated one for a second resolver
            interface Unmatched<T> {
                @Query fun unmatched(ids: List<T>): String = ""
            }

            @GraphQLApi
            open class UnmatchedApi : Unmatched<String> {
                override fun unmatched(ids: List<String>): String = ""
            }

            // nor does it if an abstract class, which can leave a method to Micronaut, implements the method
            interface Partly<T> {
                @Query fun partly(ids: List<T>): String
            }

            @GraphQLApi
            abstract class PartlyApi : Partly<String> {
                override fun partly(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class ValueApi : Value<Id> {
                override fun value(id: Id): String = id.value

                open fun value(): String = ""
            }

            // a method with another number of parameters does not tell that the class implements the contract
            interface Unvalued {
                fun value(): String
            }

            @GraphQLApi
            abstract class AbstractValueApi : Value<Id>, Unvalued {
                override fun value(id: Id): String = id.value

                override fun value(): String = ""
            }

            @GraphQLApi
            open class AnnotatedValueApi : Value<Id>, Unvalued {
                override fun value(id: Id): String = id.value

                @Query("unvalued") override fun value(): String = ""
            }

            interface SuspendedValue<T> {
                @Query suspend fun suspendedValue(): T
            }

            @GraphQLApi
            abstract class SuspendedValueApi : SuspendedValue<Id> {
                override suspend fun suspendedValue(): Id = Id("")
            }

            interface BelowBase<T> {
                @Query fun belowBase(ids: List<T>): String
            }

            interface BesideBase {
                fun belowBase(): String
            }

            open class UnannotatedBase {
                fun belowBase(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class BelowBaseApi : UnannotatedBase(), BelowBase<String>, BesideBase {
                override fun belowBase(): String = ""
            }
            """)
    }

    // nothing here expects anything of an interface; Kotlin writes the annotations of the interface
    // on a method that delegates, so that it has them itself
    void decided() {
        file("src/main/kotlin/app/DecidedApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            interface Decided {
                @Query fun own(): String

                @Query fun ignored(): String

                @Query fun inherited(): String = ""
            }

            @GraphQLApi
            open class DecidedApi : Decided {
                @Query
                override fun own(): String = ""

                @GraphQLIgnore
                override fun ignored(): String = ""
            }

            interface Delegated {
                @Query fun delegated(): String
            }

            class Delegate : Delegated {
                override fun delegated(): String = ""
            }

            @GraphQLApi
            open class DelegatedApi : Delegated by Delegate()

            // javac matches each method, and the one without annotations implements no contract
            interface Overloaded<T> {
                @Query fun overloaded(id: String): String

                @Query fun typed(id: T): String

                @Query suspend fun suspending(id: String): String

                @Query fun defaulted(id: String): String = ""

                @Query fun optional(limit: Int?): String
            }

            interface Overloads {
                fun overloaded(id: Int): String

                fun typed(id: Int): String

                suspend fun suspending(id: Int): String

                fun defaulted(id: Int): String

                fun optional(limit: Int): String
            }

            @GraphQLApi
            open class OverloadedApi : Overloaded<String>, Overloads {
                @Query override fun overloaded(id: String): String = ""

                override fun overloaded(id: Int): String = ""

                @Query override fun typed(id: String): String = ""

                override fun typed(id: Int): String = ""

                @Query override suspend fun suspending(id: String): String = ""

                override suspend fun suspending(id: Int): String = ""

                @Query override fun defaulted(id: String): String = ""

                override fun defaulted(id: Int): String = ""

                @Query override fun optional(limit: Int?): String = ""

                override fun optional(limit: Int): String = ""
            }

            @JvmInline
            value class BookKey(val value: String)

            interface ById<T> {
                @Query fun byId(id: T): String

                @Query fun byIds(id: T, others: List<T>): String

                @Query fun by(id: T): String
            }

            // kapt hides the methods with a value class, which implement no contract, as their names are mangled
            @GraphQLApi
            open class ByIdApi : ById<Long> {
                @Query override fun byId(id: Long): String = ""

                fun byId(key: BookKey): String = ""

                private fun byId(key: BookKey, other: BookKey): String = ""

                @Query override fun byIds(id: Long, others: List<Long>): String = ""

                fun byIds(key: BookKey): String = ""

                @Query override fun by(id: Long): String = ""

                fun `by-key`(id: Long): String = ""
            }

            open class OverloadedBase : OverloadedInBase {
                @Query override fun overloadedInBase(id: String): String = ""
            }

            // javac does not tell that the other method implements no contract
            @GraphQLApi
            open class IgnoringApi : OverloadedBase(), OverloadInBase {
                @GraphQLIgnore override fun overloadedInBase(id: Int): String = ""
            }

            interface OverloadedInBase {
                @Query fun overloadedInBase(id: String): String
            }

            interface OverloadInBase {
                fun overloadedInBase(id: Int): String
            }

            interface Partial {
                @Query fun implemented(): String

                @Query fun missing(): String
            }

            interface Skipped {
                @Query fun skipped(id: String): String
            }

            interface Unskipped {
                fun skipped(): String
            }

            // nor does an override with another number of parameters implement it
            @GraphQLApi
            abstract class SkippedApi : Skipped, Unskipped {
                override fun skipped(): String = ""
            }

            @JvmInline
            value class Key(val value: String)

            interface Unkeyed {
                @Query fun unkeyed(id: String): String
            }

            // nor does a method that kapt hides, if the contract has no type variable for its value class
            @GraphQLApi
            abstract class UnkeyedApi : Unkeyed {
                fun unkeyed(key: Key): String = key.value
            }

            interface Numbers<T> {
                @Query fun numbers(ids: List<T>): String

                @Query suspend fun suspendedNumbers(ids: List<T>): String

                @Query fun variableNumbers(vararg ids: T): String

                @Query fun defaultNumbers(id: String): String = ""
            }

            interface OtherNumbers {
                fun numbers(): String

                suspend fun suspendedNumbers(): String

                fun variableNumbers(): String

                fun defaultNumbers(): String
            }

            // javac does not match each method of the contract, but no other one has its number of parameters
            @GraphQLApi
            open class NumbersApi : Numbers<String>, OtherNumbers {
                @Query override fun numbers(ids: List<String>): String = ""

                override fun numbers(): String = ""

                @Query override suspend fun suspendedNumbers(ids: List<String>): String = ""

                override suspend fun suspendedNumbers(): String = ""

                @Query override fun variableNumbers(vararg ids: String): String = ""

                override fun variableNumbers(): String = ""

                override fun defaultNumbers(): String = ""
            }

            // an abstract class need not implement what Micronaut may
            @GraphQLApi
            abstract class PartialApi : Partial {
                @Query override fun implemented(): String = ""
            }
            """)
    }

    // an annotated overload does not tell that the other one implements no contract
    void overloads() {
        file("src/main/kotlin/app/OverloadApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            interface One {
                @Query fun first(id: String): String
            }

            interface Two {
                @Query("second") fun first(id: Int): String
            }

            // javac matches only the first one
            @GraphQLApi
            open class BothApi : One, Two {
                @Query override fun first(id: String): String = ""

                override fun first(id: Int): String = ""
            }

            interface Same<T> {
                @Query suspend fun suspendedSame(ids: List<T>): String

                @Query fun String.extendedSame(ids: List<T>): String

                @Query fun variableSame(vararg ids: T): String
            }

            interface Less {
                suspend fun suspendedSame(): String

                fun extendedSame(ids: List<String>): String

                fun variableSame(): String
            }

            // the continuation, the receiver and the array count as parameters, of both methods
            @GraphQLApi
            open class SameApi : Same<String>, Less {
                override suspend fun suspendedSame(ids: List<String>): String = ""

                override suspend fun suspendedSame(): String = ""

                override fun String.extendedSame(ids: List<String>): String = ""

                override fun extendedSame(ids: List<String>): String = ""

                override fun variableSame(vararg ids: String): String = ""

                override fun variableSame(): String = ""
            }

            interface HiddenList<T> {
                @Query fun hidden(ids: List<T>): String
            }

            interface Shown {
                @Query("shown") fun hidden(id: String): String
            }

            @GraphQLApi
            open class HiddenApi : HiddenList<String>, Shown {
                @Query("shown") override fun hidden(id: String): String = ""

                override fun hidden(ids: List<String>): String = ""
            }

            interface Boxed<T> {
                @Query fun boxed(id: T): String
            }

            interface Boxes {
                fun boxed(id: Int?): String

                fun boxed(id: Int): String
            }

            // javac matches the contract to the method of Int?, and Kotlin to that of Int
            @GraphQLApi
            open class BoxedApi : Boxed<Int>, Boxes {
                @Query("other") override fun boxed(id: Int?): String = ""

                override fun boxed(id: Int): String = ""
            }

            interface Ruled {
                @Query fun ruled(ids: List<String>): String

                fun ruled(id: Int): String
            }

            interface Rule<T> {
                @Secured("ADMIN") fun ruled(ids: List<T>): String
            }

            // the annotated method loses the rule
            @Secured("isAnonymous()")
            @GraphQLApi
            open class RuledApi : Ruled, Rule<String> {
                @Query override fun ruled(ids: List<String>): String = ""

                override fun ruled(id: Int): String = ""
            }

            interface Inherited<T> {
                @Query fun again(ids: List<T>): String
            }

            interface Again {
                fun again(ids: List<String>): String
            }

            open class AgainBase<T> : Inherited<T> {
                @Query override fun again(ids: List<T>): String = ""
            }

            // the annotated method of the superclass, which javac does not see overridden, loses the rule
            @GraphQLApi
            open class AgainApi : AgainBase<String>(), Again {
                @Secured("ADMIN") override fun again(ids: List<String>): String = ""
            }
            """)
    }

    // Micronaut implements an abstract class that has mappers
    void mapper(String annotation) {
        file("src/main/kotlin/app/MapperApi.kt", """
            package app

            import io.micronaut.context.annotation.Mapper
            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            data class Row(val id: String)

            @Introspected
            data class Book(val id: String)

            interface Mapped {
                @Query fun mapped(): Book

                @Query fun mapping(row: Row): Book
            }

            @GraphQLApi
            abstract class MapperApi : Mapped {
                ${annotation}
                override fun mapped(): Book = mapping(Row("1"))

                ${annotation}
                @Mapper
                abstract override fun mapping(row: Row): Book
            }

            interface MappedInBase {
                @Query fun mappedInBase(row: Row): Book
            }

            abstract class MapperBase : MappedInBase {
                ${annotation}
                @Mapper
                abstract override fun mappedInBase(row: Row): Book
            }

            @GraphQLApi
            abstract class MapperBaseApi : MapperBase()

            // the class implements the method, whether javac matches it or not
            interface Listing<T> {
                @Query fun implementedList(ids: List<T>): String
            }

            abstract class ListingBase<T> : Listing<T> {
                abstract override fun implementedList(ids: List<T>): String
            }

            @GraphQLApi
            open class ListingApi : ListingBase<String>() {
                @Query override fun implementedList(ids: List<String>): String = ""
            }

            @GraphQLApi
            abstract class AbstractListingApi : ListingBase<String>() {
                @Query("abstractList") override fun implementedList(ids: List<String>): String = ""
            }
            """)
    }

    static List<String> errors(String output) {
        return output.findAll(/With kapt, [^\r\n]*/).unique().sort()
    }

    static String useKsp(String type, String contract) {
        return "With kapt, app.${type} takes no resolver annotations from interfaces, app.${contract} included. Use KSP"
    }

    static String useKspOrIgnore(String type, String contract) {
        return useKsp(type, contract) + ", or put @GraphQLIgnore on an overload that is no resolver method"
    }

    static String repeat(String type, String contract) {
        return "With kapt, app.${type} takes no resolver annotations from interfaces." +
                " Use KSP, repeat the annotations of app.${contract}, access annotations included," +
                " or put @GraphQLIgnore on an overload that is no resolver method"
    }

    void "with kapt, the build fails for a class that may expect annotations of an interface"() {
        given:
        sample("kapt")
        sources("")
        unrepeatable()
        overloads()
        mapper("")
        decided()

        expect:
        errors(fail("compileKotlin").output) == [
                useKsp("AbstractValueApi", "Value.value"),
                repeat("AgainApi", "Inherited.again"),
                useKsp("AnnotatedValueApi", "Value.value"),
                useKsp("BaseApi", "InBase.inBase"),
                useKsp("BelowBaseApi", "BelowBase.belowBase"),
                repeat("BesideApi", "Beside.beside"),
                repeat("BothApi", "Two.first"),
                repeat("BoxedApi", "Boxed.boxed"),
                repeat("ByDefaultApi", "ByDefault.byDefault"),
                repeat("CountedApi", "Counted.counted"),
                repeat("DescribedApi", "Described.described"),
                repeat("HiddenApi", "HiddenList.hidden"),
                repeat("HiddenApi", "Shown.hidden"),
                repeat("ListedApi", "Listed.listed"),
                repeat("MapperApi", "Mapped.mapped"),
                repeat("MapperApi", "Mapped.mapping"),
                repeat("MapperBaseApi", "MappedInBase.mappedInBase"),
                useKspOrIgnore("PartlyApi", "Partly.partly"),
                repeat("MatchedApi", "Matched.matched"),
                repeat("PrimitiveApi", "Primitive.primitive"),
                repeat("PropertyApi", "Property.getProperty"),
                repeat("RedeclaredApi", "Redeclared.redeclared"),
                repeat("RedeclaredApi", "Generic.redeclared"),
                repeat("RuledApi", "Ruled.ruled"),
                repeat("SameApi", "Same.extendedSame"),
                repeat("SameApi", "Same.suspendedSame"),
                repeat("SameApi", "Same.variableSame"),
                repeat("SuspendedApi", "Suspended.suspended"),
                useKsp("SuspendedValueApi", "SuspendedValue.suspendedValue"),
                useKspOrIgnore("UnmatchedApi", "Unmatched.unmatched"),
                useKsp("ValueApi", "Value.value"),
                repeat("WeakApi", "Weak.weak"),
        ].sort()

        when: "the methods repeat the annotations"
        delete("src/main/kotlin/app/ValueApi.kt")
        delete("src/main/kotlin/app/OverloadApi.kt")
        mapper("@Query")
        sources("@Query", '@Secured("ADMIN")', "@get:Query")

        then:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS
    }

    void "KSP takes the annotations of the interfaces"() {
        given:
        sample("ksp")
        sources("")
        mapper("")
        decided()

        when:
        def result = build("compileKotlin")
        String schema = generatedOutputs().findAll { it.endsWith(".graphqls") }.collect { read("build/" + it) }.join("\n")

        then:
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        ["listed", "matched", "counted", "numbers", "suspendedNumbers", "variableNumbers", "defaultNumbers", "suspended", "byDefault", "own", "inherited", "overloaded", "typed", "suspending", "defaulted",
         "optional", "mapped", "mapping", "mappedInBase", "implementedList",
         "abstractList"].every { schema.contains(it + "(") || schema.contains(it + ":") }
    }
}
