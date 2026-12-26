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
package io.micronaut.graphql.scalars

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser

import javax.tools.JavaFileObject

/**
 * The schema that the processor generates for a module that compiles against this one.
 */
class CodeFirstScalarsSpec extends AbstractTypeElementSpec {

    static final String API = '''
        package test;

        import io.micronaut.graphql.annotation.*;
        import java.net.URL;
        import java.time.*;
        import java.util.*;

        @GraphQLApi
        class Api {
            @Query LocalDate localDate(LocalDate value) { return value; }
            @Query UUID uuid() { return UUID.randomUUID(); }
            @Query Integer integer() { return 1; }
            @Query Double number() { return 1.0; }
            @Query LocalTime localTime() { return LocalTime.NOON; }
            @Query OffsetTime offsetTime() { return OffsetTime.MIN; }
            @Query LocalDateTime localDateTime() { return LocalDateTime.MIN; }
            @Query Instant instant() { return Instant.EPOCH; }
            @Query OffsetDateTime offsetDateTime() { return OffsetDateTime.MIN; }
            @Query ZonedDateTime zonedDateTime() { return null; }
            @Query URL url() { return null; }
            @Query Duration duration() { return Duration.ZERO; }
            @Query Period period() { return Period.ZERO; }
            @Query Year year() { return Year.of(2026); }
            @Query YearMonth yearMonth() { return YearMonth.of(2026, 12); }
            @Query Currency currency() { return null; }
            @Query Locale language() { return Locale.ROOT; }
        }
    '''

    void "the module renames no scalar, and maps the types that no built-in scalar covers"() {
        when:
        String sdl = generate(API)

        then:
        [
                "localDate(value: Date): Date", "uuid: ID", "integer: Int", "number: Float", "localTime: Time",
                "offsetTime: Time", "localDateTime: LocalDateTime", "instant: DateTime", "offsetDateTime: DateTime",
                "zonedDateTime: DateTime", "url: Url", "duration: Duration", "period: Period", "year: Year",
                "yearMonth: YearMonth", "currency: Currency", "language: Locale"
        ].every { sdl.contains(it) }
        !sdl.contains("scalar LocalDate\n")
        !sdl.contains("scalar UUID")
    }

    void "JSON is chosen by an annotation, for an argument, an input field and a result"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.util.Map;

            @io.micronaut.core.annotation.Introspected
            record Fields(@GraphQLScalar("JSON") Object any, @GraphQLScalar("JSON") Map<String, Object> object) { }

            @GraphQLApi
            class Api {
                @Query @GraphQLScalar("JSON") Object any(@GraphQLScalar("JSON") Object value, Fields fields) { return value; }
                @Query @GraphQLScalar("JSON") Map<String, Object> object(@GraphQLScalar("JSON") Map<String, Object> value) { return value; }
            }
        ''')

        then:
        sdl.contains("scalar JSON\n")
        sdl.contains("any(value: JSON, fields: FieldsInput): JSON\n")
        sdl.contains("object(value: JSON): JSON\n")
        sdl.contains("  any: JSON\n")
        sdl.contains("  object: JSON\n")
    }

    private String generate(String source) {
        JavaFileObject file = newJavaParser().generate("test.Api", source)
                .find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        file.getCharContent(true).toString()
    }

    /**
     * @return the class path without the test classes, whose schema-first application would be a
     * module of a dependency
     */
    private String classpath() {
        System.getProperty("java.class.path").split(File.pathSeparator)
                .findAll { !(it ==~ '.*[/\\\\]build[/\\\\](classes[/\\\\]\\w+|resources)[/\\\\]test') }
                .join(File.pathSeparator)
    }

    @Override
    protected JavaParser newJavaParser() {
        String compileClasspath = classpath()
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                compilerOptions << "-Amicronaut.graphql.schema.mode=code-first"
                compilerOptions << "-classpath"
                compilerOptions << compileClasspath
                return compilerOptions
            }
        }
    }
}
