# tag::imports[]
from graphql import ExecutionResult
from jakarta.inject import Singleton
from java.util.concurrent import CompletionStage
from micronaut.context.annotation import Requires
from micronaut.graphql import GraphQLInterceptor, GraphQLRequest
from micronaut.http import HttpStatus
from micronaut.http.exceptions import HttpStatusException
# end::imports[]


@Requires(property="spec.name", value="TenantInterceptorTest")
# tag::clazz[]
@Singleton
class TenantInterceptor(GraphQLInterceptor):

    def intercept(self, request: GraphQLRequest, chain: GraphQLInterceptor.Chain) -> CompletionStage[ExecutionResult]:
        tenant = request.getExtensions().get("tenant")
        if tenant is None:
            raise HttpStatusException(HttpStatus.BAD_REQUEST, "A tenant is required")
        request.configureExecutionInput(lambda input: input.graphQLContext({"tenant": tenant}))
        return chain.proceed(request)
# end::clazz[]
