from abc import ABC, abstractmethod

from java.lang import AutoCloseable
from java.util.concurrent import LinkedBlockingQueue, TimeUnit
from micronaut.websocket.annotation import ClientWebSocket, OnMessage


@ClientWebSocket(uri="/graphql-ws", subprotocol="graphql-transport-ws")
class GraphQLWsTestClient(ABC, AutoCloseable):
    """A graphql-ws client for the tests, which queues the messages of the server."""

    def __init__(self) -> None:
        self._messages = LinkedBlockingQueue()

    @OnMessage
    def on_message(self, message: str) -> None:
        self._messages.add(message)

    @abstractmethod
    def send(self, message: str) -> None:
        ...

    def next(self) -> str:
        """Returns the next message from the server, waiting for up to 10 seconds."""
        message = self._messages.poll(10, TimeUnit.SECONDS)
        if message is None:
            raise AssertionError("No message from the server")
        return message
