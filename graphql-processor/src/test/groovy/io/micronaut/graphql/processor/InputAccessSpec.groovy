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
import spock.lang.TempDir

import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The access annotations of the classes that input types are bound to, which no rule is checked for.
 */
class InputAccessSpec extends AbstractTypeElementSpec {

    static final String INPUT_SDL = '''
        type Query { ping: String }
        type Mutation { save(input: AccountInput!): String }
        input AccountInput { balance: Int }
        '''

    static final String SHARED_SDL = '''
        type Query { ping: String account: Account }
        type Mutation { save(input: AccountInput!): String }
        type Account { balance: Int }
        input AccountInput { balance: Int }
        '''

    static final String TYPES = '''
        package test;

        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.graphql.annotation.*;
        import io.micronaut.security.annotation.Secured;
        import jakarta.annotation.security.*;
        import java.lang.annotation.*;
        import org.jspecify.annotations.Nullable;

        @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("ADMIN")
        @interface AdminOnly {}

        @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.PARAMETER) @RolesAllowed("ADMIN")
        @interface AdminParameter {}
        '''

    static final String INPUT_API = '''
        @GraphQLApi
        class Api {
            @Query @Nullable String ping() { return null; }
            @Mutation @Nullable String save(AccountInput input) { return null; }
        }
        '''

    static final String SHARED_API = '''
        @GraphQLApi
        class Api {
            @Query @Nullable String ping() { return null; }
            @Query @Nullable Account account() { return null; }
            @Mutation @Nullable String save(Account input) { return null; }
        }
        '''

    static final String WHAT_TO_DO = "Annotate the resolver method that takes the input, or check the value there"

    @TempDir
    Path schemaDir

    @TempDir
    Path libraryDir

    /**
     * The directories the compilations have on their classpath, besides that of the test.
     */
    List<Path> classpath = []

    /**
     * The annotation processor options of the compilation.
     */
    Map<String, String> options = [:]

