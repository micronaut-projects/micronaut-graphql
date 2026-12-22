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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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

    private boolean restrictsAccess(CompilationUnitTree unit, AnnotationTree annotation) {
        ClassElement annotationType = resolve(unit, annotation.getAnnotationType().toString());
        if (annotationType == null || annotationType.getName().equals(JavaTypes.PERMIT_ALL)) {
            return false;
        }
        if (annotationType.getName().equals(JavaTypes.SECURED)) {
            String rules = annotation.getArguments().toString();
            // the constants of SecurityRule are not resolved
            return rules.contains("denyAll()") || rules.contains("DENY_ALL")
                    || !rules.contains("isAnonymous()") && !rules.contains("IS_ANONYMOUS");
        }
        return JavaTypes.ACCESS_ANNOTATIONS.contains(annotationType.getName())
                || JavaTypes.hasAccessAnnotation(annotationType) && JavaTypes.restrictsAccess(annotationType);
    }

    /**
     * @param unit the parsed source
     * @param name the name of a type as the source writes it
     * @return the type, looked for as the compiler does: among the types that the classes around the
     * class declare, the imported ones, those of the package, and those of the imported packages
     */
    private @Nullable ClassElement resolve(CompilationUnitTree unit, String name) {
        List<String> candidates = new ArrayList<>();
        for (Element outer = type; outer instanceof TypeElement declaring; outer = outer.getEnclosingElement()) {
            candidates.add(declaring.getQualifiedName() + "." + name);
        }
        String simpleName = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        List<String> onDemand = new ArrayList<>();
        for (ImportTree imported : unit.getImports()) {
            String path = imported.getQualifiedIdentifier().toString();
            if (path.endsWith("." + simpleName)) {
                candidates.add(path + name.substring(simpleName.length()));
            } else if (path.endsWith(".*")) {
                onDemand.add(path.substring(0, path.length() - 1) + name);
            }
        }
        candidates.add(context.getElements().getPackageOf(type).getQualifiedName() + "." + name);
        candidates.addAll(onDemand);
        candidates.add(name);
        return candidates.stream().map(context::getClassElement).flatMap(Optional::stream).findFirst().orElse(null);
    }
}
