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

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import io.micronaut.annotation.processing.visitor.JavaNativeElement;
import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The source of a class that javac compiles, a stub of kapt included. It tells the access annotations
 * of a record's components: javac gives an annotation of a component only to the members that it
 * applies to and that the record does not declare. One that applies to methods, as
 * {@code @RolesAllowed} and {@code @Secured} do, is on no element when the record declares the
 * accessor, and not in the class file either.
 *
 * <p>Loaded only when the processor runs in javac, which puts Micronaut's Java visitor on the path.</p>
 *
 * @since 6.0.0
 */
final class JavaSource {

    private static final String ALIAS_FOR = "io.micronaut.context.annotation.AliasFor";
    private static final String ALIASES = "io.micronaut.context.annotation.Aliases";

    /**
     * The rule in place of one that the source does not tell, which lets no one in.
     */
    private static final String UNKNOWN = "denyAll()";

    private final JavaVisitorContext context;
    private final TypeElement type;
    private final JavaFileObject file;

    private JavaSource(JavaVisitorContext context, TypeElement type, JavaFileObject file) {
        this.context = context;
        this.type = type;
        this.file = file;
    }

    /**
     * @param type    a class
     * @param context the visitor context
     * @return its source, or {@code null} if this compilation reads it from a class file, or javac
     * does not run it
     */
    static @Nullable JavaSource of(ClassElement type, VisitorContext context) {
        if (!(context instanceof JavaVisitorContext javaContext) || !(type.getNativeType() instanceof JavaNativeElement nativeType)
                || !(nativeType.element() instanceof TypeElement element)) {
            return null;
        }
        try {
            JavaFileObject file = javaContext.getElements().getFileObjectOf(element);
            return file.getKind() == JavaFileObject.Kind.SOURCE ? new JavaSource(javaContext, element, file) : null;
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * @param component the name of a component of this record
     * @return whether the record declares the accessor of the component, and has an access annotation
     * on the component that restricts it
     */
    boolean isComponentRestricted(String component) {
        CompilationUnitTree unit = declaresMethod(component) ? parse() : null;
        if (unit == null) {
            return false;
        }
        List<? extends Tree> members = members(unit, type);
        return members.stream().anyMatch(member -> member instanceof MethodTree method
                        && method.getName().contentEquals(component) && method.getParameters().isEmpty())
                && members.stream().anyMatch(member -> member instanceof VariableTree variable
                        && variable.getName().contentEquals(component)
                        && variable.getModifiers().getAnnotations().stream().anyMatch(annotation -> restrictsAccess(unit, annotation)));
    }

    /**
     * @return whether the file may declare a method of the name. Most records declare no accessor,
     * so few files are parsed
     */
    private boolean declaresMethod(String name) {
        try {
            return Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(").matcher(file.getCharContent(true)).find();
        } catch (IOException e) {
            return false;
        }
    }

    private @Nullable CompilationUnitTree parse() {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return null;
        }
        // the compiler that runs the processor reports the errors of the source
        JavacTask task = (JavacTask) compiler.getTask(Writer.nullWriter(), null, error -> { }, List.of("-proc:none"), null, List.of(file));
        try {
            return task.parse().iterator().next();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * @return what the source declares in a class, or in the file around the top-level classes
     */
    private static List<? extends Tree> members(CompilationUnitTree unit, @Nullable Element element) {
        if (!(element instanceof TypeElement declared)) {
            return unit.getTypeDecls();
        }
        for (Tree tree : members(unit, declared.getEnclosingElement())) {
            if (tree instanceof ClassTree declaration && declaration.getSimpleName().contentEquals(declared.getSimpleName())) {
                return declaration.getMembers();
            }
        }
        return List.of();
    }

    /**
     * @return whether an annotation of the source is an access annotation that restricts what it is
     * on. What cannot be told from the source counts as a restriction
     */
    private boolean restrictsAccess(CompilationUnitTree unit, AnnotationTree annotation) {
        TypeElement resolved = resolve(unit, annotation.getAnnotationType().toString());
        ClassElement annotationType = resolved == null ? null
                : context.getClassElement(resolved.getQualifiedName().toString()).orElse(null);
        if (resolved == null || annotationType == null) {
            return true;
        }
        String name = annotationType.getName();
        if (JavaTypes.ACCESS_ANNOTATIONS.contains(name) && !name.equals(JavaTypes.SECURED)) {
            return !name.equals(JavaTypes.PERMIT_ALL);
        }
        Map<String, String> members = name.equals(JavaTypes.SECURED) ? Map.of(AnnotationMetadata.VALUE_MEMBER, name)
                : accessMembers(resolved, new HashSet<>());
        if (members.values().stream().anyMatch(target -> !target.equals(JavaTypes.SECURED))) {
            return true;
        }
        List<String> rules = rules(unit, annotation, members.keySet());
        if (rules != null) {
            return JavaTypes.restrictsAccess(rules);
        }
        return JavaTypes.hasAccessAnnotation(annotationType) ? JavaTypes.restrictsAccess(annotationType) : !members.isEmpty();
    }

    /**
     * @param annotationType an annotation type
     * @param path           the annotation types whose aliases lead to it
     * @return the members of the annotation type that Micronaut's {@code @AliasFor} makes a member of an
     * access annotation, each with the name of that annotation
     */
    private Map<String, String> accessMembers(TypeElement annotationType, Set<TypeElement> path) {
        Map<String, String> members = new HashMap<>();
        if (path.add(annotationType)) {
            for (ExecutableElement member : ElementFilter.methodsIn(annotationType.getEnclosedElements())) {
                String name = member.getSimpleName().toString();
                for (Alias alias : aliases(name, member.getAnnotationMirrors())) {
                    TypeElement target = context.getElements().getTypeElement(alias.annotation.replace('$', '.'));
                    String access = JavaTypes.ACCESS_ANNOTATIONS.contains(alias.annotation) ? alias.annotation
                            : target == null ? null : accessMembers(target, path).get(alias.member);
                    if (access != null) {
                        members.put(name, access);
                    }
                }
            }
            path.remove(annotationType);
        }
        return members;
    }

    /**
     * @param name        the name of a member of an annotation type
     * @param annotations the annotations of the member
     * @return what {@code @AliasFor} makes the member an alias for in other annotations
     */
    private static List<Alias> aliases(String name, List<? extends AnnotationMirror> annotations) {
        List<Alias> found = new ArrayList<>();
        for (AnnotationMirror annotation : annotations) {
            Map<String, Object> values = new HashMap<>();
            annotation.getElementValues().forEach((member, value) -> values.put(member.getSimpleName().toString(), value.getValue()));
            String type = annotation.getAnnotationType().toString();
            if (type.equals(ALIASES) && values.get(AnnotationMetadata.VALUE_MEMBER) instanceof List<?> several) {
                found.addAll(aliases(name, several.stream().map(alias -> (AnnotationMirror) ((AnnotationValue) alias).getValue()).toList()));
            }
            Object target = values.getOrDefault("annotation", values.get("annotationName"));
            if (type.equals(ALIAS_FOR) && target != null) {
                found.add(new Alias(target.toString(), values.getOrDefault("member", name).toString()));
            }
        }
        return found;
    }

    /**
     * @param members the members of the annotation that have the rules
     * @return the rules that the annotation gives, or {@code null} if it gives none of the members
     */
    private @Nullable List<String> rules(CompilationUnitTree unit, AnnotationTree annotation, Set<String> members) {
        List<String> rules = null;
        for (ExpressionTree argument : annotation.getArguments()) {
            boolean named = argument instanceof AssignmentTree;
            String member = named ? ((AssignmentTree) argument).getVariable().toString() : AnnotationMetadata.VALUE_MEMBER;
            if (members.contains(member)) {
                rules = rules == null ? new ArrayList<>() : rules;
                addValues(unit, named ? ((AssignmentTree) argument).getExpression() : argument, rules);
            }
        }
        return rules;
    }

    private void addValues(CompilationUnitTree unit, ExpressionTree expression, List<String> values) {
        if (expression instanceof NewArrayTree array) {
            array.getInitializers().forEach(element -> addValues(unit, element, values));
        } else {
            values.add(constant(unit, expression) instanceof String value ? value : UNKNOWN);
        }
    }

    /**
     * @return the value of a constant expression, or {@code null} if it cannot be told
     */
    private @Nullable Object constant(CompilationUnitTree unit, ExpressionTree expression) {
        return switch (expression) {
            case LiteralTree literal -> literal.getValue();
            case ParenthesizedTree parenthesized -> constant(unit, parenthesized.getExpression());
            case BinaryTree binary when binary.getKind() == Tree.Kind.PLUS ->
                    constant(unit, binary.getLeftOperand()) instanceof String left
                            && constant(unit, binary.getRightOperand()) instanceof String right ? left + right : null;
            case IdentifierTree identifier -> value(field(unit, identifier.getName().toString()));
            case MemberSelectTree select -> {
                TypeElement declaring = resolve(unit, select.getExpression().toString());
                yield declaring == null ? null : value(member(declaring, select.getIdentifier().toString(), ElementFilter::fieldsIn));
            }
            default -> null;
        };
    }

    private static @Nullable Object value(@Nullable VariableElement field) {
        return field == null ? null : field.getConstantValue();
    }

    /**
     * @return the field that a simple name means in the class: one of the classes around it, or a
     * statically imported one
     */
    private @Nullable VariableElement field(CompilationUnitTree unit, String name) {
        VariableElement field = null;
        for (Element outer = type; field == null && outer instanceof TypeElement declaring; outer = outer.getEnclosingElement()) {
            field = member(declaring, name, ElementFilter::fieldsIn);
        }
        field = field != null ? field : importedField(unit, name, "." + name);
        return field != null ? field : importedField(unit, name, ".*");
    }

    private @Nullable VariableElement importedField(CompilationUnitTree unit, String name, String suffix) {
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (imported.isStatic() && path.endsWith(suffix)) {
                TypeElement declaring = context.getElements().getTypeElement(path.substring(0, path.length() - suffix.length()));
                VariableElement field = declaring == null ? null : member(declaring, name, ElementFilter::fieldsIn);
                if (field != null) {
                    return field;
                }
            }
        }
        return null;
    }

    /**
     * @param unit the parsed source
     * @param name the name of a type as the source writes it
     * @return the type, looked for as the compiler does, or {@code null} if there is none
     */
    private @Nullable TypeElement resolve(CompilationUnitTree unit, String name) {
        String[] names = name.split("\\.");
        TypeElement resolved = resolveSimple(unit, names[0]);
        for (int i = 1; i < names.length && resolved != null; i++) {
            resolved = member(resolved, names[i], ElementFilter::typesIn);
        }
        return resolved != null ? resolved : context.getElements().getTypeElement(name);
    }

    /**
     * @return the type of a simple name: among the types that the classes around the class declare or
     * inherit, the imported ones, those of the package, and those of the imported packages
     */
    private @Nullable TypeElement resolveSimple(CompilationUnitTree unit, String name) {
        for (Element outer = type; outer instanceof TypeElement declaring; outer = outer.getEnclosingElement()) {
            TypeElement found = declaring.getSimpleName().contentEquals(name) ? declaring : member(declaring, name, ElementFilter::typesIn);
            if (found != null) {
                return found;
            }
        }
        for (String container : containers(unit, name)) {
            TypeElement declaring = context.getElements().getTypeElement(container);
            TypeElement found = declaring != null ? member(declaring, name, ElementFilter::typesIn)
                    : context.getElements().getTypeElement(container.isEmpty() ? name : container + "." + name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * @return the packages and the types that may have the type of a simple name, in the order that
     * the compiler looks at them
     */
    private List<String> containers(CompilationUnitTree unit, String name) {
        List<String> containers = new ArrayList<>();
        List<String> onDemand = new ArrayList<>();
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (imported.isModule()) {
                addPackages(context.getElements().getModuleElement(path), onDemand, new HashSet<>());
            } else if (path.endsWith("." + name)) {
                containers.add(path.substring(0, path.length() - name.length() - 1));
            } else if (path.endsWith(".*")) {
                onDemand.add(path.substring(0, path.length() - 2));
            }
        }
        containers.add(context.getElements().getPackageOf(type).getQualifiedName().toString());
        containers.addAll(onDemand);
        containers.add("java.lang");
        return containers;
    }

    /**
     * Adds the packages that an import of a module imports: those that it, or a module that it
     * requires transitively, exports.
     */
    private static void addPackages(@Nullable ModuleElement module, List<String> packages, Set<ModuleElement> seen) {
        if (module == null || !seen.add(module)) {
            return;
        }
        for (ModuleElement.Directive directive : module.getDirectives()) {
            if (directive instanceof ModuleElement.ExportsDirective exports && exports.getTargetModules() == null) {
                packages.add(exports.getPackage().getQualifiedName().toString());
            } else if (directive instanceof ModuleElement.RequiresDirective requires && requires.isTransitive()) {
                addPackages(requires.getDependency(), packages, seen);
            }
        }
    }

    /**
     * @param declaring a type
     * @param name      the simple name of a member
     * @param kind      filters the members of the kind
     * @param <E>       the kind of the member
     * @return the member that the type declares, or else inherits, or {@code null} for none
     */
    private <E extends Element> @Nullable E member(TypeElement declaring, String name, Function<List<? extends Element>, List<E>> kind) {
        for (E member : kind.apply(declaring.getEnclosedElements())) {
            if (member.getSimpleName().contentEquals(name)) {
                return member;
            }
        }
        for (TypeMirror supertype : context.getTypes().directSupertypes(declaring.asType())) {
            E inherited = context.getTypes().asElement(supertype) instanceof TypeElement superclass ? member(superclass, name, kind) : null;
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /**
     * What a member of an annotation is an alias for.
     *
     * @param annotation the name of the other annotation
     * @param member     its member
     */
    private record Alias(String annotation, String member) {
    }
}
