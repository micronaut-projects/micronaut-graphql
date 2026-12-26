/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.client.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.reflect.ClassUtils
import io.micronaut.graphql.client.GraphQLClientException
import io.micronaut.http.client.exceptions.HttpClientResponseException
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Timeout

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.time.Duration
import java.util.concurrent.CompletionException

/**
 * The stub server, driven by the declarative client.
 */
@Timeout(60)
class GraphQLStubServerSpec extends Specification {

    private static final Duration WAIT = Duration.ofSeconds(10)
    private static final String BOOK = '{"book":{"id":"1","title":"Excession"}}'
    private static final String QUERY = '{"query":"query Book { book }"}'

    @AutoCleanup
    GraphQLStubServer stub = GraphQLStubServer.start()

    @AutoCleanup
    ApplicationContext context

    BookClient client

    def setup() {
        context = context()
        client = context.getBean(BookClient)
    }

    void "the server module is not on the class path"() {
        expect:
        !ClassUtils.isPresent("io.micronaut.graphql.GraphQLController", getClass().classLoader)
    }

    void "it listens on the loopback interface"() {
        expect:
        InetAddress.getByName(stub.uri().host).loopbackAddress
        stub.uri().port > 0
    }

    void "it answers by the name of the only operation of a document, and records the request"() {
        given:
        stub.on("Book").thenData(BOOK)

        when:
        def book = client.book("1")
        def request = stub.requests()[0]

        then:
        book == new Book("1", "Excession")
        stub.requests().size() == 1
        request.method() == "POST"
        request.path() == "/graphql"
        request.operationName() == "Book"
        request.query().startsWith('query Book(')
        request.variables() == [id: "1"]
        request.extensions() == [:]
        request.headers().get("content-type")[0].startsWith("application/json")
        request.headers().get("CONTENT-TYPE") == request.headers().get("content-type")
        // toString leaves the headers, which may hold credentials, out
        !request.toString().contains("application/json")

        when:
        request.variables().clear()

        then:
        thrown(UnsupportedOperationException)
    }

    void "it answers by the operation name that the request gives"() {
        given:
        stub.on("One").thenData('{"one":"1"}')
            .on("Two").thenData('{"two":"2"}')

        expect:
        client.two() == "2"
        stub.requests()*.operationName() == ["Two"]
    }

    void "the last stub of an operation replaces the one before"() {
        given:
        stub.on("Book").thenData(BOOK)
        stub.on("Book").thenData('''
            {
              "book": null
            }
            ''')

        expect:
        client.book("1") == null
    }

    void "it reads a GET request"() {
        given:
        stub.on("Find").thenData('{"find":{"id":"1","title":"Excession"}}')
        def title = 'a b+c & d=e %20 é'

        when:
        def book = client.find(title, null)
        def request = stub.requests()[0]

        then:
        book == new Book("1", "Excession")
        request.method() == "GET"
        request.operationName() == "Find"
        request.variables().title == title
        request.query().contains('find(title: $title, genre: $genre)')
    }

    void "errors are read"() {
        given:
        stub.on("Book").thenErrors("Boom", 'Bang "quoted"')

        when:
        client.book("1")

        then:
        def e = thrown(GraphQLClientException)
        e.errors*.message() == ["Boom", 'Bang "quoted"']
    }

    void "a status and a body are sent as they are"() {
        when:
        stub.on("Book").thenStatus(status, body)
        client.book("1")

        then:
        def e = thrown(HttpClientResponseException)
        e.status.code == status

        where:
        status | body
        503    | "Down for maintenance"
        500    | ""
    }

    void "a body may have both data and errors"() {
        given:
        stub.on("Book").thenStatus(200, '{"data":{"book":{"id":"1","title":"Excession"}},"errors":[{"message":"Partly"}]}')

        when:
        def response = client.bookResponse("1")

        then:
        response.errors()*.message() == ["Partly"]
        response.data().title() == "Excession"
    }

    void "an unmatched request names the stubbed operations"() {
        when:
        client.book("1")

        then:
        def none = thrown(GraphQLClientException)
        none.errors[0].message() == "No stub for the operation Book. Stubbed operations: none"

        when:
        stub.on("Two").thenData("{}").on("Find").thenData("{}")
        client.anonymous()

        then:
        def anonymous = thrown(GraphQLClientException)
        anonymous.errors[0].message() == "No stub for an anonymous operation. Stubbed operations: Find, Two"
        stub.requests().size() == 2
    }

