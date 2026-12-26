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
package io.micronaut.graphql.processor

import spock.lang.Specification

/**
 * The documentation comments, as each compiler gives them, turned into descriptions.
 */
class DescriptionsSpec extends Specification {

    void "a comment #form is split into its main description and its block tags"() {
        when:
        Descriptions.Doc doc = Descriptions.parse(raw, false)

        then:
        doc.main() == "A book.\n\nIts second paragraph."
        doc.tag("param", "title") == "the title, on two lines"
        doc.tag("return") == "the book"
        doc.tag("since") == "1.0"

        where:
        form                                       | raw
        "as javac gives it"                        | " A book.\n\n Its second paragraph.\n\n @param title the title,\n   on two lines\n @return the book\n @since 1.0\n"
        "with its delimiters, as Groovy gives it"  | "/**\n     * A book.\n     *\n     * Its second paragraph.\n     *\n     * @param title the title,\n     *   on two lines\n     * @return the book\n     * @since 1.0\n     */"
        "with the stars of its lines"              | "A book.\n *\n * Its second paragraph.\n * @param title the title,\n * on two lines\n * @return the book\n * @since 1.0"
    }

    void "the markup #markup becomes #text"() {
        expect:
        Descriptions.parse(markup, false).main() == text

        where:
        markup                                         | text
        "Has {@code List<String>}."                    | "Has `List<String>`."
        "Has {@code {a}} braces."                      | "Has `{a}` braces."
        "See {@link Book}."                            | "See Book."
        "See {@link Book#title()}."                    | "See Book.title."
        "See {@link #title(String, int)}."             | "See title."
        "See {@linkplain Book the books}."             | "See the books."
        "At most {@value #MAX}."                       | "At most MAX."
        "Is {@literal a<b> & c}."                      | "Is a<b> & c."
        "{@inheritDoc} More."                          | "More."
        "Is <em>very</em> <b>bold</b>."                | "Is very bold."
        "Is <code>x</code>."                           | "Is `x`."
        "One.<p>Two.</p><p>Three."                     | "One.\n\nTwo.\n\nThree."
        "Line<br>break."                               | "Line\nbreak."
        "Items:<ul><li>one</li><li>two</li></ul>"      | "Items:\n\n- one\n\n- two"
        "A &lt;tag&gt; &amp; &#64;annotation &quot;."  | "A <tag> & @annotation \"."
        "Out of range &#99999999; and &#x110000;."     | "Out of range &#99999999; and &#x110000;."
        "Beyond an int &#99999999999999;."             | "Beyond an int &#99999999999999;."
        "A surrogate &#xD800; and &#x1F600;."          | "A surrogate &#xD800; and \uD83D\uDE00."
        "In hexadecimal &#x41;&#X41;&#X6a;."           | "In hexadecimal AAj."
        "Indexes a[0] and [Book]."                     | "Indexes a[0] and [Book]."
        "  Lines\n   joined\n\tinto one.  "            | "Lines joined into one."
    }

    void "a KDoc link becomes its name"() {
        expect:
        Descriptions.parse("Lists the [Book]s of an [io.example.Author], not a [link](https://example.com) or a[0].", true).main() ==
                "Lists the Books of an io.example.Author, not a [link](https://example.com) or a[0]."
    }

    void "a KDoc comment documents its constructor properties with @property"() {
        when:
        Descriptions.Doc doc = Descriptions.parse("/**\n * A book.\n *\n * @property title the title\n * @param isbn the ISBN\n */", true)

        then:
        doc.main() == "A book."
        doc.tag("property", "title") == "the title"
        doc.tag("param", "isbn") == "the ISBN"
    }

    void "a KDoc @param tag may name its parameter in brackets"() {
        when:
        Descriptions.Doc doc = Descriptions.parse("/**\n * Lists books.\n *\n * @param[first] page size\n * @param after the cursor\n * @property[title] the title\n */", true)

        then:
        doc.tag("param", "first") == "page size"
        doc.tag("param", "after") == "the cursor"
        doc.tag("property", "title") == "the title"
    }

    void "a KDoc @param or @property tag may name its parameter in brackets after a space"() {
        when:
        Descriptions.Doc doc = Descriptions.parse("/**\n * Lists books.\n *\n * @param [first] page size\n * @property [title] the title\n */", true)

        then:
        doc.tag("param", "first") == "page size"
        doc.tag("property", "title") == "the title"
    }

    void "a comment of block tags alone has no main description"() {
        expect:
        Descriptions.parse(" @return the age\n", false).main() == null
        Descriptions.parse(" @return the age\n", false).tag("return") == "the age"
    }
}
