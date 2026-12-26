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
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import io.micronaut.inject.BeanDefinition
import jakarta.annotation.security.RolesAllowed
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The access annotations of resolver methods and of the types they return, and those that they
 * inherit.
 */
class AccessAnnotationsSpec extends AbstractTypeElementSpec {

    @TempDir
    Path directory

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

        @Inherited @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("ADMIN")
        @interface InheritedAdminOnly {}

        @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.FIELD) @Secured("USER")
        @interface UserField {}

        @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD) @RolesAllowed("ADMIN")
        @interface AdminMethod {}

        @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.PARAMETER) @RolesAllowed("ADMIN")
        @interface AdminParameter {}
        '''

    static final String OWN = '@Introspected record Account(@Own String id) { public String id() { return id; } }'

    static final String HIDDEN = 'class Hidden { private @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Own {} }'

    static final String RESOLVER = 'public @Query @Nullable String audit() { return null; }'

    static final String EXPRESSION = " has a @Secured rule that is an expression, which the rules of a property do not support. Use roles, isAuthenticated(), isAnonymous() or denyAll()"
    static final String RESOLVER_EXPRESSION = "The @Secured rule of a resolver method is an expression, which resolver methods do not support. Use roles, isAuthenticated(), isAnonymous() or denyAll()"
    static final String RESOLVER_MIXED = "The resolver method, or its bean, has both @RolesAllowed and @Secured with rules of its own, which cannot be combined. Use one of them"
    static final String MIXED = " has both @RolesAllowed and @Secured with rules of its own, which cannot be combined. Use one of them"

    void "an access annotation of a method that a resolver method overrides, and does not inherit, fails the build: #description"() {
        when:
        build(source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The access annotation of " + method + ", which the resolver method overrides, does not apply to it, as the annotation is not inherited."
                + " Put an access annotation on the resolver method")

        where:
        description                              | method               | source
        "a method of an interface"               | "test.Audited.audit" | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "a method of a superclass"               | "test.Base.audit"    | 'class Base { @DenyAll public @Nullable String audit() { return null; } } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "with an annotation of the application"  | "test.Audited.audit" | 'interface Audited { @AdminOnly @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "a method of an interface's interface"   | "test.Audited.audit" | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } interface Logged extends Audited { } @GraphQLApi class Api implements Logged { ' + RESOLVER + ' }'
        "a method of a generic superclass"       | "test.Base.audit"    | 'abstract class Base<T> { @RolesAllowed("ADMIN") abstract @Nullable String audit(@Nullable T of); } @GraphQLApi class Api extends Base<String> { @Query @Nullable String audit(@Nullable String of) { return null; } }'
        "for a method that the bean inherits"    | "test.Audited.audit" | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } class Base { ' + RESOLVER + ' } @GraphQLApi class Api extends Base implements Audited { }'
        "with another one that is inherited"     | "test.Audited.audit" | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } interface Logged { @Secured("USER") @Nullable String audit(); } @GraphQLApi class Api implements Logged, Audited { ' + RESOLVER + ' }'
        "with an annotation of the bean"         | "test.Audited.audit" | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } @GraphQLApi @RolesAllowed("USER") class Api implements Audited { ' + RESOLVER + ' }'
    }

    void "an access annotation of a superclass or an interface that a bean does not inherit fails the build: #description"() {
        when:
        build(source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The access annotation of " + type + ", which test.Api extends or implements, does not apply to the resolver method, as the annotation is not inherited."
                + " Put an access annotation on the class or on the method")

        where:
        description                              | type           | source
        "a superclass"                           | "test.Base"    | '@RolesAllowed("ADMIN") class Base { } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "the superclass of an inherited method"  | "test.Base"    | '@RolesAllowed("ADMIN") class Base { ' + RESOLVER + ' } @GraphQLApi class Api extends Base { }'
        "an interface"                           | "test.Audited" | '@DenyAll interface Audited { } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "an interface of a superclass"           | "test.Audited" | '@AdminOnly interface Audited { } class Base implements Audited { } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "with another one that is inherited"     | "test.Audited" | '@RolesAllowed("ADMIN") interface Audited { } @Secured("USER") class Base { } @GraphQLApi class Api extends Base implements Audited { ' + RESOLVER + ' }'
    }

    void "an unsupported rule that a bean inherits fails the build, as one of its own does: #description"() {
        when:
        build(source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                     | message             | source
        "an expression of its own"      | RESOLVER_EXPRESSION | '@GraphQLApi @Secured("#{ 1 == 1 }") class Api { ' + RESOLVER + ' }'
        "one of a superclass"           | RESOLVER_EXPRESSION | '@Secured("#{ 1 == 1 }") class Base { } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "one of an interface"           | RESOLVER_EXPRESSION | '@Secured("#{ 1 == 1 }") interface Audited { } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "one among roles"               | RESOLVER_EXPRESSION | '@Secured({"ADMIN", "#{ 1 == 1 }"}) class Base { } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "one of an overridden method"   | RESOLVER_EXPRESSION | 'interface Audited { @Secured("#{ 1 == 1 }") @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "one, for an inherited method"  | RESOLVER_EXPRESSION | '@Secured("#{ 1 == 1 }") class Base { ' + RESOLVER + ' } @GraphQLApi class Api extends Base { }'
        "one, with @RolesAllowed"       | RESOLVER_EXPRESSION | '@Secured("#{ 1 == 1 }") class Base { } @GraphQLApi @RolesAllowed("ADMIN") class Api extends Base { ' + RESOLVER + ' }'
        "@Secured, with @RolesAllowed"  | RESOLVER_MIXED      | '@Secured("USER") class Base { } @GraphQLApi @RolesAllowed("ADMIN") class Api extends Base { ' + RESOLVER + ' }'
    }

    void "an access annotation that restricts nothing, is inherited, or has another in its place compiles: #description"() {
        when:
        BeanDefinition<?> definition = build(source)

        then:
        definition.executableMethods.findAll { it.methodName == "audit" }.size() == 1

        where:
        description                                     | source
        "@PermitAll on an overridden method"            | 'interface Audited { @PermitAll @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "@PermitAll on an interface"                    | '@PermitAll interface Audited { } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "@Secured on an overridden method"              | 'interface Audited { @Secured("ADMIN") @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "@Secured on a superclass"                      | '@Secured("ADMIN") class Base { } @GraphQLApi class Api extends Base { ' + RESOLVER + ' }'
        "an inherited annotation of the application"    | 'interface Audited { @InheritedAdminOnly @Nullable String audit(); } @InheritedAdminOnly class Base { } @GraphQLApi class Api extends Base implements Audited { ' + RESOLVER + ' }'
        "one on the resolver method"                    | '@RolesAllowed("ADMIN") interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(); } @GraphQLApi class Api implements Audited { @PermitAll ' + RESOLVER + ' }'
        "one on the bean, for one of an interface"      | '@RolesAllowed("ADMIN") interface Audited { } @GraphQLApi @RolesAllowed("USER") class Api implements Audited { ' + RESOLVER + ' }'
        "one that the resolver method inherits, for one of an interface" | '@RolesAllowed("ADMIN") interface Audited { @Secured("USER") @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "@PermitAll on the method of a restricted interface" | '@RolesAllowed("ADMIN") interface Audited { @PermitAll @Nullable String audit(); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' }'
        "one on a resolver method that the bean inherits" | 'class Base { @RolesAllowed("ADMIN") ' + RESOLVER + ' } @GraphQLApi class Api extends Base { }'
        "one on the resolver method, for an expression on a superclass" | '@Secured("#{ 1 == 1 }") class Base { } @GraphQLApi class Api extends Base { @Secured("ADMIN") ' + RESOLVER + ' }'
        "one on the bean, for an expression on a superclass" | '@Secured("#{ 1 == 1 }") class Base { } @GraphQLApi @Secured("ADMIN") class Api extends Base { ' + RESOLVER + ' }'
        "@DenyAll on the bean, for an expression on a superclass" | '@Secured("#{ 1 == 1 }") class Base { } @GraphQLApi @DenyAll class Api extends Base { ' + RESOLVER + ' }'
        "one on the resolver method, for two rules of its bean" | '@Secured("USER") class Base { } @GraphQLApi @RolesAllowed("ADMIN") class Api extends Base { @Secured("ADMIN") ' + RESOLVER + ' }'
        "one on another method with the same name"      | 'interface Audited { @RolesAllowed("ADMIN") @Nullable String audit(int year); } @GraphQLApi class Api implements Audited { ' + RESOLVER + ' public @Nullable String audit(int year) { return null; } }'
    }

    void "each resolver method is marked as checked"() {
        when:
        BeanDefinition<?> definition = build('class Base { ' + RESOLVER + ' } @GraphQLApi class Api extends Base { @Query @Nullable String own() { return null; } }')

        then:
        definition.executableMethods.size() == 2
        definition.executableMethods.every { it.hasDeclaredAnnotation(GraphQLAccessChecked) }
    }

    void "an access annotation of an output type, or of its property, that no rule can be read from fails the build: #description"() {
        when:
        build('@GraphQLApi class Api { @Query @Nullable Account account() { return null; } } ' + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                               | message                                                                | source
        "an expression on a property"             | "The property id of test.Account" + EXPRESSION | '@Introspected class Account { @Secured("#{ 1 == 1 }") public String getId() { return ""; } }'
        "an expression among roles"               | "The property id of test.Account" + EXPRESSION | '@Introspected class Account { @Secured({"ADMIN", "#{ 1 == 1 }"}) public String getId() { return ""; } }'
        "an expression that a property inherits"  | "The property id of test.Account" + EXPRESSION | 'interface Owned { @Secured("#{ 1 == 1 }") String getId(); } @Introspected class Account implements Owned { public String getId() { return ""; } }'
        "an expression on a type"                 | "test.Account" + EXPRESSION                    | '@Introspected @Secured("#{ 1 == 1 }") class Account { public String getId() { return ""; } }'
        "an expression that a type inherits"      | "test.Account" + EXPRESSION                    | '@Secured("#{ 1 == 1 }") class Base { } @Introspected class Account extends Base { public String getId() { return ""; } }'
        "@RolesAllowed and @Secured on a property" | "The property id of test.Account" + MIXED                             | '@Introspected class Account { @RolesAllowed({"ADMIN", "USER"}) @Secured("ADMIN") public String getId() { return ""; } }'
        "@RolesAllowed on a getter, @Secured on its field" | "The property id of test.Account" + MIXED                    | '@Introspected class Account { @UserField private String id = ""; @RolesAllowed("ADMIN") public String getId() { return id; } }'
        "@RolesAllowed and @Secured on a type"    | "test.Account" + MIXED                                                 | '@Introspected @RolesAllowed("ADMIN") @Secured("isAuthenticated()") class Account { public String getId() { return ""; } }'
        "@RolesAllowed on a type that inherits @Secured" | "test.Account" + MIXED                                          | '@Secured("USER") class Base { } @Introspected @RolesAllowed("ADMIN") class Account extends Base { public String getId() { return ""; } }'
    }

    void "access annotations of an output type, or of its property, with one rule compile: #description"() {
        when:
        BeanDefinition<?> definition = build('@GraphQLApi class Api { @Query @Nullable Account account() { return null; } } ' + source)

        then:
        definition.executableMethods.size() == 1

        where:
        description                                     | source
        "@RolesAllowed and @Secured with the same roles" | '@Introspected @RolesAllowed("ADMIN") @Secured("ADMIN") class Account { @RolesAllowed("USER") @Secured("USER") public String getId() { return ""; } }'
        "@RolesAllowed on a property that inherits @Secured" | 'interface Owned { @Secured("USER") String getId(); } @Introspected class Account implements Owned { @RolesAllowed("ADMIN") public String getId() { return ""; } }'
        "@RolesAllowed on a record's accessor that inherits @Secured" | 'interface Owned { @Secured("USER") String id(); } @Introspected record Account(String id) implements Owned { @RolesAllowed("ADMIN") public String id() { return id; } }'
        "@RolesAllowed on a property of a type with @Secured" | '@Introspected @Secured("USER") class Account { @RolesAllowed("ADMIN") public String getId() { return ""; } }'
    }

    void "an access annotation of a record component that the accessor does not have fails the build: #description"() {
        when:
        build('@GraphQLApi class Api { @Query @Nullable Account account() { return null; } } ' + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The component id of test.Account has an access annotation that the accessor does not have, so it has no effect on the field Account.id."
                + " Put an access annotation on the accessor method id()")

        where:
        description                              | source
        "@RolesAllowed"                          | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { public String id() { return id; } }'
        "@Secured"                               | '@Introspected record Account(@Secured("isAuthenticated()") String id) { public String id() { return id; } }'
        "@DenyAll by its qualified name"         | '@Introspected record Account(@jakarta.annotation.security.DenyAll String id) { public String id() { return id; } }'
        "an annotation that applies to methods"  | '@Introspected record Account(@AdminMethod String id) { public String id() { return id; } }'
        "one that the record declares"           | '@Introspected record Account(@Own String id) { public String id() { return id; } @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Own {} }'
        "one of two components"                  | '@Introspected record Account(@PermitAll String name, @RolesAllowed("ADMIN") String id) { public String name() { return name; } public String id() { return id; } }'
        "@Secured with a constant"               | '@Introspected record Account(@Secured(io.micronaut.security.rules.SecurityRule.DENY_ALL) String id) { public String id() { return id; } }'
        "one that an interface declares"         | '@Introspected record Account(@Own String id) implements Owner { public String id() { return id; } } interface Owner { @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Own {} }'
        "an annotation with an alias for roles"  | '@Introspected record Account(@HasRole("ADMIN") String id) { public String id() { return id; } } @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD) @interface HasRole { @io.micronaut.context.annotation.AliasFor(annotation = Secured.class, member = "value") String value(); }'
        "an alias by way of another annotation"  | '@Introspected record Account(@HasOne(name = "isAnonymous()", role = "ADMIN") String id) { public String id() { return id; } } @interface HasRole { @io.micronaut.context.annotation.AliasFor(annotation = Secured.class, member = "value") String value(); } @Target(ElementType.METHOD) @interface HasOne { String name(); @io.micronaut.context.annotation.AliasFor(annotation = HasRole.class, member = "value") String role(); }'
        "one of two aliases of an annotation"    | '@Introspected record Account(@HasOne(name = "isAnonymous()", role = "ADMIN") String id) { public String id() { return id; } } @interface HasRole { String label(); @io.micronaut.context.annotation.AliasFor(annotation = Secured.class, member = "value") String value(); } @Target(ElementType.METHOD) @interface HasOne { @io.micronaut.context.annotation.AliasFor(annotation = HasRole.class, member = "label") String name(); @io.micronaut.context.annotation.AliasFor(annotation = HasRole.class, member = "value") String role(); }'
        "@Secured that permits everyone"         | '@Introspected record Account(@Secured(io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS) String id) { public String id() { return id; } }'
        "an alias that permits everyone"         | '@Introspected record Account(@HasRole("isAnonymous()") String id) { public String id() { return id; } } @Target(ElementType.METHOD) @interface HasRole { @io.micronaut.context.annotation.AliasFor(annotation = Secured.class, member = "value") String value(); }'
        "an alias of an annotation with roles"   | '@Introspected record Account(@HasRole("isAnonymous()") String id) { public String id() { return id; } } @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface HasRole { @io.micronaut.context.annotation.AliasFor(annotation = Secured.class, member = "value") String value(); }'
        "an alias of one with roles"             | '@Introspected record Account(@Named("id") String id) { public String id() { return id; } } @RolesAllowed("ADMIN") @interface Admin { String name(); } @Target(ElementType.METHOD) @interface Named { @io.micronaut.context.annotation.AliasFor(annotation = Admin.class, member = "name") String value(); }'
        "one named as the record"                | 'interface Owner { @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Account {} } @Introspected record Account(@Account String id) implements Owner { public String id() { return id; } }'
        "a comment within the accessor"          | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { public String id /* of (the) account */ // line (\n () { return id; } }'
        "a Unicode escape in the accessor"       | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { public String \\u0069d() { return id; } }'
        "an array, in an unusual layout"         | '@Introspected record Account(@AdminMethod @Deprecated String... id) { public String\n id (/* none */) [] { return id; } }'
        "one that applies to parameters only"    | '@Introspected record Account(@AdminParameter String id) { }'
        "the accessor of an interface has one"   | 'interface Owned { @Secured("USER") String id(); } @Introspected record Account(@RolesAllowed("ADMIN") String id) implements Owned { public String id() { return id; } }'
    }

    void "a record component whose access annotation applies, restricts nothing, or has another in its place compiles: #description"() {
        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Account", TYPES + source
                + ' @GraphQLApi class Api { @Query @Nullable Account account() { return null; } }')

        then:
        introspection.getRequiredProperty("id", String).hasStereotype(RolesAllowed) == restricted

        where:
        description                               | restricted | source
        "with a generated accessor"               | true       | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { String upper() { return id().toUpperCase(); } }'
        "one that applies to any element"         | true       | '@Introspected record Account(@AdminOnly String id) { public String id() { return id; } }'
        "one that applies to fields only"         | true       | '@Introspected record Account(@UserRolesField String id) { public String id() { return id; } } @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.FIELD) @RolesAllowed("USER") @interface UserRolesField {}'
        "one on the accessor too"                 | true       | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { @RolesAllowed("USER") public String id() { return id; } }'
        "@PermitAll on the accessor"              | false      | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { @PermitAll public String id() { return id; } }'
        "@PermitAll"                              | false      | '@Introspected record Account(@PermitAll String id) { public String id() { return id; } }'
        "one of its own that permits everyone"    | false      | '@Introspected record Account(@Everyone String id) { public String id() { return id; } } @Target(ElementType.METHOD) @Secured("isAnonymous()") @interface Everyone {}'
        "another annotation of an interface"      | false      | '@Introspected record Account(@Own String id, @Owner.Own @Deprecated String name) implements Owner { public String id() { return id; } public String name() { return name; } } interface Owner { @Target(ElementType.METHOD) @interface Own {} }'
        "another annotation of the same name"     | false      | '@Introspected record Account(@RolesAllowed String id) { public String id() { return id; } @Target(ElementType.METHOD) @interface RolesAllowed {} }'
        "a method with parameters"                | true       | '@Introspected record Account(@RolesAllowed("ADMIN") String id) { public String id(String prefix) { return prefix + id(); } }'
    }

    void "an annotation of a component is an access annotation if one that its name may stand for is: #description"() {
        when:
        String source = """
            package test;

            $imports
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import jakarta.annotation.security.RolesAllowed;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Target;

            @GraphQLApi class Api { @Query Outer.Account account() { return null; } }
            class Restricted { @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Own {} @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Native {} }
            class Unrestricted { @Target(ElementType.METHOD) @interface Own {} }
            $types
            """
        String failure = null
        try {
            buildBeanDefinition("test.Api", source)
        } catch (RuntimeException e) {
            failure = e.message
        }

        then:
        fails ? failure.contains('The component id of test.Outer$Account has an access annotation that the accessor does not have') : failure == null

        where:
        description                                    | fails | imports                                                   | types
        "not a private one of an imported class"       | true  | "import test.Hidden.*; import test.Restricted.*;"         | "class Hidden { private @interface Own {} } class Outer { $OWN }"
        "not one that an imported class inherits"      | true  | "import test.Heir.*; import test.Restricted.*;"           | "class Heir extends Unrestricted {} class Outer { $OWN }"
        "one that a statically imported class inherits" | false | "import static test.Heir.*;"                             | "class Heir extends Unrestricted {} class Outer { $OWN }"
        "not a private one of a superclass"            | true  | "import test.Restricted.*;"                               | "class Hidden { private @interface Own {} } class Outer extends Hidden { $OWN }"
        "one that may be hidden by an inherited one"   | true  | "import test.Restricted.*;"                              | "class Outer extends Unrestricted { $OWN }"
        "one of the package before an imported package" | false | "import test.Restricted.*;"                              | "@Target(ElementType.METHOD) @interface Own {} class Outer { $OWN }"
        "not an inner class of an imported class"      | true  | "import static test.Holder.*; import test.Restricted.*;"  | "class Holder { class Own {} } class Outer { $OWN }"
        "not one within such an inner class"           | true  | "import static test.Holder.*; import test.Around.*;"      | "class Holder { class Nested { @Target(ElementType.METHOD) @interface Own {} } } class Around { static class Nested extends Restricted {} } class Outer { ${OWN.replace('@Own', '@Nested.Own')} }"
        "one that is imported by its name"             | false | "import test.Unrestricted.Own; import test.Restricted.*;" | "class Outer { $OWN }"
        "one that is written with its package"         | false | "import test.Restricted.*;"                               | "class Outer { ${OWN.replace('@Own', '@test.Unrestricted.Own')} }"
        "one of the name of a superclass's private one" | true | "import test.Unrestricted.Own;"                           | "$HIDDEN class Outer extends Hidden { $OWN }"
        "the same, written with its package"           | false | ""                                                        | "$HIDDEN class Outer extends Hidden { ${OWN.replace('@Own', '@test.Unrestricted.Own')} }"
        "an imported one before one of a module"       | true  | "import module java.base; import test.Restricted.*;"      | "class Outer { ${OWN.replace('@Own', '@Native')} }"
    }

    void "an annotation of a component may be one that a module exports only to the module of the record: #fails"() {
        given:
        Path sources = Files.createDirectories(directory.resolve("sources"))
        [
            "shapes/module-info.java"         : "module shapes { exports shapes.annotations to app; }",
            "shapes/shapes/annotations/Own.java": """
                package shapes.annotations;
                @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD) $annotation public @interface Own {}
                """,
            "app/module-info.java"            : "module app { requires shapes; }",
            "app/app/Api.java"                : """
                package app;

                import module shapes;
                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                @GraphQLApi class Api { @Query Account account() { return null; } }
                $OWN
                """
        ].each { name, text ->
            Files.createDirectories(sources.resolve(name).parent)
            Files.writeString(sources.resolve(name), text)
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream()

        when:
        int result = ToolProvider.getSystemJavaCompiler().run(null, output, output, "-proc:full", "-d", directory.resolve("classes").toString(),
                "-classpath", System.getProperty("java.class.path"), "--module-source-path", sources.toString(), "--module", "app",
                "--add-reads", "app=ALL-UNNAMED", "--add-reads", "shapes=ALL-UNNAMED",
                "-A" + SchemaFiles.MODE_OPTION + "=" + SchemaFiles.CODE_FIRST)

        then:
        (result != 0) == fails
        fails == output.toString().contains('The component id of app.Account has an access annotation that the accessor does not have')

        where:
        annotation                                                | fails
        ""                                                        | false
        '@jakarta.annotation.security.RolesAllowed("ADMIN")'      | true
    }

    void "an access annotation of a component of a nested record that the accessor does not have fails the build"() {
        when:
        build('''
            @GraphQLApi class Api {
                @Query @Nullable Account account() { return null; }
                @Introspected record Account(@Own String id) { public String id() { return id; } }
                @Target(ElementType.METHOD) @RolesAllowed("ADMIN") @interface Own {}
            }
            record Account(String id) { public String id() { return id; } }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('The component id of test.Api$Account has an access annotation that the accessor does not have')
    }

    void "an access annotation of a record component whose field a resolver method resolves fails the build"() {
        when:
        build('''
            @GraphQLApi class Api {
                @Query @Nullable Account account() { return null; }
                @Field @Nullable String id(@Source Account account) { return null; }
            }
            @Introspected record Account(@RolesAllowed("ADMIN") String id) { public String id() { return id; } }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The property id of test.Account has an access annotation, which has no effect, as a @Field method resolves the field Account.id."
                + " Annotate the method instead")
        !e.message.contains("accessor")
    }

    void "an access annotation of a Kotlin property that the getter of its stub does not have fails the build: #description"() {
        when: "kapt gives a stub with it on the parameter of the constructor, or on a method of its own"
        build('@GraphQLApi class Api { @Query @Nullable Account account() { return null; } } ' + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The property $property of test.Account has an access annotation that the getter does not have, so it has no effect on the field Account.$property."
                + " Put an access annotation on the getter, as @get:RolesAllowed")

        where:
        description                 | property  | source
        "of a Boolean property"     | "isId"    | '@Introspected @kotlin.Metadata class Account { private final boolean isId; Account(@AdminOnly boolean isId) { this.isId = isId; } public boolean isId() { return isId; } }'
        "of the constructor"        | "id"      | '@Introspected @kotlin.Metadata class Account { private final String id; Account(@AdminOnly String id) { this.id = id; } public String getId() { return id; } }'
        "of the property"           | "id"      | '@Introspected @kotlin.Metadata class Account { public String getId() { return ""; } @AdminOnly @Deprecated public static void getId$annotations() { } }'
    }

    void "an access annotation of a Kotlin property that its getter has, that restricts nothing, or that no stub tells compiles: #description"() {
        when:
        BeanDefinition<?> definition = build("@GraphQLApi class Api { @Query $type account() { return null; } } $source")

        then:
        definition.executableMethods.size() == 1

        where:
        description                 | type                                                              | source
        "of a library"              | "io.micronaut.graphql.processor.library.@Nullable KotlinAccount"  | ""
        "on the getter"             | "@Nullable Account"                                               | '@Introspected @kotlin.Metadata class Account { private final String id; Account(@AdminOnly String id) { this.id = id; } @RolesAllowed("USER") public String getId() { return id; } }'
        "@PermitAll"                | "@Nullable Account"                                               | '@Introspected @kotlin.Metadata class Account { public String getId() { return ""; } @PermitAll @Deprecated public static void getId$annotations() { } }'
        "in Java"                   | "@Nullable Account"                                               | '@Introspected class Account { private final String id; Account(@AdminOnly String id) { this.id = id; } public String getId() { return id; } }'
    }

    void "a resolver method of a Kotlin class is marked as checked only if the stub tells what it overrides: #description"() {
        when:
        BeanDefinition<?> definition = build(source)

        then:
        definition.executableMethods.find { it.methodName == "audit" }.hasDeclaredAnnotation(GraphQLAccessChecked) == marked

        where: "javac takes a method with a primitive parameter for no override of one whose parameter is a type variable, which Kotlin overrides through a bridge method"
        description                               | marked | source
        "a type argument that is a primitive"     | false  | 'class Base<T> { @RolesAllowed("ADMIN") public @Nullable String audit(T of) { return null; } } @GraphQLApi @kotlin.Metadata class Api extends Base<Integer> { public @Query @Nullable String audit(int of) { return null; } }'
        "with an annotation of its own"           | true   | 'class Base<T> { @RolesAllowed("ADMIN") public @Nullable String audit(T of) { return null; } } @GraphQLApi @kotlin.Metadata class Api extends Base<Integer> { @RolesAllowed("USER") public @Query @Nullable String audit(int of) { return null; } }'
        "one that restricts nothing"              | true   | 'class Base<T> { @PermitAll public @Nullable String audit(T of) { return null; } } @GraphQLApi @kotlin.Metadata class Api extends Base<Integer> { public @Query @Nullable String audit(int of) { return null; } }'
        "an inherited annotation"                 | true   | 'class Base<T> { @Secured("ADMIN") public @Nullable String audit(T of) { return null; } } @GraphQLApi @kotlin.Metadata class Api extends Base<String> { public @Query @Nullable String audit(String of) { return null; } }'
        "another number of parameters"            | true   | 'class Base { @RolesAllowed("ADMIN") public @Nullable String audit(int of, int to) { return null; } } @GraphQLApi @kotlin.Metadata class Api extends Base { public @Query @Nullable String audit(int of) { return null; } }'
        "an overload in Java"                     | true   | 'class Base<T> { @RolesAllowed("ADMIN") public @Nullable String audit(T of) { return null; } } @GraphQLApi class Api extends Base<Integer> { public @Query @Nullable String audit(int of) { return null; } }'
    }

    private BeanDefinition<?> build(String source) {
        return buildBeanDefinition("test.Api", TYPES + source)
    }

    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                return super.getCompilerOptions() + ["-A" + SchemaFiles.MODE_OPTION + "=" + SchemaFiles.CODE_FIRST]
            }
        }
    }
}
