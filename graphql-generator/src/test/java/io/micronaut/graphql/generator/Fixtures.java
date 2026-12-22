package io.micronaut.graphql.generator;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Fixtures {

    public static final String SCHEMA = """
        "The queries"
        type Query {
          "Finds a book"
          book(id: ID!): Book
          books(genre: Genre, first: Int): [Book!]!
          search(text: String!): [SearchResult!]!
          node(id: ID!): Node
        }

        type Mutation {
          addBook(input: BookInput!): Book!
        }

        interface Node {
          id: ID!
        }

        "A published book"
        type Book implements Node {
          id: ID!
          title: String!
          genre: Genre
          published: Date
          author: Author!
          class: String
        }

        type Author implements Node {
          id: ID!
          name: String!
          books: [Book!]!
        }

        union SearchResult = Book | Author

        "The genre of a book"
        enum Genre {
          FICTION
          "Science books"
          SCIENCE
          HISTORY
        }

        input BookInput {
          title: String!
          genre: Genre
          author: AuthorInput
        }

        input AuthorInput {
          name: String!
        }

        scalar Date
        """;

    private Fixtures() {
    }

    public static Path write(Path dir, String name, String content) {
        try {
            Path file = dir.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Compiles Java sources with the test classpath.
     *
     * @return the compiler errors, empty if the sources compile
     */
    public static List<String> compile(Path sourceDir, Path classesDir) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null);
             Stream<Path> walk = Files.walk(sourceDir)) {
            Files.createDirectories(classesDir);
            List<Path> sources = walk.filter(p -> p.toString().endsWith(".java")).toList();
            boolean ok = compiler.getTask(null, fileManager, diagnostics,
                List.of("-d", classesDir.toString(), "-classpath", System.getProperty("java.class.path"), "-proc:none", "-Xlint:all", "-Werror"),
                null, fileManager.getJavaFileObjectsFromPaths(sources)).call();
            List<String> errors = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR || d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING)
                .map(d -> d.getSource() + ":" + d.getLineNumber() + ": " + d.getMessage(null))
                .collect(Collectors.toList());
            if (!ok && errors.isEmpty()) {
                errors.add("compilation failed");
            }
            return errors;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
