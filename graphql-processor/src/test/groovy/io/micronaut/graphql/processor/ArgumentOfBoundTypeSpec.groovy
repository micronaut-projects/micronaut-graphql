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
package io.micronaut.graphql.processor

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.TempDir

import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * A parameter with an explicit {@code @Argument} is an argument of the field, also if its type is
 * one that is otherwise bound from the request or the execution.
 */
class ArgumentOfBoundTypeSpec extends AbstractTypeElementSpec {

    static final String HEAD = '''
        package test;
        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.graphql.annotation.*;
        import java.util.*;

        @Introspected record Account(String name) implements java.security.Principal {
            @Override public String getName() { return name; }
        }
        '''

    @TempDir
    Path tempDir

    void "an @Argument of the type Locale is the argument, not the locale of the request: #parameters"() {
        expect:
        run('type Query { language(language: String!): String! }', """
            @GraphQLApi class Api {
                @Query String language(${parameters}) { return language.toLanguageTag(); }
            }
            """, '{ language(language: "de-CH") }') == [language: 'de-CH']

        where:
        parameters << [
                '@Argument Locale language',
                '@Argument Locale language, graphql.schema.DataFetchingEnvironment environment',
                '@Argument("language") Locale language, Locale requestLocale'
        ]
    }

    void "a Locale without @Argument is still the locale of the request"() {
        expect:
        run('type Query { language(language: String): String! }', '''
            @GraphQLApi class Api {
                @Query String language(Locale language, graphql.schema.DataFetchingEnvironment environment) {
                    return language.toLanguageTag();
                }
            }
            ''', '{ language(language: "de-CH") }') == [language: 'en-US']
    }

    void "an @Argument of a class that is a Principal is the argument, not the user of the request: #type"() {
        expect:
        run('type Query { greet(account: AccountInput!): String! }\ninput AccountInput { name: String! }', """
            @GraphQLApi class Api {
                @Query String greet(@Argument ${type} account) { return ${name}; }
            }
            """, '{ greet(account: {name: "bob"}) }') == [greet: 'bob']

        where:
        type                | name
        'Account'           | 'account.name()'
        'Optional<Account>' | 'account.orElseThrow().name()'
    }

    void "the source of a root field is an argument, also if it is a Principal"() {
        expect:
        run('type Query { roles(account: AccountInput!): String! }\ninput AccountInput { name: String! }\n'
                + 'type Account { name: String! roles: String! }', '''
            @GraphQLApi class Api {
                @Query @Field String roles(@Source Account account) { return account.name() + " reads"; }
            }
            ''', '{ roles(account: {name: "bob"}) }') == [roles: 'bob reads']
    }

    void "a DataLoader is still the loader that @Argument names"() {
        expect:
        failure('type Query { hello: String }', '''
            @GraphQLApi class Api {
                @Query String hello(@Argument("names") org.dataloader.DataLoader<String, String> loader) { return ""; }
            }
            ''') == ''
    }

    void "the build takes an @Argument of the type #type for an argument that the field must have"() {
        expect:
        failure('type Query { hello: String }', """
            @GraphQLApi class Api {
                @Query String hello(@Argument ${type} value) { return ""; }
            }
            """).contains("The field Query.hello has no argument value")

        where:
        type << [
                'graphql.schema.DataFetchingEnvironment',
                'graphql.GraphQLContext',
                'graphql.schema.DataFetchingFieldSelectionSet',
                'java.util.Locale',
                'io.micronaut.graphql.GraphQLRequest',
                'io.micronaut.http.HttpRequest<?>',
                'java.security.Principal',
                'Optional<java.security.Principal>',
                'io.micronaut.security.authentication.Authentication'
        ]
    }

    void "an @Argument of the type DataFetchingEnvironment does not stand for the arguments that no parameter takes"() {
        expect:
        failure('type Query { hello(value: String, other: String): String }', '''
            @GraphQLApi class Api {
                @Query String hello(@Argument graphql.schema.DataFetchingEnvironment value) { return ""; }
            }
            ''').contains("The field Query.hello has the argument other, which no parameter of")
    }

    void "#parameter is not the environment that could read the arguments that no parameter takes"() {
        expect:
        failure('''
            scalar Anything
            type Query { hello(value: Anything, other: String): String }
            type Book { hello: String }
            ''', """
            @GraphQLApi class Api {
                ${annotations}
                String hello(${parameter}) { return ""; }
            }
            """).contains("The field Query.hello has the argument other, which no parameter of")

        where:
        annotations                        | parameter
        '@Query @Field(type = "Book")'     | '@Source graphql.schema.DataFetchingEnvironment value'
        '@Query'                           | '@ContextValue graphql.schema.DataFetchingEnvironment value'
    }

    void "the @Source list of a @Batched method can have @Argument, which names the argument of the root field"() {
        expect:
        run('''
            type Query { titles(parents: [BookInput!]!): [String!]! books: [Book!]! }
            type Book { title: String! titles: String! }
            input BookInput { title: String! }
            ''', '''
            @Introspected record Book(String title) {}

            @GraphQLApi class Api {
                @Query List<Book> books() { return List.of(new Book("Emma")); }

                @Query @Field @Batched List<String> titles(@Source @Argument("parents") List<Book> books) {
                    return books.stream().map(Book::title).toList();
                }
            }
            ''', '{ titles(parents: [{ title: "Persuasion" }]) books { titles } }') == [titles: ['Persuasion'], books: [[titles: 'Emma']]]
    }

    void "a @Batched method cannot take an @Argument of the type #type"() {
        expect:
        failure('type Query { books: [Book!]! }\ntype Book { title: String! }', """
            @Introspected record Book(String title) {}

            @GraphQLApi class Api {
                @Query List<Book> books() { return List.of(); }

                @Field @Batched List<String> title(@Source List<Book> books, @Argument ${type} value) { return null; }
            }
            """).contains('A @Batched method takes no field arguments')

        where:
        type << ['java.util.Locale', 'io.micronaut.graphql.GraphQLRequest', 'java.security.Principal']
    }

    /**
     * @return the message that the compilation fails with, or an empty string
     */
    private String failure(String schema, String source) {
        try {
            compile(schema, HEAD + source)
            return ''
        } catch (RuntimeException e) {
            return e.message
        }
    }

    private Map run(String schema, String source, String query) {
        def loader = new URLClassLoader([compile(schema, HEAD + source).toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        try {
            def result = context.getBean(GraphQLExecutor)
                    .execute(GraphQLRequest.builder(query).locale(Locale.US).build())
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS)
            assert result.errors.empty
            return result.getData()
        } finally {
            context.close()
        }
    }

    private Path compile(String schema, String source) {
        Path schemaDir = Files.createTempDirectory(tempDir, "graphql")
        Files.writeString(schemaDir.resolve("schema.graphqls"), schema)
        Path output = Files.createTempDirectory(tempDir, "classes")
        String dir = schemaDir.toString()
        def javaParser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options << "-A${GraphQLApiVisitor.SCHEMA_DIR_OPTION}=${dir}".toString()
                options << "-Amicronaut.graphql.module=test"
                return options
            }
        }
        javaParser.withCloseable { parser ->
            for (JavaFileObject file : parser.generate('test.Api', source)) {
                String path = file.toUri().path.replaceFirst('^/[A-Z_]+/', '')
                InputStream content
                try {
                    content = file.openInputStream()
                } catch (FileNotFoundException ignored) {
                    // a file that was opened for writing but not written
                    continue
                }
                Path target = output.resolve(path)
                Files.createDirectories(target.parent)
                content.withCloseable { Files.copy(it, target) }
            }
        }
        return output
    }
}
