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
package io.micronaut.graphql.processor;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Gives the methods of {@link GraphQLApi} classes the annotations of their contracts: the methods
 * they implement of interfaces that are not {@link GraphQLApi} types themselves. A method takes all
 * the annotations of this library, its parameters' included, or none.
 *
 * @since 6.0.0
 */
final class ResolverContracts {

    private static final String ANNOTATIONS = Query.class.getPackageName() + ".";
    private static final String MAPPER = "io.micronaut.context.annotation.Mapper";
    private static final List<Class<? extends Annotation>> KINDS = List.of(Query.class, Mutation.class, Subscription.class, Field.class);
    /**
     * The annotations of MicroProfile GraphQL that are mapped onto those that declare a resolver
     * method. A method does not take them from an interface.
     */
    private static final List<String> MICROPROFILE = List.of("org.eclipse.microprofile.graphql.Query",
            "org.eclipse.microprofile.graphql.Mutation", "org.eclipse.microprofile.graphql.Source", "io.smallrye.graphql.api.Subscription");

    private ResolverContracts() {
    }

    /**
     * Copies the annotations of the contract of a method onto it, unless the method, or one of its
     * parameters, has one of its own, or a superclass that is a {@link GraphQLApi} class has the method.
     *
     * @param method   a method of a {@link GraphQLApi} class
     * @param context  the visitor context
     * @param reporter what a problem is reported to
     */
    static void apply(MethodElement method, VisitorContext context, ResolverMethodBinder.Reporter reporter) {
        // a Groovy property: its accessor overrides nothing yet, and takes no annotations
        if (method.isSynthetic() && isDeclaredByContract(method)) {
            reporter.fail(method.getOwningType().getName() + " implements " + method.getName() + " of an interface with a property,"
                    + " which takes no annotations from it. Write the getter " + method.getName() + " instead", method.getOwningType());
            return;
        }
        if (isAnnotated(method)) {
            return;
        }
        List<MethodElement> contracts = contracts(method, context);
        if (contracts.isEmpty() || isInherited(method)) {
            return;
        }
        if (contracts.size() > 1) {
            reporter.fail(contracts.stream().map(contract -> contract.getDeclaringType().getName()).collect(Collectors.joining(" and "))
                    + " both declare the resolver method " + method.getName() + " of " + method.getOwningType().getName()
                    + ". Annotate the method of the class, which then takes no annotations from them", method);
        }
        ParameterElement[] parameters = method.getParameters();
        ParameterElement[] declared = contracts.get(0).getParameters();
        copy(contracts.get(0), method);
        for (int i = 0; i < parameters.length; i++) {
            checkOrder(method, parameters[i], declared, i, context, reporter);
            copy(declared[i], parameters[i]);
        }
    }

