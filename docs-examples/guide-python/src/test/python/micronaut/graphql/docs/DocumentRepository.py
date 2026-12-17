from abc import ABC, abstractmethod


class DocumentRepository(ABC):
    """A store of documents, such as a table of a database."""

    @abstractmethod
    def find_body(self, id: str) -> str | None:
        ...
