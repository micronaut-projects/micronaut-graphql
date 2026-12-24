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
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The stub server, driven by the declarative client.
 */
@Timeout(60)
class GraphQLStubServerSpec extends Specification {

    private static final Duration WAIT = Duration.ofSeconds(10)
    private static final String BOOK = '{"book":{"id":"1","title":"Excession"}}'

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

    void "a subscription receives each event and completes"() {
        given:
        stub.on("Ticks").thenEvents('{"ticks":1}', '{\n"ticks":2\n}')

        expect:
        sse().ticks(2).collectList().block(WAIT) == [1, 2]
        stub.requests()*.operationName() == ["Ticks"]
    }

    void "a subscription stubbed with data receives one event"() {
        given:
        stub.on("Ticks").thenData('{"ticks":7}')

        expect:
        sse().ticks(1).collectList().block(WAIT) == [7]
    }

    void "events are refused for an operation that is not a subscription"() {
        given:
        stub.on("Book").thenEvents(BOOK)

        when:
        client.book("1")

        then:
        def e = thrown(GraphQLClientException)
        e.errors[0].message() == "The operation Book is stubbed with events, but it is not a subscription"
    }

    void "closing the server cuts off an open stream"() {
        given:
        stub.on("Ticks").thenOpenStream('{"ticks":1}')
        def signals = new LinkedBlockingQueue<Object>()
        def subscription = sse().ticks(1).subscribe(
            { signals.add(it) }, { signals.add(it) }, { signals.add("complete") })

        expect:
        signals.poll(10, TimeUnit.SECONDS) == 1
        signals.poll(200, TimeUnit.MILLISECONDS) == null

        when:
        stub.close()

        then:
        signals.poll(10, TimeUnit.SECONDS) instanceof Throwable

        cleanup:
        subscription.dispose()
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

    void "a subscription is refused with errors"() {
        given:
        stub.on("Ticks").thenErrors("Not allowed")

        when:
        sse().ticks(1).collectList().block(WAIT)

        then:
        def e = thrown(GraphQLClientException)
        e.errors*.message() == ["Not allowed"]
    }

    void "a subscription over a WebSocket fails"() {
        given:
        stub.on("Ticks").thenEvents('{"ticks":1}')

        when:
        context.getBean(BookClient.OverWebSocket).ticks(1).collectList().block(WAIT)

        then:
        thrown(RuntimeException)
        stub.requests().empty
    }

    void "a PUT is refused"() {
        expect:
        send(HttpRequest.newBuilder(stub.uri()).PUT(HttpRequest.BodyPublishers.ofString("{}")).build())
            .statusCode() == 405
    }

    void "a body that is not a GraphQL request is refused: #body"() {
        when:
        def response = send(HttpRequest.newBuilder(stub.uri()).POST(HttpRequest.BodyPublishers.ofString(body)).build())

        then:
        response.statusCode() == 400
        response.body().contains("cannot read the request")
        stub.requests().empty

        where:
        body << ["", "not json", "[]", '{"query":"{"}', '{"variables":1}', '{"documentId":1}']
    }

    void "data that is not an object is refused when it is stubbed: #data"() {
        when:
        stub.on("Book").thenData(data)

        then:
        thrown(IllegalArgumentException)

        where:
        data << ["[1]", '{"book":', "", "1"]
    }

    void "a request is recorded with its documentId, and answered by its operation name: #method"() {
        given:
        stub.on("Book").thenData(BOOK)
        def builder = method == "POST"
            ? HttpRequest.newBuilder(stub.uri())
                .POST(HttpRequest.BodyPublishers.ofString('{"documentId":"abc","operationName":"Book"}'))
            : HttpRequest.newBuilder(URI.create("${stub.uri()}/graphql?documentId=abc&operationName=Book"))
                .GET()

        when:
        def response = send(builder.header("Authorization", "secret").build())
        def request = stub.requests()[0]

        then:
        response.body() == '{"data":' + BOOK + '}'
        request.documentId() == "abc"
        request.query() == null
        request.toString().contains("operationName=Book, documentId=abc")
        !request.toString().contains("secret")

        where:
        method << ["POST", "GET"]
    }

    void "a request with only a documentId is unmatched, and the answer names it"() {
        given:
        stub.on("Book").thenData(BOOK)

        when:
        def response = send(post('{"documentId":"abc","extensions":{"persistedQuery":{}}}'))

        then:
        response.statusCode() == 200
        response.body().contains("No stub for a request with the documentId abc and no operationName. Stubbed operations: Book")
    }

    void "an empty documentId is none"() {
        when:
        send(post('{"query":"{ a }","documentId":""}'))

        then:
        stub.requests()[0].documentId() == null
    }

    void "events answer a request that names its document by a documentId"() {
        given:
        stub.on("Ticks").thenEvents('{"ticks":1}')

        expect:
        send(post('{"documentId":"abc","operationName":"Ticks"}')).body().contains('data: {"data":{"ticks":1}}')
    }

    void "an event given as a whole response may have errors"() {
        given:
        stub.on("Ticks").thenEventResponses('{"data":{"ticks":1}}', '{\n"errors":[{"message":"Boom"}]\n}')
        def signals = new LinkedBlockingQueue<Object>()

        when:
        sse().ticks(2).subscribe({ signals.add(it) }, { signals.add(it) })

        then:
        signals.poll(10, TimeUnit.SECONDS) == 1
        def e = signals.poll(10, TimeUnit.SECONDS)
        e instanceof GraphQLClientException
        e.errors*.message() == ["Boom"]
    }

    void "an event response that is not a JSON object is refused when it is stubbed: #response"() {
        when:
        stub.on("Ticks").thenEventResponses(response)

        then:
        thrown(IllegalArgumentException)

        where:
        response << ["[1]", '{"data":', "", "null"]
    }

    void "JSON after white space has the media type of a GraphQL response"() {
        given:
        stub.on("Book").thenStatus(200, ' \r\n\t{"data":null}')

        expect:
        send(post('{"operationName":"Book"}')).headers().firstValue("content-type").get() == "application/graphql-response+json"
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
        304    | "{}" | "status 304 has no body"
    }

    void "a status without a body is sent with an empty one: #status"() {
        given:
        stub.on("Book").thenStatus(status, "")

        expect:
        send(post('{"operationName":"Book"}')).statusCode() == status

        where:
        status << [204, 304]
    }

    private HttpRequest post(String body) {
        HttpRequest.newBuilder(stub.uri()).POST(HttpRequest.BodyPublishers.ofString(body)).build()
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
