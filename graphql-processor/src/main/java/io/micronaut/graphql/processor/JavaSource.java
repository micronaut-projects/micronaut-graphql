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
import javax.lang.model.element.ElementKind;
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
import java.util.Set;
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
     * that cannot be found counts as one, and so does one whose name may stand for one
     */
    private boolean restrictsAccess(CompilationUnitTree unit, AnnotationTree annotation) {
        List<TypeElement> annotationTypes = candidates(unit, annotation.getAnnotationType().toString()).stream()
                .filter(candidate -> candidate.getKind() == ElementKind.ANNOTATION_TYPE).toList();
        return annotationTypes.isEmpty() || annotationTypes.stream().anyMatch(candidate -> restrictsAccess(candidate, new HashSet<>()));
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
     * Finds the types that a name may stand for. The compiler knows which one it is, but does not tell
     * a processor. So this looks everywhere that a name may come from, and leaves out only what is
     * certainly hidden, rather than repeat the compiler's rules of which types are visible, inherited
     * or imported: a type too many fails the build, which writing the package of the annotation
     * solves. One too few leaves a field unprotected.
     *
     * @param unit the parsed source
     * @param name the name of a type as the source writes it
     * @return the types, the one that the compiler finds among them
     */
    private Set<TypeElement> candidates(CompilationUnitTree unit, String name) {
        String[] names = name.split("\\.");
        Set<TypeElement> found = simpleCandidates(unit, names[0]);
        for (int i = 1; i < names.length; i++) {
            Set<TypeElement> members = new HashSet<>();
            Set<TypeElement> searched = new HashSet<>();
            for (TypeElement declaring : found) {
                addMembers(declaring, names[i], members, searched);
            }
            found = members;
        }
        if (names.length > 1) {
            found.addAll(context.getElements().getAllTypeElements(name));
        }
        return found;
    }

    /**
     * @return the types that a simple name may stand for. A type that a class around this one declares,
     * that is imported by its name, or that is in the package hides those that are looked for after it
     */
    private Set<TypeElement> simpleCandidates(CompilationUnitTree unit, String name) {
        Set<TypeElement> found = new HashSet<>();
        Set<TypeElement> searched = new HashSet<>();
        for (Element outer = type; outer instanceof TypeElement declaring; outer = outer.getEnclosingElement()) {
            if (addDeclared(declaring, name, found)) {
                return found;
            }
            addMembers(declaring, name, found, searched);
        }
        boolean named = false;
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (!imported.isModule() && path.endsWith("." + name)) {
                addImported(path, name, found, searched);
                // a static import may be of a method or a field of the name
                named |= !imported.isStatic();
            }
        }
        if (named || addDeclared(context.getElements().getPackageOf(type), name, found)) {
            return found;
        }
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (imported.isModule()) {
                addExported(context.getElements().getModuleElement(path), name, found, new HashSet<>());
            } else if (path.endsWith(".*")) {
                addImported(path, name, found, searched);
            }
        }
        found.addAll(context.getElements().getAllTypeElements("java.lang." + name));
        return found;
    }

    /**
     * Adds the types of a name that an import may import, from a package or from a class.
     */
    private void addImported(String path, String name, Set<TypeElement> found, Set<TypeElement> searched) {
        String container = path.substring(0, path.lastIndexOf('.'));
        found.addAll(context.getElements().getAllTypeElements(container + "." + name));
        for (TypeElement declaring : context.getElements().getAllTypeElements(container)) {
            addMembers(declaring, name, found, searched);
        }
    }

    /**
     * Adds the types of a name in the packages that a module, or one that it requires transitively,
     * exports, to whichever modules.
     */
    private void addExported(@Nullable ModuleElement module, String name, Set<TypeElement> found, Set<ModuleElement> seen) {
        if (module == null || !seen.add(module)) {
            return;
        }
        for (ModuleElement.Directive directive : module.getDirectives()) {
            if (directive instanceof ModuleElement.ExportsDirective exports) {
                addDeclared(exports.getPackage(), name, found);
            } else if (directive instanceof ModuleElement.RequiresDirective requires && requires.isTransitive()) {
                addExported(requires.getDependency(), name, found, seen);
            }
        }
    }

    /**
     * Adds the types of a name that a type declares or inherits, those that it does not see included.
     *
     * @param searched the types searched for the name already: a type may inherit an interface along
     *                 many paths
     */
    private void addMembers(TypeElement declaring, String name, Set<TypeElement> found, Set<TypeElement> searched) {
        if (!searched.add(declaring)) {
            return;
        }
        addDeclared(declaring, name, found);
        for (TypeMirror supertype : context.getTypes().directSupertypes(declaring.asType())) {
            if (context.getTypes().asElement(supertype) instanceof TypeElement superclass) {
                addMembers(superclass, name, found, searched);
            }
        }
    }

    /**
     * @return whether a type or a package declares a type of the name, which is added
     */
    private static boolean addDeclared(Element declaring, String name, Set<TypeElement> found) {
        List<TypeElement> declared = ElementFilter.typesIn(declaring.getEnclosedElements()).stream()
                .filter(member -> member.getSimpleName().contentEquals(name)).toList();
        found.addAll(declared);
        return !declared.isEmpty();
    }
}
