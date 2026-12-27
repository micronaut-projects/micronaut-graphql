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

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

/**
 * Keeps the documentation comments of the classes that an incremental javac compilation compiles
 * from their sources, for the descriptions of the schema that {@link GraphQLApiVisitor} generates in
 * the incremental compilations that read those classes from their class files, see
 * {@link JavacComments}. An isolating visitor, so that Gradle keeps the comments of a class until it
 * compiles the class again, which it does not for the files of an aggregating one.
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLCommentsVisitor implements TypeElementVisitor<Object, Object> {

    private @Nullable JavacComments comments;

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public TypeElementQuery query() {
        return TypeElementQuery.onlyClass();
    }

    @Override
    public boolean skipClassesGeneratedForOtherLanguages() {
        return true;
    }

    @Override
    public void start(VisitorContext context) {
        comments = null;
        // only javac reads the classes of the module from their class files in an incremental compilation
        if (context.getLanguage() != VisitorContext.Language.JAVA
                || !Descriptions.describesWithComments(ProcessorOptions.get(context, Descriptions.OPTION))
                || SchemaFiles.SCHEMA_FIRST.equals(trimmed(ProcessorOptions.get(context, SchemaFiles.MODE_OPTION)))) {
            return;
        }
        comments = JavacComments.of(context);
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (comments != null) {
            comments.record(element, context);
        }
    }

    private static @Nullable String trimmed(@Nullable String value) {
        return value == null ? null : value.trim();
    }
}
