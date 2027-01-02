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
package io.micronaut.graphql

import com.fasterxml.jackson.annotation.JsonCreator
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.core.convert.format.Format
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.security.annotation.Secured
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

class SecuredPropertySpec extends Specification {

    static final String SDL = '''
        type Query { accounts: [Account] }
        type Account { owner: String balance: Int }
        '''

    void "the access annotation of a property is checked, with the roles found once for the operation: #roles"() {
        given:
        AtomicInteger calls = new AtomicInteger()
        GraphQL graphQL = graphQL({ request, context ->
            calls.incrementAndGet()
            roles
        } as GraphQLRolesResolver, [new Account("alice", 1), new Account("bob", 2)])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: balances[0]], [owner: "bob", balance: balances[1]]]]
        result.errors*.errorType == errors
        result.errors*.path == (errors.isEmpty() ? [] : [["accounts", 0, "balance"], ["accounts", 1, "balance"]])
        calls.get() == 1

        where:
        roles     | balances     | errors
        null      | [null, null] | [GraphQLErrorType.UNAUTHORIZED, GraphQLErrorType.UNAUTHORIZED]
        ["USER"]  | [null, null] | [GraphQLErrorType.FORBIDDEN, GraphQLErrorType.FORBIDDEN]
        ["ADMIN"] | [1, 2]       | []
    }

    void "the access annotation of a type applies to its properties, unless a property has one of its own"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> null } as GraphQLRolesResolver, [new LockedAccount("alice", 1)])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.UNAUTHORIZED]
        result.errors*.path == [["accounts", 0, "balance"]]
    }

    void "without a roles resolver, a property with an access annotation is denied to every user"() {
        given:
        GraphQL graphQL = graphQL(null, [new Account("alice", 1)])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.UNAUTHORIZED]
    }

    void "a field that the index of the processor binds to a property keeps the property's access rule and format"() {
        given: "fields named apart from the properties that the index binds them to"
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(MicronautBeanPropertyDataFetcher.factory(
                        [(Statement.name): [holder: "owner", total: "balance", since: "opened"]], null)))
                .type("Query", builder -> builder.dataFetcher("statements", env -> [new Statement("alice", 1, LocalDate.of(2020, 1, 31))]))
                .build()
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse('''
                type Query { statements: [Statement] }
                type Statement { holder: String total: Int since: String }
                '''), wiring)).build()

        when:
        ExecutionResult result = graphQL.execute(input("{ statements { holder total since } }"))

        then:
        result.data == [statements: [[holder: "alice", total: null, since: "31/01/2020"]]]
        result.errors*.errorType == [GraphQLErrorType.UNAUTHORIZED]
        result.errors*.path == [["statements", 0, "total"]]
    }

    void "a property with an access annotation whose introspection #description is denied to every user, rather than read unchecked, indexed: #indexed"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> ["USER"] } as GraphQLRolesResolver, [account], indexed ? account.class : null)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]

        where:
        [description, account, indexed] << [
                [["has no annotation metadata", new BareAccount("alice", 1)],
                 ["excludes the property", new ExcludedAccount("alice", 1)],
                 ["does not exist", new PlainAccount("alice", 1)],
                 ["inherits it from an interface", new InheritingAccount("alice", 1)],
                 ["inherits it, and formats it", new FormattedInheritingAccount("alice", 1)],
                 ["has it on the constructor", new ConstructedAccount("alice", 1)],
                 ["alone has it on the constructor", new CompiledParameterAccount("alice", 1)],
                 ["has it on a superclass's constructor", new ConstructedSubAccount("alice", 1)]],
                [false, true]
        ].combinations { it[0] + [it[1]] }
    }

    void "a restricted constructor parameter whose name is not known restricts every property, indexed: #indexed"() {
        given: "a class that is not introspected, whose class file has no names of parameters: a superclass, or that of the object"
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, [account], indexed)

        expect:
        !constructed.declaredConstructors[0].parameters[1].namePresent

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: null, balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN] * 2

        where:
        account                                            | constructed                        | indexed
        new UnnamedSubAccount("alice", 1)                  | UnnamedAccount                     | null
        new UnnamedSubAccount("alice", 1)                  | UnnamedAccount                     | UnnamedSubAccount
        new UnintrospectedAccounts.Constructed("alice", 1) | UnintrospectedAccounts.Constructed | OpenAccount
    }

    void "the name of a restricted constructor parameter is that of the constructor it belongs to: #account.class.simpleName"() {
        given: "types with two ways to create them, whose class files have no names of parameters"
        GraphQL graphQL = graphQL({ request, context -> ["USER"] } as GraphQLRolesResolver, [account])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: owner, balance: null]]]
        result.errors*.errorType == errors

        where:
        account                                | owner   | errors
        new TwoConstructorsAccount("alice", 1L) | null    | [GraphQLErrorType.FORBIDDEN] * 2
        new DescribedAccount("alice", 1L)      | "alice" | [GraphQLErrorType.FORBIDDEN]
        new CreatorAccount("alice", 1)         | null    | [GraphQLErrorType.FORBIDDEN] * 2
        new MadeAccount("alice", 1)            | "alice" | [GraphQLErrorType.FORBIDDEN]
        new JacksonAccount("alice", 1)         | "alice" | [GraphQLErrorType.FORBIDDEN]
        new MappedAccount("alice", 1)          | "alice" | [GraphQLErrorType.FORBIDDEN]
        new MappedAuditedAccount("alice", 1)   | "alice" | [GraphQLErrorType.FORBIDDEN]
        new ReplacedAccount("alice", 1)        | "alice" | [GraphQLErrorType.FORBIDDEN]
        new ReplacedWiderAccount("alice", 1)   | "alice" | [GraphQLErrorType.FORBIDDEN]
        new ReplacedGenericAccount("alice", 1) | "alice" | [GraphQLErrorType.FORBIDDEN]
    }

    void "a type is not taken for a proxy by its name, indexed: #indexed"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> ["USER"] } as GraphQLRolesResolver, [new InterceptedAccount("alice", 1)], indexed)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]

        where:
        indexed << [null, InterceptedAccount]
    }

    void "the access annotation of #description is checked for a property that the index binds to a supertype"() {
        given: "a class without an introspection, whose properties are read through that of its supertype"
        assert BeanIntrospector.SHARED.findIntrospection(account.class).empty
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, [account], indexed)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then: "it is not in that introspection, so the property is denied to every user"
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]
        result.errors*.path == [["accounts", 0, "balance"]]

        where:
        description                                      | account                                                      | indexed
        "a getter that a subclass overrides"             | new UnintrospectedAccounts.RestrictedBalance("alice", 1)     | OpenAccount
        "a subclass"                                     | new UnintrospectedAccounts.Restricted("alice", 1)            | OpenAccount
        "a getter that a class of an interface declares" | new UnintrospectedAccounts.RestrictedOwned("alice", 1)       | OwnedAccount
        "another interface of a subclass"                | new UnintrospectedAccounts.InheritingOpen("alice", 1)        | OpenAccount
        "a subclass, other than its supertype's,"        | new UnintrospectedAccounts.Audited("alice", 1)               | LockedAccount
        "a subclass whose getter reads another field"    | new UnintrospectedAccounts.OverridingPermitted("alice", 1)   | PermittedFieldAccount
        "a subclass whose getter only the compiler knew" | new UnintrospectedAccounts.RestrictedCompiled("alice", 1)    | CompiledAccount
        "a subclass whose getter nothing permits"        | new UnintrospectedAccounts.OverridingCompiled("alice", 1)    | CompiledAccount
        "a subclass whose getter inherits no annotation" | new UnintrospectedAccounts.OverridingAccount("alice", 1)     | Account
        "a subclass, other than that of a field unread," | new UnintrospectedAccounts.OverridingRestricted("alice", 1)  | RestrictedFieldAccount
    }

    void "a subclass without an introspection keeps the access rule of its supertype for #roles"() {
        given:
        assert BeanIntrospector.SHARED.findIntrospection(account.class).empty
        GraphQL graphQL = graphQL({ request, context -> roles } as GraphQLRolesResolver, [account], indexed)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: balance]]]
        result.errors*.errorType == errors

        where:
        [account, indexed, roles, balance, errors] << [
                [[new UnintrospectedAccounts.Plain("alice", 1), Account],
                 // the annotation of a property takes precedence over that of the class
                 [new UnintrospectedAccounts.AuditedAccount("alice", 1), Account],
                 // the class has the same one as its superclass
                 [new UnintrospectedAccounts.LockedAlike("alice", 1), LockedAccount],
                 [new UnintrospectedAccounts.PlainLocked("alice", 1), LockedAccount],
                 // @Secured is inherited, so the class of the object has it too
                 [new UnintrospectedAccounts.PlainSecured("alice", 1), SecuredAccount],
                 [new UnintrospectedAccounts.Permitted("alice", 1), Account]],
                [[["ADMIN"], 1, []], [["USER"], null, [GraphQLErrorType.FORBIDDEN]]]
        ].combinations { it[0] + it[1] }
    }

    void "an access annotation of a subclass does not apply to a property that its supertype permits to everyone"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> null } as GraphQLRolesResolver, [account], indexed)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { balance } }"))

        then:
        result.data == [accounts: [[balance: 1]]]
        result.errors.isEmpty()

        where:
        account                                                    | indexed
        new UnintrospectedAccounts.RestrictedAnonymous("alice", 1) | AnonymousAccount
        new UnintrospectedAccounts.OverridingAnonymous("alice", 1) | AnonymousAccount
    }

    void "an indexed property of a type whose reflection metadata is missing is denied to every user, and its getter is not called"() {
        given: "a class whose methods cannot be reflected, whose property is read through the introspection of its interface"
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, UnreflectableAccounts.accounts(), HasOpenBalance)
        UnreflectableAccount.Calls.COUNT.set(0)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { balance } }"))

        then:
        result.data == [accounts: [[balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]
        UnreflectableAccount.Calls.COUNT.get() == 0
    }

    void "a property of a type whose reflection metadata is missing is denied to every user, and its getter is not called"() {
        given: "a type that is not introspected, whose methods cannot be reflected as a type they declare cannot be loaded"
        // made in Java, as Groovy would reflect the class of an object it passes on
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, UnreflectableAccounts.accounts())
        UnreflectableAccount.Calls.COUNT.set(0)

        when:
        UnreflectableAccounts.loaded().getDeclaredMethods()

        then:
        thrown(NoClassDefFoundError)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { balance } }"))

        then:
        result.data == [accounts: [[balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]
        result.errors*.path == [["accounts", 0, "balance"]]
        UnreflectableAccount.Calls.COUNT.get() == 0
    }

    void "a property whose own access annotation permits everyone is read by #user, though the annotation restricts in general, indexed: #indexed"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> roles } as GraphQLRolesResolver, [new AnonymousAccount("alice", 1)],
                indexed ? AnonymousAccount : null)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: 1]]]
        result.errors.isEmpty()

        where:
        user                | roles    | indexed
        "an anonymous user" | null     | false
        "a user"            | ["USER"] | false
        "an anonymous user" | null     | true
        "a user"            | ["USER"] | true
    }

    void "an access annotation of the type that permits everyone does not lift the restriction of a getter that an interface declares, indexed: #indexed"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> ["USER"] } as GraphQLRolesResolver, [new PermittedInheritingAccount("alice", 1)],
                indexed ? PermittedInheritingAccount : null)

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN]

        where:
        indexed << [false, true]
    }

    void "the access annotation that a property inherits from an interface is checked: #user, #account.class.simpleName"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> roles } as GraphQLRolesResolver, [account])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: "alice", balance: balance]]]
        result.errors*.errorType == errors

        where:
        user               | roles     | account                              | balance | errors
        "a user"           | ["USER"]  | new SecuredInheritingAccount("alice", 1) | null | [GraphQLErrorType.FORBIDDEN]
        "an administrator" | ["ADMIN"] | new SecuredInheritingAccount("alice", 1) | 1    | []
        "a user"           | ["USER"]  | new OverridingAccount("alice", 1)        | 1    | []
    }

    void "an access annotation of #description that the introspection does not carry denies the properties to every user"() {
        given:
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, [account])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { owner balance } }"))

        then:
        result.data == [accounts: [[owner: null, balance: null]]]
        result.errors*.errorType == [GraphQLErrorType.FORBIDDEN, GraphQLErrorType.FORBIDDEN]

        where:
        description    | account
        "an interface" | new RestrictedAssetAccount("alice", 1)
        "a superclass" | new RestrictedBaseAccount("alice", 1)
    }

    void "a rule that an annotation names twice is read once: #account.class.simpleName"() {
        given: "types that are not introspected, whose annotations are read by reflection"
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, [account])

        when:
        ExecutionResult result = graphQL.execute(input("{ accounts { balance } }"))

        then:
        result.data == [accounts: [[balance: balance]]]
        result.errors*.errorType == errors

        where:
        account                              | balance | errors
        new TwiceSecuredAccount("alice", 1)  | null    | [GraphQLErrorType.FORBIDDEN]
        new TwiceAnonymousAccount("alice", 1) | 1      | []
    }

    /**
     * @param indexed the class whose properties the index of the processor binds the fields to, if any
     */
    private static GraphQL graphQL(GraphQLRolesResolver resolver, List<Object> accounts, Class<?> indexed = null) {
        def factory = indexed == null ? MicronautBeanPropertyDataFetcher.factory(resolver)
                : MicronautBeanPropertyDataFetcher.factory([(indexed.name): [owner: "owner", balance: "balance"]], resolver)
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(factory))
                .type("Query", builder -> builder.dataFetcher("accounts", env -> accounts))
                .build()
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring)).build()
    }

    private static ExecutionInput input(String query) {
        return ExecutionInput.newExecutionInput(query)
                .graphQLContext([(GraphQLRequest): GraphQLRequest.builder(query).build()])
                .build()
    }

    @Introspected
    static class Account {
        final String owner
        private final Integer balance

        Account(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    @RolesAllowed("ADMIN")
    static class LockedAccount {
        private final String owner
        private final Integer balance

        LockedAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @PermitAll
        String getOwner() {
            return owner
        }

        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class Statement {
        final String owner
        private final Integer balance
        private final LocalDate opened

        Statement(String owner, Integer balance, LocalDate opened) {
            this.owner = owner
            this.balance = balance
            this.opened = opened
        }

        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }

        @Format("dd/MM/yyyy")
        LocalDate getOpened() {
            return opened
        }
    }

    @Introspected(annotationMetadata = false)
    static class BareAccount {
        final String owner
        private final Integer balance

        BareAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }
    }

    @Introspected(excludes = "balance")
    static class ExcludedAccount {
        final String owner
        private final Integer balance

        ExcludedAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }
    }

    /**
     * An access annotation of an application, which can be given to a parameter.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface AdminOnly {
    }

    @Introspected
    static class ConstructedAccount {
        final String owner
        private final Integer balance

        ConstructedAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        Integer getBalance() {
            return balance
        }
    }

    /**
     * An access annotation that an introspection has and reflection does not find.
     */
    @Retention(RetentionPolicy.CLASS)
    @RolesAllowed("ADMIN")
    static @interface CompiledAdminOnly {
    }

    @Introspected
    static class CompiledParameterAccount {
        final String owner
        private final Integer balance

        CompiledParameterAccount(String owner, @CompiledAdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class ConstructedSubAccount extends ConstructedAccount {
        ConstructedSubAccount(String owner, Integer balance) {
            super(owner, balance)
        }
    }

    static class UnnamedAccount {
        final String owner
        final Integer balance

        UnnamedAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }
    }

    @Introspected
    static class UnnamedSubAccount extends UnnamedAccount {
        UnnamedSubAccount(String owner, Integer balance) {
            super(owner, balance)
        }
    }

    @Introspected
    static class TwoConstructorsAccount {
        final String owner
        final Integer balance

        TwoConstructorsAccount(String owner, @AdminOnly Integer limit) {
            this.owner = owner
            this.balance = 0
        }

        TwoConstructorsAccount(String owner, @AdminOnly Long balance) {
            this.owner = owner
            this.balance = balance.intValue()
        }
    }

    @Introspected(constructors = true)
    static class DescribedAccount {
        final String owner
        final Integer balance

        DescribedAccount(String owner, @AdminOnly Integer limit) {
            this.owner = owner
            this.balance = 0
        }

        DescribedAccount(String owner, @AdminOnly Long balance) {
            this.owner = owner
            this.balance = balance.intValue()
        }
    }

    @Introspected
    static class CreatorAccount {
        final String owner
        final Integer balance

        CreatorAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Creator
        static CreatorAccount of(String owner, @AdminOnly Integer limit) {
            new CreatorAccount(owner, 0)
        }
    }

    /**
     * An access annotation of an application, which permits everyone.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @PermitAll
    static @interface Everyone {
    }

    /**
     * An access annotation that permits everyone, which an introspection has and reflection does not find.
     */
    @Retention(RetentionPolicy.CLASS)
    @PermitAll
    static @interface Compiled {
    }

    /**
     * A creator annotation of an application.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Creator
    static @interface Maker {
    }

    /**
     * An annotation that has nothing to do with creators.
     */
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Audit {
    }

    @Introspected
    static class MadeAccount {
        final String owner
        final Integer balance

        @Maker
        @Audit
        MadeAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Audit
        static MadeAccount of(String name, Integer amount) {
            new MadeAccount(name, amount)
        }
    }

    @Introspected
    static class JacksonAccount {
        final String owner
        final Integer balance

        @JsonCreator
        JacksonAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        static JacksonAccount of(String name, Integer amount) {
            new JacksonAccount(name, amount)
        }
    }

    /**
     * A mapper adds the annotation of a creator to the one of the constructor.
     */
    @Introspected
    static class MappedAccount {
        final String owner
        final Integer balance

        @MappedCreator
        MappedAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        static MappedAccount of(String name, Integer amount) {
            new MappedAccount(name, amount)
        }
    }

    @Introspected
    static class MappedAuditedAccount {
        final String owner
        final Integer balance

        @MappedCreator
        MappedAuditedAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Audit
        static MappedAuditedAccount of(@Audit String name, @Audit Integer amount) {
            new MappedAuditedAccount(name, amount)
        }
    }

    /**
     * A transformer replaces the annotation of the constructor with the one of a creator.
     */
    @Introspected
    static class ReplacedAccount {
        final String owner
        final Integer balance

        @ReplacedCreator
        ReplacedAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        static ReplacedAccount of(String name, Integer amount) {
            new ReplacedAccount(name, amount)
        }
    }

    /**
     * The method accepts more than the constructor.
     */
    @Introspected
    static class ReplacedWiderAccount {
        final String owner
        final Integer balance

        @ReplacedCreator
        ReplacedWiderAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        static ReplacedWiderAccount of(String name, @Audit Number amount) {
            new ReplacedWiderAccount(name, amount.intValue())
        }
    }

    static abstract class AccountHelper<P extends Number> {
        ReplacedGenericAccount of(String name, @Audit P amount) {
            new ReplacedGenericAccount(name, amount.intValue())
        }
    }

    /**
     * The companion object inherits a method that accepts another type than the constructor.
     */
    @Introspected
    static class ReplacedGenericAccount {
        public static final Companion Companion = new Companion()

        final String owner
        final Integer balance

        @ReplacedCreator
        ReplacedGenericAccount(String owner, @AdminOnly Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        static class Companion extends AccountHelper<Double> {
        }
    }

    @Introspected
    static class InterceptedAccount extends OpenAccount {
        InterceptedAccount(String owner, Integer balance) {
            super(owner, balance)
        }

        @Override
        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }
    }

    static class PlainAccount {
        final String owner
        private final Integer balance

        PlainAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @RolesAllowed("ADMIN")
        Integer getBalance() {
            return balance
        }
    }

    static class TwiceSecuredAccount {
        final String owner
        private final Integer balance

        TwiceSecuredAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Secured(["ADMIN", "ADMIN"])
        Integer getBalance() {
            return balance
        }
    }

    static class TwiceAnonymousAccount {
        final String owner
        private final Integer balance

        TwiceAnonymousAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Secured(["isAnonymous()", "isAnonymous()"])
        Integer getBalance() {
            return balance
        }
    }

    interface HasBalance {
        @RolesAllowed("ADMIN")
        Integer getBalance()
    }

    @Introspected
    static class InheritingAccount implements HasBalance {
        final String owner
        private final Integer balance

        InheritingAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Override
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class FormattedInheritingAccount implements HasBalance {
        final String owner
        private final Integer balance

        FormattedInheritingAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Override
        @io.micronaut.core.convert.format.Format("0")
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class PermittedFieldAccount {
        final String owner
        @Everyone
        private final Integer balance

        PermittedFieldAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class RestrictedFieldAccount {
        final String owner
        @AdminOnly
        private final Integer balance

        RestrictedFieldAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class CompiledAccount {
        final String owner
        private final Integer balance

        CompiledAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Compiled
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class AnonymousAccount {
        final String owner
        private final Integer balance

        AnonymousAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Secured("isAnonymous()")
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    @PermitAll
    static class PermittedInheritingAccount implements HasBalance {
        final String owner
        private final Integer balance

        PermittedInheritingAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Override
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class OpenAccount {
        final String owner
        protected final Integer balance

        OpenAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static interface OwnedAccount {
        String getOwner()

        Integer getBalance()
    }

    @Introspected
    @Secured("ADMIN")
    static class SecuredAccount {
        private final String owner
        private final Integer balance

        SecuredAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @PermitAll
        String getOwner() {
            return owner
        }

        Integer getBalance() {
            return balance
        }
    }

    interface HasSecuredBalance {
        @Secured("ADMIN")
        Integer getBalance()
    }

    @Introspected
    static class SecuredInheritingAccount implements HasSecuredBalance {
        final String owner
        private final Integer balance

        SecuredInheritingAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Override
        Integer getBalance() {
            return balance
        }
    }

    @Introspected
    static class OverridingAccount implements HasSecuredBalance {
        final String owner
        private final Integer balance

        OverridingAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }

        @Override
        @Secured("USER")
        Integer getBalance() {
            return balance
        }
    }

    @RolesAllowed("ADMIN")
    interface RestrictedAsset {
    }

    @RolesAllowed("ADMIN")
    static class RestrictedBase {
    }

    @Introspected
    static class RestrictedAssetAccount implements RestrictedAsset {
        final String owner
        final Integer balance

        RestrictedAssetAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }
    }

    @Introspected
    static class RestrictedBaseAccount extends RestrictedBase {
        final String owner
        final Integer balance

        RestrictedBaseAccount(String owner, Integer balance) {
            this.owner = owner
            this.balance = balance
        }
    }
}