    /**
     * Says which resolver methods of its contracts no method of a class takes the annotations of,
     * though one has the name, as when a field got another argument. The compiler complains too, but it
     * does not get to when the processor reports an error, such as that no method resolves the
     * field.
     *
     * @param type    a {@link GraphQLApi} class
     * @param context the visitor context
     * @return a message for each such method
     */
    static List<String> unimplemented(ClassElement type, VisitorContext context) {
        // with kapt, checkKapt says why a class takes nothing
        if (type.isAbstract() || type.isInterface() || isStub(type, context)) {
            return List.of();
        }
        return Stream.<ClassElement>iterate(type, Objects::nonNull, superclass -> superclass.getSuperType().orElse(null))
                .flatMap(superclass -> superclass.getInterfaces().stream())
                .flatMap(contract -> contract.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract()).stream())
                .filter(ResolverContracts::isContract)
                .flatMap(contract -> mismatch(type, contract, context))
                .distinct()
                .toList();
    }

    /**
     * @return the message for a contract method that no method of the class is seen to implement,
     * though one has its name. Without a method of the name it is left to the compiler. What
     * implements it may still be what the processor does not see, as a Kotlin delegate is in KSP
     */
    private static Stream<String> mismatch(ClassElement type, MethodElement contract, VisitorContext context) {
        List<MethodElement> methods = type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyConcrete());
        List<MethodElement> namesakes = methods.stream().filter(method -> method.getName().equals(contract.getName())).toList();
        // a method with annotations of its own takes none of the contract, and with the same parameters
        // something else is wrong. A value class mangles the name of the method that implements it
        if (namesakes.isEmpty() || methods.stream().anyMatch(method -> method.getName().startsWith(contract.getName() + "-"))
                || namesakes.stream().anyMatch(method -> method.overrides(contract) || isAnnotated(method)
                || parameterTypes(method).equals(parameterTypes(contract)))) {
            return Stream.empty();
        }
        MethodElement namesake = namesakes.get(0);
        // full names where two types of the signatures have the same simple name
        boolean full = Stream.of(contract, namesake)
                .flatMap(method -> Arrays.stream(method.getParameters()))
                .map(ParameterElement::getGenericType)
                .collect(Collectors.groupingBy(ClassElement::getSimpleName, Collectors.mapping(ClassElement::getName, Collectors.toSet())))
                .values().stream().anyMatch(names -> names.size() > 1);
        Function<ClassElement, String> name = full ? ClassElement::getName : ClassElement::getSimpleName;
        return Stream.of("No method of " + type.getName() + " takes the annotations of " + contract.getGenericReturnType().getSimpleName() + " "
                + signature(contract, name) + " of " + contract.getDeclaringType().getName() + ": its " + signature(namesake, name)
                + " has other parameters" + (context.getLanguage() == VisitorContext.Language.KOTLIN
                ? ". With KSP, override a method that the class implements by delegation" : ""));
    }

    private static List<String> parameterTypes(MethodElement method) {
        return Arrays.stream(method.getParameters())
                .map(ParameterElement::getGenericType)
                .map(type -> type.getName() + "[]".repeat(type.getArrayDimensions()))
                .toList();
    }

    private static String signature(MethodElement method, Function<ClassElement, String> name) {
        return method.getName() + Arrays.stream(method.getParameters())
                .map(parameter -> name.apply(parameter.getGenericType())
                        + "[]".repeat(parameter.getGenericType().getArrayDimensions()) + " " + parameter.getName())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * With kapt no method of a Kotlin class takes annotations from an interface, as javac does not
     * see every method that Kotlin implements. This fails a class that may expect it to. An abstract
     * class, which Micronaut may implement, can leave methods of an interface to it.
     *
     * @param type    a {@link GraphQLApi} class
     * @param context the visitor context
     */
    static void checkKapt(ClassElement type, VisitorContext context) {
        Set<ClassElement> hierarchy = JavaTypes.hierarchy(type);
        if (type.isInterface()
                || hierarchy.stream().noneMatch(parent -> !parent.isInterface() && isStub(parent, context))) {
            return;
        }
        hierarchy.stream()
                .filter(ClassElement::isInterface)
                .flatMap(contract -> contract.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance()).stream())
                .filter(ResolverContracts::isContract)
                .forEach(contract -> checkKapt(type, contract, hierarchy, context));
    }

    private static void checkKapt(ClassElement type, MethodElement contract, Set<ClassElement> hierarchy, VisitorContext context) {
        List<MethodElement> namesakes = namesakes(type, contract);
        if (isImplemented(contract, namesakes, hierarchy)) {
            return;
        }
        String message = "With kapt, " + type.getName() + " takes no resolver annotations from interfaces";
        String ignore = ", or put @GraphQLIgnore on an overload that is no resolver method";
        String name = contract.getDeclaringType().getName() + "." + contract.getName();
        // a method with another number of parameters implements something else; the same number tells nothing
        List<MethodElement> candidates = namesakes.stream().filter(method -> isSameCount(method, contract)).toList();
        List<MethodElement> overrides = candidates.stream().filter(method -> isStub(method.getDeclaringType(), context)
                && KaptStubs.isOverride(method.getNativeType()) && !isDecided(method) && !isInherited(method)).toList();
        // javac takes an annotated method for a second resolver if it does not match it to a default method,
        // or to one that an abstract class may leave to Micronaut
        if (!overrides.isEmpty() && (contract.isAbstract() && !type.isAbstract() || overrides.stream().anyMatch(method -> method.overrides(contract)))) {
            context.fail(message + ". Use KSP, repeat the annotations of " + name + ", access annotations included" + ignore, type);
        } else if (!overrides.isEmpty() || !type.isAbstract() && contract.isAbstract() && candidates.stream().allMatch(method ->
                isStub(method.getDeclaringType(), context) && !KaptStubs.isOverride(method.getNativeType()) && !isDecided(method))
                || takesValueClass(type, contract)) {
            // kapt leaves out a method with a mangled name; one of a base class is no override
            context.fail(message + ", " + name + " included. Use KSP" + (overrides.isEmpty() ? "" : ignore), type);
        }
    }

    /**
     * @return the methods of the class with the name of the contract, without those that it leaves to others
     */
    private static List<MethodElement> namesakes(ClassElement type, MethodElement contract) {
        // javac may not see that the class implements an abstract method of a superclass; a mapper is for Micronaut
        return type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().named(contract.getName()))
                .stream().filter(method -> !method.isAbstract() || method.getDeclaringType().getName().equals(type.getName())
                        || !method.getDeclaringType().isInterface() && method.hasStereotype(MAPPER)).toList();
    }

    /**
     * Whether javac sees that a method with annotations of its own implements the contract, so that
     * the other methods of the name implement something else. That is not known if javac matches
     * nothing to a method of the name, with as many parameters, in a supertype: kapt can hide what
     * implements that one, and with it an annotation, such as an access rule.
     *
     * @param contract  a method of an interface
     * @param methods   the methods of the class with its name
     * @param hierarchy the class and its supertypes
     */
    private static boolean isImplemented(MethodElement contract, List<MethodElement> methods, Set<ClassElement> hierarchy) {
        return methods.stream().anyMatch(method -> isDecided(method) && isImplementation(method, contract))
                // the first one is the class; the annotated method is its own, as nothing implements one of a supertype
                && hierarchy.stream().skip(1)
                .flatMap(type -> type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance().named(contract.getName())).stream())
                .filter(declared -> !declared.isPrivate() && isSameCount(declared, contract))
                .allMatch(declared -> methods.stream().anyMatch(method -> isImplementation(method, declared)));
    }

    /**
     * Whether the class gives a type variable in the signature of the contract a value class. Kotlin
     * then mangles the name of the method that implements it, and kapt leaves that method out.
     */
    private static boolean takesValueClass(ClassElement type, MethodElement contract) {
        return type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().named(contract.getName())).stream()
                .filter(method -> method.getDeclaringType().getName().equals(contract.getDeclaringType().getName()) && isSameCount(method, contract))
                .flatMap(method -> Stream.concat(Stream.of(method.getGenericReturnType()), Arrays.stream(method.getParameters()).map(ParameterElement::getGenericType)))
                .map(used -> used.getName().equals("kotlin.coroutines.Continuation") ? used.getFirstTypeArgument().orElse(used) : used)
                .anyMatch(used -> !used.isArray() && used.hasAnnotation("kotlin.jvm.JvmInline"));
    }

    private static boolean isSameCount(MethodElement method, MethodElement other) {
        return method.getParameters().length == other.getParameters().length;
    }

    private static boolean isImplementation(MethodElement method, MethodElement declared) {
        return method.overrides(declared) && !KaptStubs.isBoxed(method.getNativeType(), declared.getNativeType());
    }

    /**
     * @return whether the method itself says whether it is a resolver method
     */
    private static boolean isDecided(MethodElement method) {
        return method.hasAnnotation(GraphQLIgnore.class) || KINDS.stream().anyMatch(method::hasStereotype);
    }

    private static boolean isStub(ClassElement type, VisitorContext context) {
        return context.getLanguage() == VisitorContext.Language.JAVA && KaptStubs.isKotlin(type.getNativeType());
    }

    /**
     * Warns of a method with annotations of this library, none of which makes it a resolver, where
     * a contract declares one: the method of the class, or one of an interface that overrides the
     * contract.
     *
     * @param method  a method of a {@link GraphQLApi} class
     * @param context the visitor context
     */
    static void warn(MethodElement method, VisitorContext context) {
        List<MethodElement> contracts = contracts(method, context);
        if (contracts.isEmpty() || isInherited(method)) {
            return;
        }
        MethodElement contract = contracts.get(0);
        String type = contract.getDeclaringType().getName();
        Stream.concat(Stream.of(method), method.getOverriddenMethods().stream()
                        .filter(other -> other.getDeclaringType().isInterface() && other.getDeclaringType().isAssignable(type)))
                .filter(other -> isAnnotated(other) && KINDS.stream().noneMatch(other::hasStereotype))
                .findFirst()
                .ifPresent(other -> context.warn(other.getDeclaringType().getName() + "." + method.getName() + " takes nothing from "
                        + type + "." + method.getName() + ", as none of its annotations makes it a resolver method. Repeat the"
                        + " annotations of this library that the latter and its parameters have", method));
    }

    /**
     * Fails for a parameter with the name of another argument than the one that the contract gives
     * it, as when the arguments of a contract changed their order and the parameters of its
     * implementation did not. The contract may name its own parameter so too.
     */
    private static void checkOrder(MethodElement method, ParameterElement parameter, ParameterElement[] declared, int index,
                                   VisitorContext context, ResolverMethodBinder.Reporter reporter) {
        String name = parameter.getName();
        String argument = argumentName(declared[index]);
        if (!argument.isEmpty() && !argument.equals(name) && !declared[index].getName().equals(name)
                && ParameterNames.problem(declared[index], index, context) == null
                && Arrays.stream(declared).anyMatch(other -> argumentName(other).equals(name))) {
            reporter.fail("The parameter " + name + " of " + method.getOwningType().getName() + "." + method.getName() + " gets the argument "
                    + argument + " of " + declared[index].getMethodElement().getDeclaringType().getName() + ", which gives the argument "
                    + name + " to another parameter. Put the parameters in the order of the interface, or rename this one", parameter);
        }
    }

    /**
     * @return the name that the annotations of a parameter give its argument, or an empty string
     */
    private static String argumentName(ParameterElement parameter) {
        return parameter.stringValue(Argument.class).filter(s -> !s.isEmpty()).orElseGet(() -> JavaTypes.graphQLName(parameter, ""));
    }

    private static boolean isDeclaredByContract(MethodElement method) {
        for (ClassElement type = method.getOwningType(); type != null; type = type.getSuperType().orElse(null)) {
            if (type.getInterfaces().stream()
                    .flatMap(contract -> contract.getEnclosedElements(ElementQuery.ALL_METHODS.named(method.getName())).stream())
                    .anyMatch(declared -> declared.getParameters().length == method.getParameters().length && isContract(declared))) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the methods of interfaces that the method implements and that declare a resolver
     * method, without those that another one of them overrides; none for a method of a stub of kapt
     */
    private static List<MethodElement> contracts(MethodElement method, VisitorContext context) {
        if (isStub(method.getDeclaringType(), context)) {
            return List.of();
        }
        List<MethodElement> declaring = method.getOverriddenMethods().stream().filter(ResolverContracts::isContract).toList();
        return declaring.stream().filter(contract -> declaring.stream().noneMatch(other -> {
            String type = contract.getDeclaringType().getName();
            return !other.getDeclaringType().getName().equals(type) && other.getDeclaringType().isAssignable(type);
        })).toList();
    }

    private static boolean isContract(MethodElement method) {
        ClassElement type = method.getDeclaringType();
        return type.isInterface() && !type.hasStereotype(GraphQLApi.class)
                && KINDS.stream().anyMatch(method::hasStereotype)
                && elements(method).noneMatch(element -> MICROPROFILE.stream().anyMatch(element::hasAnnotation));
    }

    /**
     * @return whether a superclass of the bean that is a {@link GraphQLApi} class has the method
     */
    private static boolean isInherited(MethodElement method) {
        List<String> declaring = Stream.concat(Stream.of(method), method.getOverriddenMethods().stream())
                .map(declared -> declared.getDeclaringType().getName()).toList();
        for (ClassElement type = method.getOwningType().getSuperType().orElse(null); type != null; type = type.getSuperType().orElse(null)) {
            if (type.hasStereotype(GraphQLApi.class) && declaring.stream().anyMatch(type::isAssignable)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return whether the method, or one of its parameters, has an annotation that {@link #names}
     * gives; in Python, a parameter without annotations is that of the overridden method
     */
    private static boolean isAnnotated(MethodElement method) {
        List<ParameterElement> inherited = method.getOverriddenMethods().stream().flatMap(overridden -> Arrays.stream(overridden.getParameters())).toList();
        return elements(method).anyMatch(element -> !names(element.getDeclaredMetadata()).isEmpty()
                && inherited.stream().noneMatch(parameter -> parameter.getNativeType() == element.getNativeType()));
    }

    private static void copy(Element from, Element to) {
        AnnotationMetadata annotations = from.getDeclaredMetadata();
        names(annotations).forEach(name -> to.annotate(annotations.getAnnotation(name)));
    }

    private static Stream<Element> elements(MethodElement method) {
        return Stream.concat(Stream.of(method), Arrays.<Element>stream(method.getParameters()));
    }

    /**
     * @return the names of the annotations of this library, and of those that are declared with one
     * that makes a method a resolver
     */
    private static Set<String> names(AnnotationMetadata element) {
        return Stream.concat(element.getAnnotationNames().stream().filter(name -> name.startsWith(ANNOTATIONS)),
                KINDS.stream().flatMap(kind -> element.getAnnotationNamesByStereotype(kind).stream())).collect(Collectors.toSet());
    }
}