    void "a persisted query is answered once its document is sent"() {
        given:
        stub.on("Book").thenData(BOOK)
        def persisted = context(['graphql.client.automatic-persisted-queries': true])

        when:
        def book = persisted.getBean(BookClient).book("1")
        def (hashOnly, withDocument) = stub.requests()

        then:
        book.title() == "Excession"
        stub.requests().size() == 2
        hashOnly.query() == null
        hashOnly.operationName() == null
        hashOnly.extensions().persistedQuery.sha256Hash
        withDocument.operationName() == "Book"
        withDocument.extensions() == hashOnly.extensions()

        cleanup:
        persisted.close()
    }

    void "closing does not wait for a request that has not arrived whole"() {
        given:
        def socket = new Socket(stub.uri().host, stub.uri().port)
        socket.outputStream << "POST / HTTP/1.1\r\nHost: stub\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{"
        socket.outputStream.flush()
        // until the handler waits for the rest
        Thread.sleep(200)

        when:
        stub.close()

        then:
        stub.requests().empty

        cleanup:
        socket.close()
    }

    void "a closed server accepts no connection, and can be closed again"() {
        given:
        def uri = stub.uri()

        when:
        stub.close()
        stub.close()
        send(HttpRequest.newBuilder(uri).GET().build())

        then:
        thrown(IOException)
    }

    void "a subscription over server-sent events is refused"() {
        given:
        stub.on("Ticks").thenData('{"ticks":1}')

        when:
        sse().ticks(1).collectList().block(WAIT)

        then:
        def e = thrown(GraphQLClientException)
        e.errors*.message() == ["The GraphQL stub server answers queries and mutations only, not subscriptions"]
    }

    void "a WebSocket handshake is refused with 501"() {
        when:
        HttpClient.newHttpClient().withCloseable {
            it.newWebSocketBuilder()
                .buildAsync(URI.create("ws://${stub.uri().authority}/graphql"), [:] as WebSocket.Listener)
                .join()
        }

        then:
        def e = thrown(CompletionException)
        (e.cause as WebSocketHandshakeException).response.statusCode() == 501
        stub.requests().empty
    }

    void "a PUT is refused"() {
        expect:
        send(HttpRequest.newBuilder(stub.uri()).PUT(HttpRequest.BodyPublishers.ofString("{}")).build())
            .statusCode() == 405
    }

    void "a body that is not a GraphQL request is refused: #body"() {
        when:
        def response = send(post(body))

        then:
        response.statusCode() == 400
        response.body().contains("cannot read the request")
        stub.requests().empty

        where:
        body << ["", "not json", "[]", '{"query":"{"}']
    }

    void "data is sent as it is written, with its numbers"() {
        given:
        String data = '{"price":1.10,"exact":0.1000000000000000000001,"huge":1e400}'
        stub.on("Book").thenData(data)

        expect:
        send(post(QUERY)).body() == '{"data":' + data + '}'
    }

    void "data that is not an object is refused when it is stubbed: #data"() {
        when:
        stub.on("Book").thenData(data)

        then:
        thrown(IllegalArgumentException)

        where:
        data << ["[1]", '{"book":', "", "1", '{"book":null}} trailing', '{} , "errors":[{"message":"smuggled"}]']
    }

    void "JSON after white space has the media type of a GraphQL response"() {
        given:
        stub.on("Book").thenStatus(200, ' \r\n\t{"data":null}')

        expect:
        send(post(QUERY)).headers().firstValue("content-type").get() == "application/graphql-response+json"
    }

    void "a response that HTTP cannot carry is refused when it is stubbed: #status"() {
        when:
        stub.on("Book").thenStatus(status, body)

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains(message)

        where:
        status | body | message
        101    | ""   | "from 200 to 599, not 101"
        199    | ""   | "from 200 to 599, not 199"
        600    | ""   | "from 200 to 599, not 600"
        204    | "x"  | "status 204 has no body"
        205    | "x"  | "status 205 has no body"
        304    | "{}" | "status 304 has no body"
    }

    void "a status without a body is sent with an empty one: #status"() {
        given:
        stub.on("Book").thenStatus(status, "")

        expect:
        send(post(QUERY)).statusCode() == status

        where:
        status << [204, 205, 304]
    }

    void "an operation name that the document does not define is refused"() {
        given:
        stub.on("Two").thenData('{"two":"2"}')

        when:
        def response = send(post('{"query":"query One { one }","operationName":"Two"}'))

        then:
        response.statusCode() == 422
        response.body() == '{"errors":[{"message":"The document has no operation Two"}]}'
    }

