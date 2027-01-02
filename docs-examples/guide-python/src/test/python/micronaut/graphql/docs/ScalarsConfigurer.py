# tag::imports[]
from graphql.scalars import ExtendedScalars
from graphql.schema.idl import RuntimeWiring
from jakarta.inject import Singleton
from micronaut.graphql.binding import RuntimeWiringConfigurer
# end::imports[]


# tag::clazz[]
@Singleton
class ScalarsConfigurer(RuntimeWiringConfigurer):

    def configure(self, builder: RuntimeWiring.Builder) -> None:
        builder.scalar(ExtendedScalars.Url)
# end::clazz[]
