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
package io.micronaut.graphql.client.it

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

class GraphQLClientAttributesSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer)

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
        'spec.name'                             : 'GraphQLClientAttributesSpec',
        'micronaut.http.services.attributes.url': server.URL.toString()])

    @Unroll
    void "a filter reads the type and the name of the #operation operation"() {
        given:
        AttributeFilter filter = context.getBean(AttributeFilter)
        filter.seen.clear()

        when:
        send(context.getBean(AttributeClient))

        then:
        filter.seen == [attributes]

        where:
        operation      | send                                          | attributes
        "query"        | { AttributeClient c -> c.books() }            | "query Titles"
        "GET query"    | { AttributeClient c -> c.booksByGet() }       | "query TitlesByGet"
        "anonymous"    | { AttributeClient c -> c.anonymous() }        | "query null"
        "mutation"     | { AttributeClient c -> c.addBook() }          | "mutation AddBook"
        "subscription" | { AttributeClient c -> c.ticks().blockLast() } | "subscription Ticks"
    }

    void "a filter reads them on the hash alone and on its retry with the document"() {
        given:
        ApplicationContext persisting = ApplicationContext.run([
            'spec.name'                                : 'GraphQLClientAttributesSpec',
            'micronaut.http.services.attributes.url'   : server.URL.toString(),
            'graphql.client.automatic-persisted-queries': true])
        AttributeFilter filter = persisting.getBean(AttributeFilter)

        when:
        persisting.getBean(CannedAttributeClient).persisted("method")

        then:
        server.applicationContext.getBean(CannedApi).apqLog == ["POST hash only", "POST with document"]
        filter.seen == ["query Retried", "query Retried"]

        cleanup:
        persisting?.close()
    }

    void "a filter reads them on an operation with @defer"() {
        given:
        AttributeFilter filter = context.getBean(AttributeFilter)
        filter.seen.clear()

        when:
        CannedClient.DeferredBook book = context.getBean(CannedAttributeClient).deferred("defer-multipart")

        then:
        book.detail() == "Multipart"
        filter.seen == ["query Deferred"]
    }
}
