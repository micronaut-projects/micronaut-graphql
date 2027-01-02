from typing import Annotated

from jakarta.inject import Inject
from java.lang import IllegalStateException
from micronaut.context.annotation import Property
from micronaut.graphql.test import GraphQLTester
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test


@MicronautTest
@Property(name="spec.name", value="TenantInterceptorTest")
class TenantInterceptorTest:

    tester: Annotated[GraphQLTester, Inject]

    @Test
    def test_a_request_with_a_tenant_is_executed(self) -> None:
        self.tester.document("{ books { title } }").extension("tenant", "acme").executeAndVerify()

    @Test
    def test_a_request_without_a_tenant_is_rejected(self) -> None:
        Assertions.assertThrows(IllegalStateException, lambda: self.tester.document("{ books { title } }").execute())
