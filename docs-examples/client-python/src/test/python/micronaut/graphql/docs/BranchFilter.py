# tag::clazz[]
from java.util.concurrent.atomic import AtomicInteger
from micronaut.http import MutableHttpRequest
from micronaut.http.annotation import ClientFilter, RequestFilter

from .Branch import Branch


@Branch
@ClientFilter
class BranchFilter:

    def __init__(self):
        self.requests = AtomicInteger()

    @RequestFilter
    def add_branch(self, request: MutableHttpRequest) -> None:
        self.requests.incrementAndGet()
        request.header("X-Branch", "central")
# end::clazz[]
