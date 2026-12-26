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

import io.micronaut.annotation.processing.visitor.JavaNativeElement;
import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.Writer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * The documentation comments of the classes of the module, kept for the incremental compilations
 * of Gradle. Gradle gives the processor, which aggregates the module, the classes that it does not
 * compile again from their class files, which keep no comment. So the comments of each class that
 * is compiled from its source are written to a file of the generated sources, whose originating
 * element is the class: Gradle deletes it when it compiles the class again or when the class is
 * removed, and keeps it otherwise, so the comments of a class read from its class file are read from
 * that file. A class of a library has no such file, and so no comment, as before.
 *
 * <p>Only when the compilation is incremental, which the option {@value #INCREMENTAL_OPTION} tells
 * Micronaut's processors to declare to Gradle. Loaded only when the processor runs in javac, which
 * puts Micronaut's Java visitor on the path.</p>
 *
 * @since 6.0.0
 */
final class JavacComments {

    /**
     * The annotation processor option of Micronaut that makes its processors incremental for Gradle.
     */
    static final String INCREMENTAL_OPTION = "micronaut.processing.incremental";

    /**
     * The directory of the files of comments in the generated sources, followed by the binary name
     * of a top-level class and {@value #EXTENSION}.
     */
    static final String DIRECTORY = "META-INF/micronaut/graphql/comments/";

    private static final String EXTENSION = ".txt";

    private final ProcessingEnvironment environment;
    private final Elements elements;
    private final Types types;
    /**
     * The comments read from the file of each top-level class, by its binary name.
     */
    private final Map<String, Map<String, String>> read = new HashMap<>();
    /**
     * The binary names of the top-level classes whose comments were written, once each: a class
     * that is postponed to a later round is visited again.
     */
    private final Set<String> recorded = new HashSet<>();

    private JavacComments(ProcessingEnvironment environment) {
        this.environment = environment;
        this.elements = environment.getElementUtils();
        this.types = environment.getTypeUtils();
    }

    /**
     * @param context the visitor context
     * @return the comments of the compilation, or {@code null} if it is not an incremental javac
     * compilation
     */
    static @Nullable JavacComments of(VisitorContext context) {
        if (context instanceof JavaVisitorContext javaContext
                && Boolean.parseBoolean(javaContext.getProcessingEnv().getOptions().get(INCREMENTAL_OPTION))) {
            return new JavacComments(javaContext.getProcessingEnv());
        }
        return null;
    }

    /**
     * Writes the comments of a top-level class compiled from its source, and of its members and
     * nested classes, if it has any.
     *
     * @param type    the class
     * @param context the visitor context
     */
    void record(ClassElement type, VisitorContext context) {
        if (!(type.getNativeType() instanceof JavaNativeElement nativeType)
                || !(nativeType.element() instanceof TypeElement element)
                || element.getNestingKind().isNested()
                || !isSource(element)
                || !recorded.add(elements.getBinaryName(element).toString())) {
            return;
        }
        Map<String, String> comments = new TreeMap<>();
        collect(element, comments);
        if (comments.isEmpty()) {
            return;
        }
        String path = path(element);
        StringBuilder content = new StringBuilder();
        comments.forEach((key, comment) -> content.append(key).append('\t').append(escape(comment)).append('\n'));
        GeneratedFile file = context.visitGeneratedFile(path, type).orElse(null);
        if (file == null) {
            return;
        }
        try (Writer writer = file.openWriter()) {
            writer.write(content.toString());
        } catch (IOException e) {
            context.warn("Unable to write " + path + ", which keeps the documentation comments of " + type.getName()
                    + " for the GraphQL schema of incremental compilations: " + e.getMessage(), type);
        }
    }

    /**
     * @param element a class or a member of a class, as Micronaut gives it
     * @return the comment of the element that was written when its class was compiled from its
     * source, if the class is read from its class file
     */
    @Nullable String comment(io.micronaut.inject.ast.Element element) {
        if (!(element.getNativeType() instanceof JavaNativeElement nativeType)) {
            return null;
        }
        Element member = nativeType.element();
        TypeElement top = member == null ? null : topLevel(member);
        if (top == null || isSource(top)) {
            // the compiler gives the comments of a class compiled from its source
            return null;
        }
        String key = key(member);
        if (key == null) {
            return null;
        }
        return read.computeIfAbsent(elements.getBinaryName(top).toString(), name -> load(path(top))).get(key);
    }

    private void collect(TypeElement type, Map<String, String> comments) {
        put(type, comments);
        for (Element enclosed : type.getEnclosedElements()) {
            if (enclosed instanceof TypeElement nested) {
                collect(nested, comments);
            } else {
                put(enclosed, comments);
            }
        }
    }

    private void put(Element element, Map<String, String> comments) {
        String comment = elements.getDocComment(element);
        String key = comment == null || comment.isBlank() ? null : key(element);
        if (key != null) {
            comments.put(key, comment);
        }
    }

    /**
     * @return the key of the element in the file of its class, which is the same whether the class
     * is read from its source or from its class file
     */
    private @Nullable String key(Element element) {
        if (element instanceof TypeElement type) {
            return elements.getBinaryName(type).toString();
        }
        if (!(element.getEnclosingElement() instanceof TypeElement owner)) {
            return null;
        }
        String key = elements.getBinaryName(owner) + "#" + element.getKind() + " " + element.getSimpleName();
        if (element instanceof ExecutableElement method) {
            String parameters = parameters(method, false);
            key += isAmbiguous(method, owner, parameters) ? parameters(method, true) : parameters;
        }
        return key;
    }

    /**
     * @return whether another method of the class has the same name and parameters of the same simple
     * names, such as an {@code a.Filter} and a {@code b.Filter}
     */
    private boolean isAmbiguous(ExecutableElement method, TypeElement owner, String parameters) {
        for (Element other : owner.getEnclosedElements()) {
            if (other != method && other instanceof ExecutableElement overload
                    && overload.getSimpleName().equals(method.getSimpleName())
                    && parameters(overload, false).equals(parameters)) {
                return true;
            }
        }
        return false;
    }

    private String parameters(ExecutableElement method, boolean qualified) {
        StringJoiner parameters = new StringJoiner(",", "(", ")");
        for (VariableElement parameter : method.getParameters()) {
            parameters.add(typeName(parameter.asType(), qualified));
        }
        return parameters.toString();
    }

    /**
     * @return the name of the erasure of a type, without its type annotations. The simple name,
     * unless it is ambiguous: a type that another processor generates is not resolved yet when the
     * source is read, but its simple name is that of the class file
     */
    private String typeName(TypeMirror type, boolean qualified) {
        TypeMirror erased = types.erasure(type);
        if (erased.getKind() == TypeKind.ARRAY) {
            return typeName(((ArrayType) erased).getComponentType(), qualified) + "[]";
        }
        if (erased instanceof DeclaredType declared) {
            if (qualified && declared.asElement() instanceof TypeElement element) {
                return element.getQualifiedName().toString();
            }
            String name = declared.asElement().getSimpleName().toString();
            return name.substring(name.lastIndexOf('.') + 1);
        }
        return erased.getKind().name();
    }

    private static @Nullable TypeElement topLevel(Element element) {
        Element current = element;
        while (current != null && !(current instanceof TypeElement type && !type.getNestingKind().isNested())) {
            current = current.getEnclosingElement();
        }
        return (TypeElement) current;
    }

    private boolean isSource(TypeElement type) {
        JavaFileObject file = elements.getFileObjectOf(type);
        return file != null && file.getKind() == JavaFileObject.Kind.SOURCE;
    }

    private String path(TypeElement type) {
        return DIRECTORY + elements.getBinaryName(type) + EXTENSION;
    }

    private Map<String, String> load(String path) {
        CharSequence content;
        try {
            FileObject file = environment.getFiler().getResource(StandardLocation.SOURCE_OUTPUT, "", path);
            content = file.getCharContent(true);
        } catch (IOException | IllegalArgumentException e) {
            // a class of a library, or of the module with no comment
            return Map.of();
        }
        Map<String, String> comments = new HashMap<>();
        for (String line : content.toString().split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) {
                comments.put(line.substring(0, tab), unescape(line.substring(tab + 1)));
            }
        }
        return comments;
    }

    private static String escape(String comment) {
        return comment.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(++i);
                out.append(next == 'n' ? '\n' : next == 'r' ? '\r' : next);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
