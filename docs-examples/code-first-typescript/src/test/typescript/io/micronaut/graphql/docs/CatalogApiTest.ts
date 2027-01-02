import { ResourceLoader } from "java:io.micronaut.core.io";
import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer, Object as JavaObject, String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class CatalogApiTest {

    @Inject
    private tester!: GraphQLTester;

    @Inject
    private resourceLoader!: ResourceLoader;

    @Test
    theSchemaIsGeneratedFromTheMethods(): void {
        const sdl = this.schema();
        Assertions.assertTrue(sdl.includes("book(id: ID!): Book"), sdl);
        Assertions.assertTrue(sdl.includes("bookPage(first: Int, after: String): BookConnection!"), sdl);
        Assertions.assertTrue(sdl.includes('recentBooks(limit: Int! = 2): [Book!]! @deprecated(reason: "Use books instead")'), sdl);
        Assertions.assertTrue(sdl.includes('"A published book"\ntype Book {'), sdl);
    }

    @Test
    theMethodsResolveTheSchema(): void {
        this.tester.document("{ books(genre: SCIENCE_FICTION) { title summary label } }")
            .execute()
            .path("books[1].summary").entity(JavaString).isEqualTo("Ancillary Justice (300000 sold)");
        this.tester.document("{ recentBooks { title } }")
            .execute()
            .path("recentBooks").entityList(JavaObject).hasSize(2);
        this.tester.document("{ recentBooks(limit: -1) { title } }")
            .execute()
            .errors()
            .satisfy(errors => Assertions.assertEquals(1, errors.size()));
        this.tester.document("{ bookPage(first: 1) { edges { node { title } cursor } pageInfo { hasNextPage endCursor } } }")
            .execute()
            .path("bookPage.edges[0].node.title").entity(JavaString).isEqualTo("Excession");
        this.tester.document('mutation { addBook(input: {title: "Provenance", genre: SCIENCE_FICTION}) { id genre } }')
            .execute()
            .path("addBook.genre").entity(JavaString).isEqualTo("SCIENCE_FICTION");
    }

    @Test
    aBatchedFieldResolvesTheBooksOfASelectionAtOnce(): void {
        this.tester.document("{ books { title salesRank } }")
            .execute()
            .path("books[1].salesRank").entity(Integer).isEqualTo(1);
    }

    @Test
    theDocumentationCommentsDescribeTheSchema(): void {
        const sdl = this.schema();
        Assertions.assertTrue(sdl.includes('"""\nA published novel.\n\nNovels are immutable.\n"""\ntype Novel {\n'
            + '  "the title, such as `\\"Dune\\"`"\n  title: String!\n}'), sdl);
        this.tester.document("{ novels { title } }")
            .execute()
            .path("novels[0].title").entity(JavaString).isEqualTo("Dune");
    }

    private schema(): string {
        const schema = this.resourceLoader.getResourceAsStream("classpath:META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").get();
        try {
            return new TextDecoder().decode(Uint8Array.from(schema.readAllBytes()));
        } finally {
            schema.close();
        }
    }
}