    void "an access annotation on #description of a class that is only an input type fails the build"() {
        given:
        String source = TYPES + INPUT_API + type

        expect:
        [schemaFirst(INPUT_SDL, source), codeFirst(source)].each {
            assert it.errors.size() == 1
            assert it.errors[0].contains(message)
            assert it.errors[0].contains(WHAT_TO_DO)
            assert it.warnings.isEmpty()
        }

        where:
        description                       | type                                                                                                                                                                       | message
        "the getter of a property"        | '@Introspected class AccountInput { private Integer balance; @RolesAllowed("ADMIN") public Integer getBalance() { return balance; } public void setBalance(Integer balance) { this.balance = balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the setter of a property"        | '@Introspected class AccountInput { private Integer balance; public Integer getBalance() { return balance; } @Secured("ADMIN") public void setBalance(Integer balance) { this.balance = balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "a property without a getter"     | '@Introspected class AccountInput { private Integer balance; @DenyAll public void setBalance(Integer balance) { this.balance = balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the field of a property"         | '@Introspected class AccountInput { @AdminOnly private Integer balance; public Integer getBalance() { return balance; } public void setBalance(Integer balance) { this.balance = balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the parameter of a setter"       | '@Introspected class AccountInput { private Integer balance; public Integer getBalance() { return balance; } public void setBalance(@AdminOnly Integer balance) { this.balance = balance; } }' | "The setter parameter balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "a constructor parameter"         | '@Introspected class AccountInput { private final Integer balance; AccountInput(@AdminOnly Integer balance) { this.balance = balance; } public Integer getBalance() { return balance; } }' | "The constructor parameter balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the getter of a parameter"       | '@Introspected class AccountInput { private final Integer balance; AccountInput(Integer balance) { this.balance = balance; } @RolesAllowed("ADMIN") public Integer getBalance() { return balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the accessor of a component"     | '@Introspected record AccountInput(Integer balance) { @Override @RolesAllowed("ADMIN") public Integer balance() { return balance; } }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "a component"                     | '@Introspected record AccountInput(@AdminOnly Integer balance) { }' | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "the type"                        | '@Introspected @RolesAllowed("ADMIN") record AccountInput(Integer balance) { }' | "test.AccountInput has an access annotation, which has no effect on the input type AccountInput"
        "the type, of the application,"   | '@Introspected @AdminOnly record AccountInput(Integer balance) { }' | "test.AccountInput has an access annotation, which has no effect on the input type AccountInput"
        "the superclass"                  | '@Secured("ADMIN") class Base { } @Introspected class AccountInput extends Base { private Integer balance; public Integer getBalance() { return balance; } public void setBalance(Integer balance) { this.balance = balance; } }' | "test.AccountInput has an access annotation, which has no effect on the input type AccountInput"
    }

    void "an access annotation of an input type that another input type has a list of fails the build"() {
        given:
        String source = TYPES + INPUT_API + '''
            @Introspected record AccountInput(java.util.List<LimitInput> limits) { }
            @Introspected record LimitInput(@AdminOnly Integer amount) { }
            '''

        expect:
        [schemaFirst('''
            type Query { ping: String }
            type Mutation { save(input: AccountInput!): String }
            input AccountInput { limits: [LimitInput!] }
            input LimitInput { amount: Int }
            ''', source), codeFirst(source)].each {
            assert it.errors.size() == 1
            assert it.errors[0].contains("The property amount of test.LimitInput has an access annotation, which has no effect on the input field LimitInput.amount")
        }
    }

    void "an access annotation on #description gives a warning when it applies to the output of the class"() {
        given:
        String source = TYPES + SHARED_API + type

        expect:
        [schemaFirst(SHARED_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.size() == 1
            assert it.warnings[0].contains(message)
            assert it.warnings[0].contains("only when the class is read as output")
            assert it.warnings[0].contains(WHAT_TO_DO)
        }

        where:
        description     | type                                                                                                         | message
        "a property"    | '@Introspected record Account(Integer balance) { @Override @RolesAllowed("ADMIN") public Integer balance() { return balance; } }' | "The property balance of test.Account has an access annotation, which has no effect on the input field AccountInput.balance"
        "a component"   | '@Introspected record Account(@AdminOnly Integer balance) { }'                                                | "The property balance of test.Account has an access annotation, which has no effect on the input field AccountInput.balance"
        "the type"      | '@Introspected @RolesAllowed("ADMIN") record Account(Integer balance) { }'                                     | "test.Account has an access annotation, which has no effect on the input type AccountInput"
    }

    void "each use of a generic input class is checked, and an access annotation of two uses is reported once: #description"() {
        when:
        Compilation compilation = schemaFirst('''
            type Query { ping: String }
            type Mutation { open(input: PageInput!): String secret(input: PageInput!): String }
            input PageInput { item: ItemInput cursor: String }
            input ItemInput { code: String }
            ''', TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable String ping() { return null; }
                @Mutation @Nullable String open(Page<Open> input) { return null; }
                @Mutation @Nullable String secret(Page<Secret> input) { return null; }
            }
            @Introspected record Open(String code) { }
            @Introspected record Secret(@AdminOnly String code) { }
            ''' + page)

        then:
        compilation.errors.size() == 2
        compilation.errors.count { it.contains(message) } == 1
        compilation.errors.count { it.contains("The property code of test.Secret has an access annotation, which has no effect on the input field ItemInput.code") } == 1

        where:
        description                  | page                                                                                   | message
        "on a property"              | '@Introspected record Page<T>(T item, @AdminOnly String cursor) { }'                   | "The property cursor of test.Page has an access annotation"
        "on a constructor parameter" | '@Introspected record Page<T>(T item, @AdminParameter String cursor) { }'              | "The constructor parameter cursor of test.Page has an access annotation"
        "on the type"                | '@Introspected @RolesAllowed("ADMIN") record Page<T>(T item, String cursor) { }'       | "test.Page has an access annotation"
    }

    void "a warning about two uses of a generic class, as an input and an output type, is reported once"() {
        when:
        Compilation compilation = schemaFirst('''
            type Query { page: Page }
            type Mutation { numbers(input: NumbersInput!): String texts(input: TextsInput!): String }
            type Page { cursor: String }
            input NumbersInput { item: Int page: PageInput }
            input TextsInput { item: String page: PageInput }
            input PageInput { cursor: String }
            ''', TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable Page<Integer> page() { return null; }
                @Mutation @Nullable String numbers(Numbers input) { return null; }
                @Mutation @Nullable String texts(Texts input) { return null; }
            }
            @Introspected record Numbers(Integer item, Page<Integer> page) { }
            @Introspected record Texts(String item, Page<String> page) { }
            @Introspected record Page<T>(@AdminOnly String cursor) { }
            ''')

        then:
        compilation.errors.isEmpty()
        compilation.warnings.size() == 1
        compilation.warnings[0].contains("The property cursor of test.Page has an access annotation")
    }

    void "an access annotation of a wildcard's bound is reported only when the bound fits the input type: #fields"() {
        when:
        Compilation compilation = schemaFirst("""
            type Query { ping: String }
            type Mutation { save(inputs: [AccountInput!]!): String }
            input AccountInput { $fields }
            """, TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable String ping() { return null; }
                @Mutation @Nullable String save(java.util.List<? extends AccountInput> inputs) { return null; }
            }
            @Introspected
            class AccountInput {
                private Integer balance;
                @RolesAllowed("ADMIN") public Integer getBalance() { return balance; }
                public void setBalance(Integer balance) { this.balance = balance; }
            }
            ''')

        then:
        compilation.errors.count { it.contains("The property balance of test.AccountInput has an access annotation") } == reported
        compilation.errors.size() == reported
        compilation.warnings.isEmpty()

        where: "a subclass of the bound can have a field that the bound does not, and nothing of the bound is then reported"
        fields                   | reported
        "balance: Int"           | 1
        "balance: Int owner: ID" | 0
    }

    void "an access annotation on a constructor parameter of a class that is also an output type fails the build"() {
        given:
        String source = TYPES + SHARED_API + '@Introspected record Account(@AdminParameter Integer balance) { }'

        expect:
        [schemaFirst(SHARED_SDL, source), codeFirst(source)].each {
            assert it.errors.size() == 2
            assert it.errors.any { it.contains("The constructor parameter balance of test.Account has an access annotation, which has no effect on the input field AccountInput.balance") }
            assert it.errors.any { it.contains("The component balance of test.Account has an access annotation that the accessor does not have, so it has no effect on the field Account.balance") }
        }
    }

    void "an access annotation on a property that no field of the output type reads fails the build"() {
        when:
        Compilation compilation = schemaFirst('''
            type Query { ping: String account: Account }
            type Mutation { save(input: AccountInput!): String }
            type Account { owner: String }
            input AccountInput { owner: String balance: Int }
            ''', TYPES + SHARED_API + '@Introspected record Account(String owner, @AdminOnly Integer balance) { }')

        then:
        compilation.errors.size() == 1
        compilation.errors[0].contains("The property balance of test.Account has an access annotation, which has no effect on the input field AccountInput.balance")
    }

    void "an access annotation of a superclass that an output type also has gives a warning: #description"() {
        given:
        String source = TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable String ping() { return null; }
                @Query @Nullable Account account() { return null; }
                @Mutation @Nullable String save(AccountInput input) { return null; }
            }
            @Introspected class Account extends Base { }
            @Introspected class AccountInput extends Base { }
            ''' + base

        expect:
        [schemaFirst(SHARED_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.size() == 1
            assert it.warnings[0].contains(message)
        }

        where:
        description            | base | message
        "on a property of it"  | 'class Base { private Integer balance; @RolesAllowed("ADMIN") public Integer getBalance() { return balance; } public void setBalance(Integer balance) { this.balance = balance; } }' | "The property balance of test.AccountInput has an access annotation"
        "on the superclass"    | '@Secured("ADMIN") class Base { private Integer balance; public Integer getBalance() { return balance; } public void setBalance(Integer balance) { this.balance = balance; } }' | "test.AccountInput has an access annotation"
    }

    void "an access annotation of a getter that an interface declares, which an output type also implements, gives a warning"() {
        given:
        String source = TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable String ping() { return null; }
                @Query @Nullable Account account() { return null; }
                @Mutation @Nullable String save(AccountInput input) { return null; }
            }
            interface HasBalance { @Secured("ADMIN") Integer balance(); }
            @Introspected record Account(@Override Integer balance) implements HasBalance { }
            @Introspected record AccountInput(@Override Integer balance) implements HasBalance { }
            '''

        expect:
        [schemaFirst(SHARED_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.size() == 1
            assert it.warnings[0].contains("The property balance of test.AccountInput has an access annotation")
        }
    }

    void "the use of an input class as an output type is found in any resolver: #description"() {
        when:
        Compilation compilation = schemaFirst('''
            type Query { ping: String node: Node }
            type Mutation { save(input: AccountInput!): String }
            interface Node { balance: Int }
            type Account implements Node { balance: Int }
            input AccountInput { balance: Int }
            ''', TYPES + '''
            @GraphQLApi
            class Api {
                @Mutation @Nullable String save(Account input) { return null; }
            }
            @GraphQLApi
            class LaterApi {
                @Query @Nullable String ping() { return null; }
                @Query ''' + output + ''' node() { return null; }
            }
            sealed interface Node permits Account { }
            @Introspected record Account(@AdminOnly Integer balance) implements Node { }
            ''')

        then:
        compilation.errors.isEmpty()
        compilation.warnings.size() == 1
        compilation.warnings[0].contains("The property balance of test.Account has an access annotation, which has no effect on the input field AccountInput.balance")

        where:
        description                                          | output
        "one that returns an interface that it implements"   | "@Nullable Node"
        "one whose result may be any class"                  | "@Nullable Object"
        "one whose result is a map"                          | "java.util.@Nullable Map<String, Object>"
    }

    void "a resolver method that returns any object for a custom scalar does not make a class an output type"() {
        when:
        Compilation compilation = schemaFirst('''
            type Query { ping: Json }
            type Mutation { save(input: AccountInput!): String }
            input AccountInput { balance: Int }
            scalar Json
            ''', TYPES + '''
            @GraphQLApi
            class Api {
                @Query @Nullable Object ping() { return null; }
                @Mutation @Nullable String save(AccountInput input) { return null; }
            }
            @Introspected record AccountInput(@AdminOnly Integer balance) { }
            ''')

        then:
        compilation.errors.size() == 1
    }

    void "an annotation that permits everyone, #description, gives a warning on a class that is only an input type"() {
        given:
        String source = TYPES + INPUT_API + type

        expect:
        [schemaFirst(INPUT_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.size() == 1
            assert it.warnings[0].contains(message)
        }

        where:
        description                                | type                                                                                                                              | message
        "@PermitAll on a property"                 | '@Introspected record AccountInput(Integer balance) { @Override @PermitAll public Integer balance() { return balance; } }'         | "The property balance of test.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance"
        "@PermitAll on the type"                   | '@Introspected @PermitAll record AccountInput(Integer balance) { }'                                                               | "test.AccountInput has an access annotation, which has no effect on the input type AccountInput"
        "@Secured(\"isAnonymous()\") on the type"  | '@Introspected @Secured("isAnonymous()") record AccountInput(Integer balance) { }'                                                | "test.AccountInput has an access annotation, which has no effect on the input type AccountInput"
    }

    void "@Secured with denyAll() restricts, whatever its other values are"() {
        expect:
        schemaFirst(INPUT_SDL, TYPES + INPUT_API + '''
            @Introspected @Secured({"isAnonymous()", "denyAll()"}) record AccountInput(Integer balance) { }
            ''').errors.size() == 1
    }

    void "an annotation that permits everyone gives no warning on a class that is also an output type"() {
        given:
        String source = TYPES + SHARED_API + '''
            @Introspected record Account(Integer balance) { @Override @PermitAll public Integer balance() { return balance; } }
            '''

        expect:
        [schemaFirst(SHARED_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.isEmpty()
        }
    }

    void "an input type without access annotations, or with one on a property that is not an input field, compiles"() {
        when:
        Compilation compilation = schemaFirst(INPUT_SDL, TYPES + INPUT_API + '''
            @Introspected
            class AccountInput {
                private Integer balance;
                public Integer getBalance() { return balance; }
                public void setBalance(Integer balance) { this.balance = balance; }
                @RolesAllowed("ADMIN") public Integer getDoubled() { return balance * 2; }
            }
            ''')

        then:
        compilation.errors.isEmpty()
        compilation.warnings.isEmpty()
    }

    void "an access annotation of an input class of a dependency, which others may use as an output type, gives a warning"() {
        given:
        library('''
            package library;

            @io.micronaut.core.annotation.Introspected
            public record AccountInput(Integer balance) {
                @Override
                @jakarta.annotation.security.RolesAllowed("ADMIN")
                public Integer balance() { return balance; }
            }
            ''')
        String source = TYPES + INPUT_API.replace("AccountInput", "library.AccountInput")

        expect:
        [schemaFirst(INPUT_SDL, source), codeFirst(source)].each {
            assert it.errors.isEmpty()
            assert it.warnings.size() == 1
            assert it.warnings[0].contains("The property balance of library.AccountInput has an access annotation, which has no effect on the input field AccountInput.balance")
            assert it.warnings[0].contains(WHAT_TO_DO)
        }
    }

    private Compilation schemaFirst(String sdl, String source) {
        Files.writeString(schemaDir.resolve("schema.graphqls"), sdl)
        options = [(GraphQLApiVisitor.SCHEMA_DIR_OPTION): schemaDir.toString()]
        return compile(source)
    }

    private Compilation codeFirst(String source) {
        options = [(SchemaFiles.MODE_OPTION): SchemaFiles.CODE_FIRST]
        return compile(source)
    }

    private Compilation compile(String source) {
        JavaParser parser = newJavaParser()
        RuntimeException failure = null
        try {
            parser.generate("test.Api", source)
        } catch (RuntimeException e) {
            failure = e
        }
        List<Diagnostic<? extends JavaFileObject>> diagnostics = parser.diagnosticCollector.diagnostics
        Compilation compilation = new Compilation(messages(diagnostics, Diagnostic.Kind.ERROR), messages(diagnostics, Diagnostic.Kind.WARNING)
                .findAll { it.contains("access annotation") })
        if (failure != null && compilation.errors.isEmpty()) {
            throw failure
        }
        return compilation
    }

    private static List<String> messages(List<Diagnostic<? extends JavaFileObject>> diagnostics, Diagnostic.Kind kind) {
        diagnostics.findAll { it.kind == kind }.collect { it.getMessage(Locale.ENGLISH) }
    }

    /**
     * Compiles the AccountInput class of a library to a directory that the compilations of the
     * test then have on their classpath.
     */
    private void library(String source) {
        Path file = libraryDir.resolve("AccountInput.java")
        Files.writeString(file, source)
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", libraryDir.toString(),
                "-classpath", System.getProperty("java.class.path"), file.toString())
        assert result == 0
        Files.delete(file)
        classpath << libraryDir
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        List<Path> libraries = new ArrayList<>(classpath)
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << ("-A" + name + "=" + value).toString() }
                if (libraries) {
                    compilerOptions << "-classpath"
                    compilerOptions << ([System.getProperty("java.class.path")] + libraries*.toString()).join(File.pathSeparator)
                }
                return compilerOptions
            }
        }
    }

    /**
     * What a compilation reported.
     */
    private static class Compilation {
        final List<String> errors
        final List<String> warnings

        Compilation(List<String> errors, List<String> warnings) {
            this.errors = errors
            this.warnings = warnings
        }
    }
}
