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
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MethodTree;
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
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
            CharSequence source = file.getCharContent(true);
            // white space and comments may be in between, and any character may be a Unicode escape
            return Pattern.compile(Pattern.quote(name) + "(?>\\s|/\\*.*?\\*/|//[^\n\r]*)*+\\(", Pattern.DOTALL).matcher(source).find()
                    || source.toString().contains("\\u");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
            throw new UncheckedIOException(e);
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
     * @return whether an annotation of the source is an access annotation, unless it lets everyone in.
     * The rules that the source gives {@code @Secured}, or an alias for them, are not read: such an
     * annotation has no effect on a component either way, and belongs on the accessor. An annotation
     * that cannot be found counts as one
     */
    private boolean restrictsAccess(CompilationUnitTree unit, AnnotationTree annotation) {
        TypeElement annotationType = resolve(unit, annotation.getAnnotationType().toString());
        return annotationType == null || restrictsAccess(annotationType, new HashSet<>());
    }

    /**
     * @param annotationType an annotation type
     * @param seen           the annotation types looked at before
     * @return whether it is an access annotation, has one that restricts access, or has a member that
     * Micronaut's {@code @AliasFor} makes a member of such an annotation
     */
    private boolean restrictsAccess(TypeElement annotationType, Set<String> seen) {
        String name = annotationType.getQualifiedName().toString();
        if (!seen.add(name)) {
            return false;
        }
        if (JavaTypes.ACCESS_ANNOTATIONS.contains(name)) {
            return !name.equals(JavaTypes.PERMIT_ALL);
        }
        ClassElement metadata = context.getClassElement(name).orElse(null);
        return metadata == null || JavaTypes.hasAccessAnnotation(metadata) && JavaTypes.restrictsAccess(metadata)
                || ElementFilter.methodsIn(annotationType.getEnclosedElements()).stream()
                        .flatMap(member -> aliased(member.getAnnotationMirrors()).stream())
                        .anyMatch(alias -> {
                            TypeElement target = context.getElements().getTypeElement(alias.replace('$', '.'));
                            return target == null ? JavaTypes.ACCESS_ANNOTATIONS.contains(alias) : restrictsAccess(target, seen);
                        });
    }

    /**
     * @param annotations the annotations of a member of an annotation type
     * @return the names of the annotations that {@code @AliasFor} makes the member an alias in
     */
    private static List<String> aliased(List<? extends AnnotationMirror> annotations) {
        List<String> found = new ArrayList<>();
        for (AnnotationMirror annotation : annotations) {
            Map<String, Object> values = new HashMap<>();
            annotation.getElementValues().forEach((member, value) -> values.put(member.getSimpleName().toString(), value.getValue()));
            String type = annotation.getAnnotationType().toString();
            if (type.equals(ALIASES) && values.get(AnnotationMetadata.VALUE_MEMBER) instanceof List<?> several) {
                found.addAll(aliased(several.stream().map(alias -> (AnnotationMirror) ((AnnotationValue) alias).getValue()).toList()));
            }
            Object target = values.getOrDefault("annotation", values.get("annotationName"));
            if (type.equals(ALIAS_FOR) && target != null) {
                found.add(target.toString());
            }
        }
        return found;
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
            resolved = member(resolved, names[i], true, member -> true);
        }
        return resolved != null ? resolved : context.getElements().getTypeElement(name);
    }

    /**
     * @return the type of a simple name: among the types that the classes around the class declare or
     * inherit, the imported ones, those of the package, those of the imported packages and types, and
     * those of the imported modules
     */
    private @Nullable TypeElement resolveSimple(CompilationUnitTree unit, String name) {
        for (Element outer = type; outer instanceof TypeElement declaring; outer = outer.getEnclosingElement()) {
            TypeElement found = member(declaring, name, true, member -> true);
            if (found != null || declaring.getSimpleName().contentEquals(name)) {
                return found != null ? found : declaring;
            }
        }
        List<ImportTree> single = new ArrayList<>();
        List<ImportTree> onDemand = new ArrayList<>();
        List<String> ofModules = new ArrayList<>();
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (imported.isModule()) {
                addPackages(context.getElements().getModuleElement(path), ofModules, new HashSet<>());
            } else if (path.endsWith("." + name)) {
                single.add(imported);
            } else if (path.endsWith(".*")) {
                onDemand.add(imported);
            }
        }
        return Stream.of(
                        single.stream().map(imported -> imported(imported, name)),
                        Stream.of(inPackage(context.getElements().getPackageOf(type).getQualifiedName().toString(), name)),
                        onDemand.stream().map(imported -> imported(imported, name)),
                        Stream.of(inPackage("java.lang", name)),
                        ofModules.stream().map(exported -> inPackage(exported, name)))
                .flatMap(Function.identity())
                .flatMap(Optional::stream)
                .findFirst()
                .orElse(null);
    }

    /**
     * @return the type of a simple name that an import of the type, or of all types of its package or
     * of the class around it, imports. Only a static import imports what the class inherits
     */
    private Optional<TypeElement> imported(ImportTree imported, String name) {
        String path = imported.getQualifiedIdentifier().toString();
        String container = path.substring(0, path.lastIndexOf('.'));
        TypeElement declaring = context.getElements().getTypeElement(container);
        return declaring == null ? inPackage(container, name)
                : Optional.ofNullable(member(declaring, name, imported.isStatic(), this::isVisible));
    }

    private Optional<TypeElement> inPackage(String name, String simpleName) {
        return Optional.ofNullable(context.getElements().getTypeElement(name.isEmpty() ? simpleName : name + "." + simpleName))
                .filter(this::isVisible);
    }

    /**
     * @return whether an import into the source imports the type
     */
    private boolean isVisible(TypeElement declared) {
        return declared.getModifiers().contains(Modifier.PUBLIC)
                || !declared.getModifiers().contains(Modifier.PRIVATE) && isSamePackage(declared, type);
    }

    private boolean isSamePackage(Element first, Element second) {
        return context.getElements().getPackageOf(first).equals(context.getElements().getPackageOf(second));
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
     * @param name      the simple name of a type that is its member
     * @param inherited whether to look for one that it inherits too
     * @param visible   whether the source sees a member. One that it does not see hides no other
     * @return the member, or {@code null} for none
     */
    private @Nullable TypeElement member(TypeElement declaring, String name, boolean inherited, Predicate<TypeElement> visible) {
        for (TypeElement member : ElementFilter.typesIn(declaring.getEnclosedElements())) {
            if (member.getSimpleName().contentEquals(name) && visible.test(member)) {
                return member;
            }
        }
        // a class inherits no private members, and those of its package only from a class of the same
        Predicate<TypeElement> inheritable = visible.and(member -> member.getModifiers().contains(Modifier.PUBLIC)
                || member.getModifiers().contains(Modifier.PROTECTED)
                || !member.getModifiers().contains(Modifier.PRIVATE) && isSamePackage(member, declaring));
        for (TypeMirror supertype : inherited ? context.getTypes().directSupertypes(declaring.asType()) : List.<TypeMirror>of()) {
            TypeElement found = context.getTypes().asElement(supertype) instanceof TypeElement superclass
                    ? member(superclass, name, true, inheritable) : null;
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