    void "a POST request that is not application/json is refused: #contentType"() {
        given:
        stub.on("Book").thenData(BOOK)
        def request = HttpRequest.newBuilder(stub.uri()).POST(HttpRequest.BodyPublishers.ofString(QUERY))
        if (contentType != null) {
            request.header("Content-Type", contentType)
        }

        when:
        def response = send(request.build())

        then:
        response.statusCode() == 415
        stub.requests().empty

        where:
        contentType << [null, "text/plain", "application/x-www-form-urlencoded"]
    }

    void "a content type may have parameters"() {
        given:
        stub.on("Book").thenData('{"book":null}')

        expect:
        send(HttpRequest.newBuilder(stub.uri())
            .header("Content-Type", "Application/JSON; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(QUERY))
            .build()).statusCode() == 200
    }

    void "a request without a document is refused: #method #request"() {
        given:
        stub.on("Book").thenData(BOOK)

        when:
        def response = send(method == "GET" ? get(request) : post(request))

        then:
        response.statusCode() == 422
        response.body().contains("The query parameter is required")

        where:
        method | request
        "GET"  | "operationName=Book"
        "POST" | '{"operationName":"Book"}'
        "POST" | '{"query":1,"operationName":"Book"}'
        "POST" | '{"documentId":"abc","operationName":"Book"}'
    }

    void "a request with both a document and a documentId is refused"() {
        given:
        stub.on("Book").thenData(BOOK)

        expect:
        send(post('{"query":"query Book { book }","documentId":"abc"}')).statusCode() == 400
        stub.requests().empty
    }

    void "an empty document beside the hash of a persisted query is none: #method"() {
        when:
        def response = send(method == "GET" ? get(request) : post(request))

        then:
        response.body().contains("PersistedQueryNotFound")
        stub.requests()[0].query() == null

        where:
        method | request
        "GET"  | "query=&extensions=%7B%22persistedQuery%22%3A%7B%22sha256Hash%22%3A%22abc%22%7D%7D"
        "POST" | '{"query":"","extensions":{"persistedQuery":{"sha256Hash":"abc"}}}'
    }

    void "parameters of a wrong type are refused: #method #request"() {
        given:
        stub.on("Book").thenData(BOOK)

        expect:
        send(method == "GET" ? get(request) : post(request)).statusCode() == 422
        stub.requests().empty

        where:
        method | request
        "POST" | '{"query":"query Book { book }","operationName":1}'
        "POST" | '{"query":"query Book { book }","variables":1}'
        "POST" | '{"query":"query Book { book }","extensions":[]}'
        "POST" | '{"query":"query Book { book }","documentId":1}'
        "GET"  | "query=query%20Book%20%7B%20book%20%7D&variables=null"
        "GET"  | "query=query%20Book%20%7B%20book%20%7D&extensions=%5B1%5D"
    }

    void "a parameter that is not JSON cannot be read"() {
        expect:
        send(get("query=query%20Book%20%7B%20book%20%7D&variables=%7B")).statusCode() == 400
    }

    void "a GET request runs a query only: #kind"() {
        given:
        stub.on("Add").thenData('{"add":1}')

        when:
        def byGet = send(get("query=${kind}%20Add%20%7B%20add%20%7D"))

        then:
        byGet.statusCode() == 405
        byGet.body().contains("GET")

        where:
        kind << ["mutation", "subscription"]
    }

    void "a mutation is answered over POST"() {
        given:
        stub.on("Add").thenData('{"add":1}')

        expect:
        send(post('{"query":"mutation Add { add }"}')).body() == '{"data":{"add":1}}'
    }

    void "empty optional parameters are omitted: #method"() {
        given:
        stub.on("Book").thenData('{"book":null}')

        when:
        def response = send(method == "GET" ? get(request) : post(request))
        def received = stub.requests()[0]

        then:
        response.body() == '{"data":{"book":null}}'
        received.operationName() == "Book"
        received.variables() == [:]
        received.extensions() == [:]

        where:
        method | request
        "GET"  | "query=query%20Book%20%7B%20book%20%7D&operationName=&variables=&extensions=&documentId="
        "POST" | '{"query":"query Book { book }","operationName":""}'
    }

    private HttpRequest post(String body) {
        HttpRequest.newBuilder(stub.uri())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
    }

    private HttpRequest get(String query) {
        HttpRequest.newBuilder(URI.create("${stub.uri()}/graphql?${query}")).build()
    }

    private ApplicationContext context(Map<String, Object> properties = [:]) {
        ApplicationContext.run(properties + ['micronaut.http.services.stub.url': stub.uri().toString()])
    }

    private BookClient.Sse sse() {
        context.getBean(BookClient.Sse)
    }

    private static HttpResponse<String> send(HttpRequest request) {
        HttpClient.newHttpClient().withCloseable {
            it.send(request, HttpResponse.BodyHandlers.ofString())
        }
    }
}
