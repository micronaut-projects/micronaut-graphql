from typing import Annotated

from jakarta.inject import Inject
from java.lang import String
from micronaut.core.io import ResourceResolver
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest
class ProductApiTest:

    tester: Annotated[GraphQLTester, Inject]
    resource_resolver: Annotated[ResourceResolver, Inject]

    @Test
    def test_the_directives_are_defined_and_applied(self) -> None:
        stream = self.resource_resolver.getResourceAsStream("classpath:META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls").get()
        try:
            sdl = bytes(stream.readAllBytes()).decode("utf-8")
        finally:
            stream.close()
        assert "directive @key(fields: String!) repeatable on OBJECT | INTERFACE" in sdl, sdl
        assert 'type Product @key(fields: "id") {\n  id: ID!\n  name: String!\n}' in sdl, sdl

    @Test
    def test_the_product_is_queried(self) -> None:
        (self.tester.document("{ product(id: \"1\") { name } }")
            .execute()
            .path("product.name").entity(String).isEqualTo("Kettle"))
