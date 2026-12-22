# tag::imports[]
from contextlib import closing

from graphql import GraphQL
from graphql.schema import DataFetchingEnvironment
from graphql.schema.idl import RuntimeWiring, SchemaGenerator, SchemaParser, TypeDefinitionRegistry, TypeRuntimeWiring
from jakarta.inject import Singleton
from java.io import InputStream, InputStreamReader
from java.nio.charset import StandardCharsets
from micronaut.context.annotation import Bean, Factory, Replaces, Requires
from micronaut.core.io import ResourceResolver
from micronaut.graphql import GraphQLUploadScalar
from micronaut.http import MediaType

from .GraphQLFactory import GraphQLFactory
# end::imports[]


@Factory
@Requires(property="spec.name", value="UploadTest")
class UploadFactory:
    """Builds the GraphQL bean of the example of multipart uploads, which wires the Upload scalar."""

    def __init__(self) -> None:
        self._stored: dict[str, str] = {}

    @Bean
    @Singleton
    @Replaces(value=GraphQL, factory=GraphQLFactory)
    def graph_ql(self, resource_resolver: ResourceResolver) -> GraphQL:
        schema_parser = SchemaParser()
        type_registry = TypeDefinitionRegistry()
        for schema in ("classpath:schema.graphqls", "classpath:upload.graphqls"):
            type_registry.merge(schema_parser.parse(InputStreamReader(
                resource_resolver.getResourceAsStream(schema).orElseThrow(), StandardCharsets.UTF_8)))

        # tag::wiring[]
        def upload(env: DataFetchingEnvironment) -> bool:
            input = env.getArgument("input")
            for file in input.get("files"):
                with closing(file.getInputStream()) as content:
                    self._store(file.getFilename(), file.getContentType().orElse(None), content)
            return True

        runtime_wiring = (RuntimeWiring.newRuntimeWiring()
                          .scalar(GraphQLUploadScalar.UPLOAD)
                          .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                                .dataFetcher("upload", upload))
                          .build())
        # end::wiring[]

        return GraphQL.newGraphQL(SchemaGenerator().makeExecutableSchema(type_registry, runtime_wiring)).build()

    def stored(self) -> dict[str, str]:
        """Returns the content type and the content of each file stored, by file name."""
        return self._stored

    def _store(self, name: str, content_type: MediaType | None, content: InputStream) -> None:
        name_of_type = "" if content_type is None else content_type.getName()
        self._stored[name] = f"{name_of_type}:{bytes(content.readAllBytes()).decode('utf-8')}"
