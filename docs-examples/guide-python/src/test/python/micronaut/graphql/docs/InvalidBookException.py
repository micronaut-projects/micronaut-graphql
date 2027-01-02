from java.lang import RuntimeException


# tag::clazz[]
class InvalidBookException(RuntimeException):

    def __init__(self, violations: list[str]) -> None:
        super().__init__(", ".join(violations))
        self.violations = list(violations)
# end::clazz[]
