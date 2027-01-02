from java.lang import RuntimeException


# tag::clazz[]
class BookNotFoundException(RuntimeException):

    def __init__(self, id: str) -> None:
        super().__init__(f"No book {id}")
        self.id = id
# end::clazz[]
