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

import graphql.language.Description
import graphql.language.Document
import graphql.language.FieldDefinition
import graphql.language.InputValueDefinition
import graphql.language.ObjectTypeDefinition
import graphql.language.TypeName
import graphql.parser.Parser
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.TimeUnit

class SchemaPrinterSpec extends Specification {

    void "descriptions of several lines are block strings on lines of their own, as are the described arguments of a directive definition"() {
        given:
        String sdl = '''
            """
            A book.
            Of "quotes" and \\"""triple\\""" quotes.
            """
            type Book {
              """
              The title.
              Of the book.
              """
              title: String
            }
            directive @tag(
              """
              The name.
              Of the tag.
              """
              name: String
              """
              The second.
              Argument.
              """
              other: Int) on FIELD_DEFINITION
            '''

        expect:
        SchemaPrinter.print(Parser.parse(sdl)) == '''"""
A book.
Of "quotes" and \\"""triple\\""" quotes.
"""
type Book {
  """
  The title.
  Of the book.
  """
  title: String
}

directive @tag(
  """
  The name.
  Of the tag.
  """
  name: String
  """
  The second.
  Argument.
  """
  other: Int
) on FIELD_DEFINITION
'''
    }

    void "the arguments of a directive definition stay on its line unless one has a description"() {
        given:
        String sdl = '''
            "Formats a value"
            directive @format("The pattern" pattern: String, locale: String = "en") repeatable on FIELD_DEFINITION | ARGUMENT_DEFINITION
            directive @tag(name: String) on OBJECT
            '''

        expect:
        SchemaPrinter.print(Parser.parse(sdl)) == '''"Formats a value"
directive @format(
  "The pattern"
  pattern: String
  locale: String = "en"
) repeatable on FIELD_DEFINITION | ARGUMENT_DEFINITION

directive @tag(name: String) on OBJECT
'''
    }

    void "a description of several lines that reading a block string would change is an escaped string: #description"() {
        given:
        Document document = Document.newDocument().definition(ObjectTypeDefinition.newObjectTypeDefinition().name("Query")
                .fieldDefinition(FieldDefinition.newFieldDefinition().name("book").type(new TypeName("String"))
                        .inputValueDefinition(InputValueDefinition.newInputValueDefinition().name("title").type(new TypeName("String"))
                                .description(new Description(content, null, true)).build())
                        .build())
                .build()).build()

        when:
        String printed = SchemaPrinter.print(document)
        ObjectTypeDefinition query = Parser.parse(printed).getDefinitionsOfType(ObjectTypeDefinition)[0]

        then:
        query.fieldDefinitions[0].inputValueDefinitions[0].description.content == content
        printed.contains('"""') == block

        where:
        description                | content                | block
        "a trailing newline"       | "Title\n"              | false
        "a leading blank line"     | "\nTitle"              | false
        "shared indentation"       | "  Two\n  lines"        | false
        "a line of spaces"         | "One\n  \nTwo"          | false
        "two plain lines"          | "One\nTwo"              | true
    }

    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void "a schema with many descriptions of several lines prints in time linear in its size"() {
        given: "as many types, each with a description of several lines, as lines"
        StringBuilder sdl = new StringBuilder()
        5_000.times { sdl << "\"\"\"\nType $it.\nOf the schema.\n\"\"\"\ntype Type$it {\n  \"\"\"\nField.\nOf type $it.\n\"\"\"\n  field: String\n}\n" }

        when:
        String printed = SchemaPrinter.print(Document.newDocument().definitions(GeneratedModuleWriter.parse(sdl.toString())).build())

        then:
        printed.count('"""') == 4 * 5_000
        printed.contains('type Type4999 {\n  """\n  Field.\n  Of type 4999.\n  """\n  field: String\n}')
    }
}
