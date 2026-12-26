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
package io.micronaut.graphql.microprofile

import java.nio.file.Path

/**
 * A class takes no annotations of MicroProfile GraphQL from an interface, although it takes those
 * of Micronaut GraphQL, which they are mapped onto.
 */
class MicroProfileContractSpec extends CompilingSpec {

    static final String HEAD = '''
        package test;

        import io.micronaut.core.annotation.Introspected;
        import org.eclipse.microprofile.graphql.*;

        @Introspected record Book(String title) {}
        '''

    void "a class takes no annotation from an interface or a superclass: #relation"() {
        when:
        Path api = compile("test.Api", HEAD + """
            $contract Contract {
                @Query("other") $modifier String hello(@Name("who") @DefaultValue("you") String name)$body
                @Mutation $modifier String change()$body
                $modifier String label(@Source Book book)$body
                @Query $modifier String find(@Source Book book)$body
            }

            interface Node { @Id String getKey(); }

            @Introspected record User(String key) implements Node {
                @Override public String getKey() { return key; }
            }

            @GraphQLApi
            class Api $relation Contract {
                @Query public String hello(String name) { return "hello " + name; }
                public String change() { return ""; }
                public String label(Book book) { return ""; }
                @Query public String find(@Name("by") Book book) { return ""; }
                @Query public Book book() { return new Book("Dune"); }
                @Query public User user() { return new User("1"); }
            }
            """)
        String schema = schema(api)

        then:
        schema.contains('''type Query {
  book: Book
  find(by: BookInput): String
  hello(name: String): String
  user: User
}''')
        !schema.contains('Mutation')
        !schema.contains('label')
        schema.contains('key: String\n')

        and:
        query('{ hello(name: "x") book { title } }', api) == [hello: 'hello x', book: [title: 'Dune']]

        where:
        contract         | modifier          | body             | relation
        'interface'      | ''                | ';'              | 'implements'
        'abstract class' | 'public'          | '{ return ""; }' | 'extends'
    }

    void "a @GraphQLApi class of Micronaut GraphQL takes none from an interface with those of MicroProfile GraphQL"() {
        expect:
        schema(compile("test.Api", HEAD + """
            interface Contract {
                @Query String hello(String name);
                String label(@Source Book book);
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api implements Contract {
                public String hello(String name) { return name; }
                public String label(Book book) { return ""; }
                @io.micronaut.graphql.annotation.Query public String own() { return ""; }
            }
            """)).contains('type Query {\n  own: String\n}')
    }

    void "a contract of Micronaut GraphQL can have other annotations of MicroProfile GraphQL"() {
        expect:
        schema(compile("test.Api", HEAD + """
            interface Contract {
                @io.micronaut.graphql.annotation.Query @Description("Says hello.") String hello(@Name("who") String name);
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api implements Contract {
                public String hello(String name) { return name; }
            }
            """)).contains('"Says hello."\n  hello(who: String): String')
    }
}
