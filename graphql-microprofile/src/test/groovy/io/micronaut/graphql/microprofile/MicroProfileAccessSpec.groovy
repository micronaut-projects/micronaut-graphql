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

import graphql.ExecutionResult
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import io.micronaut.inject.BeanDefinition

import java.nio.file.Path

/**
 * The access annotations of the APIs and the model classes of MicroProfile GraphQL, which name,
 * leave out and annotate the fields of the output and the input apart.
 */
class MicroProfileAccessSpec extends CompilingSpec {

    static final String TYPES = '''
        package test;

        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.security.annotation.Secured;
        import jakarta.annotation.security.*;
        import java.util.List;
        import org.eclipse.microprofile.graphql.*;

        interface Owned { @Secured("USER") String getId(); }

        interface Audited { @RolesAllowed("ADMIN") String audit(Hero hero); }
        '''

    static final String HERO = '''
        @Introspected record Hero(String id) { }
        '''

    static final String API = '''
        @GraphQLApi
        class Api {
            @Query public Hero hero() { return null; }
        }
        '''

    static final String INPUT_API = '''
        @GraphQLApi
        class Api {
            @Query public String ping() { return ""; }
            @Mutation public String save(Hero hero) { return ""; }
        }
        '''

    void "an access annotation that #description does not inherit fails the build"() {
        when:
        compile("test.Api", TYPES + HERO + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The access annotation of test.Audited" + member + ", which " + extended + ", as the annotation is not inherited.")

        where:
        description                       | member   | extended                                                                           | source
        "a query"                         | ".audit" | "the resolver method overrides, does not apply to it"                              | '@GraphQLApi class Api implements Audited { @Query public String audit(Hero hero) { return ""; } }'
        "a field of its source"           | ".audit" | "the resolver method overrides, does not apply to it"                              | '@GraphQLApi class Api implements Audited { @Query public String ping() { return ""; } public String audit(@Source Hero hero) { return ""; } }'
        "a query and field of its source" | ".audit" | "the resolver method overrides, does not apply to it"                              | '@GraphQLApi class Api implements Audited { @Query public String audit(@Source Hero hero) { return ""; } }'
    }

    void "the resolver methods are marked as checked"() {
        when:
        BeanDefinition<?> definition = buildBeanDefinition("test.Api", TYPES + HERO + '''
            @GraphQLApi
            class Api implements Audited {
                @Query public Hero hero() { return null; }
                @Mutation public String save(Hero hero) { return ""; }
                @Query @RolesAllowed("ADMIN") public String audit(@Source Hero hero) { return ""; }
                public List<String> notes(@Source List<Hero> heroes) { return List.of(); }
            }
            ''')

        then:
        definition.executableMethods*.methodName as Set == ["hero", "save", "audit", "notes"] as Set
        definition.executableMethods.every { it.hasDeclaredAnnotation(GraphQLAccessChecked) }
    }

    void "an access annotation of a model class that is not checked for the output fails the build: #description"() {
        when:
        compile("test.Api", TYPES + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                                      | message                                                                                                                                     | source
        "a component that @Name names"                   | "The component id of test.Hero has an access annotation that the accessor does not have, so it has no effect on the field Hero.key. Put an access annotation on the accessor method id()" | API + '@Introspected record Hero(@Name("key") @RolesAllowed("ADMIN") String id) { public String id() { return id; } }'
        "a component whose field a @Source method is"    | "The property id of test.Hero has an access annotation, which has no effect, as a @Field method resolves the field Hero.key"                | '@GraphQLApi class Api { @Query public Hero hero() { return null; } @Name("key") public String other(@Source Hero hero) { return ""; } } @Introspected record Hero(@Name("key") @RolesAllowed("ADMIN") String id) { public String id() { return id; } }'
        "a property whose field a @Source method is"     | "The property id of test.Hero has an access annotation, which has no effect, as a @Field method resolves the field Hero.key"                | '@GraphQLApi class Api { @Query public Hero hero() { return null; } @Name("key") public String other(@Source Hero hero) { return ""; } } @Introspected class Hero { @Name("key") @RolesAllowed("ADMIN") public String getId() { return ""; } }'
        "an expression"                                  | "The property id of test.Hero has a @Secured rule that is an expression"                                                                    | API + '@Introspected class Hero { @Name("key") @Secured("#{ user != null }") public String getId() { return ""; } }'
        "two rules, one on the getter, one on the setter" | "The property id of test.Hero has both @RolesAllowed and @Secured with rules of its own"                                                   | API + '@Introspected class Hero { @RolesAllowed("ADMIN") public String getId() { return ""; } @Secured("USER") public void setId(String id) { } }'
    }

    void "the access annotation of a property takes the place of an inherited one, with #description"() {
        when:
        Path classes = compile("test.Api", TYPES + API + source)

        then:
        schema(classes).contains("hero: Hero")

        where:
        description                   | source
        "@Name on the getter"         | '@Introspected class Hero implements Owned { @Name("key") @RolesAllowed("ADMIN") public String getId() { return ""; } }'
        "@Name on the field"          | '@Introspected class Hero implements Owned { @Name("key") private String id; @RolesAllowed("ADMIN") public String getId() { return id; } }'
        "@Name on the parameter"      | '@Introspected class Hero implements Owned { private final String id; Hero(@Name("key") String id) { this.id = id; } @RolesAllowed("ADMIN") public String getId() { return id; } }'
        "@Id on the getter"           | '@Introspected class Hero implements Owned { @Id @RolesAllowed("ADMIN") public String getId() { return ""; } }'
    }

    void "an access annotation of a model class that only an input type is bound to fails the build: #description"() {
        when:
        compile("test.Api", TYPES + INPUT_API + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(what + " has an access annotation, which has no effect on the input " + input + ". Annotate the resolver method that takes the input")

        where:
        description                              | what                                     | input                 | source
        "on a class with @Input"                 | "test.Hero"                              | "type HeroData"       | '@Introspected @Input("HeroData") @RolesAllowed("ADMIN") class Hero { private String id; public String getId() { return id; } public void setId(String id) { this.id = id; } }'
        "on a setter that @Name names"           | "The property id of test.Hero"           | "field HeroInput.key" | '@Introspected class Hero { private String id; public String getId() { return id; } @Name("key") @RolesAllowed("ADMIN") public void setId(String id) { this.id = id; } }'
        "on a setter without a getter"           | "The property id of test.Hero"           | "field HeroInput.id"  | '@Introspected class Hero { private String id; @RolesAllowed("ADMIN") public void setId(String id) { this.id = id; } }'
        "on a getter with @Ignore"               | "The property id of test.Hero"           | "field HeroInput.id"  | '@Introspected class Hero { private String id; @Ignore @RolesAllowed("ADMIN") public String getId() { return id; } public void setId(String id) { this.id = id; } }'
        "on a field that @Name names"            | "The property id of test.Hero"           | "field HeroInput.key" | '@Introspected class Hero { @Name("key") @Role private String id; public String getId() { return id; } public void setId(String id) { this.id = id; } } @RolesAllowed("ADMIN") @interface Role { }'
        "on a component that @Name names"        | "The property id of test.Hero"           | "field HeroInput.key" | '@Introspected record Hero(@Name("key") @RolesAllowed("ADMIN") String id) { }'
        "on a property with @DefaultValue"       | "The property id of test.Hero"           | "field HeroInput.id"  | '@Introspected class Hero { private String id; public String getId() { return id; } @DefaultValue("a") @RolesAllowed("ADMIN") public void setId(String id) { this.id = id; } }'
    }

    void "a property that @Ignore leaves out of the input type gives no error or warning: #description"() {
        given:
        List<String> warnings = []

        when:
        compile("test.Api", TYPES + INPUT_API + source, warnings)

        then:
        warnings.findAll { it.contains("access annotation") }.isEmpty()

        where:
        description        | source
        "on its setter"    | '@Introspected class Hero { private String id; private String name; @RolesAllowed("ADMIN") public String getId() { return id; } @Ignore public void setId(String id) { this.id = id; } public String getName() { return name; } public void setName(String name) { this.name = name; } }'
        "on its field"     | '@Introspected class Hero { @Ignore private String id; private String name; @RolesAllowed("ADMIN") public String getId() { return id; } public void setId(String id) { this.id = id; } public String getName() { return name; } public void setName(String name) { this.name = name; } }'
    }

    void "an access annotation on the #accessor of a property restricts the output, and gives a warning for the input"() {
        given:
        List<String> warnings = []

        when: "MicroProfile GraphQL reads its own annotations for the output on a getter, and for the input on a setter"
        Path classes = compile("test.Api", TYPES + '''
            @GraphQLApi
            class Api {
                @Query public Hero hero() { Hero hero = new Hero(); hero.setId("1"); return hero; }
                @Mutation public String save(Hero hero) { return hero.getId(); }
            }
            ''' + source, warnings)

        then:
        warnings.findAll { it.contains("access annotation") }.size() == 1
        warnings.any { it.contains("The property id of test.Hero has an access annotation, which has no effect on the input field HeroInput.newKey: it is checked only when the class is read as output") }

        when:
        ApplicationContext context = start([:], classes)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        ExecutionResult read = executor.execute(GraphQLRequest.builder("{ hero { key } }").build()).toCompletableFuture().get()
        ExecutionResult written = executor.execute(GraphQLRequest.builder('mutation { save(hero: { newKey: "2" }) }').build())
                .toCompletableFuture().get()

        then:
        read.data == [hero: [key: null]]
        read.errors*.errorType*.toString() == ["UNAUTHORIZED"]
        written.data == [save: "2"]

        cleanup:
        context?.close()

        where:
        accessor | source
        "getter" | '@Introspected class Hero { private String id; @Name("key") @RolesAllowed("ADMIN") public String getId() { return id; } @Name("newKey") public void setId(String id) { this.id = id; } }'
        "setter" | '@Introspected class Hero { private String id; @Name("key") public String getId() { return id; } @Name("newKey") @RolesAllowed("ADMIN") public void setId(String id) { this.id = id; } }'
    }
}
