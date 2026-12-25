package io.micronaut.graphql.gradle;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GraphQLExtensionTest {

    @ParameterizedTest
    @ValueSource(strings = {"books", "Books2", "books-api", "books.api", "books_api", "b\u00fccher"})
    void aModuleIdNamesTheDirectoryThatTheProcessorWrites(String moduleId) throws Exception {
        // the class that names it is internal to the processor
        Method id = Class.forName("io.micronaut.graphql.processor.ModuleWriter").getDeclaredMethod("id", String.class);
        id.setAccessible(true);

        assertEquals("META-INF/micronaut/graphql/generated/" + id.invoke(null, moduleId) + "/schema.graphqls",
            GraphQLExtension.generatedSchemaPath(moduleId));
    }
}
