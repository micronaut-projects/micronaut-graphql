# tag::clazz[]
from java.lang import String
from java.util.concurrent import CopyOnWriteArrayList
from micronaut.graphql.client import GraphQLClientAttributes
from micronaut.http import MutableHttpRequest
from micronaut.http.annotation import ClientFilter, RequestFilter

from .Branch import Branch


@Branch
@ClientFilter
class OperationFilter:

    def __init__(self):
        self.operations = CopyOnWriteArrayList()

    @RequestFilter
    def record(self, request: MutableHttpRequest) -> None:
        kind = request.getAttribute(GraphQLClientAttributes.OPERATION_TYPE, String).orElseThrow()
        name = request.getAttribute(GraphQLClientAttributes.OPERATION_NAME, String).orElse("anonymous")
        self.operations.add(f"{kind} {name}")
# end::clazz[]
