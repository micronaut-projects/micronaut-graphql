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
package example.observability;

import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Source;
import org.dataloader.DataLoader;

import java.util.concurrent.CompletionStage;

/**
 * The authors of books, by the data loader of a registry bean, which GraphQL uses as it is, as
 * no resolver is batched when this bean is.
 */
@GraphQLApi
@Requires(property = "example.scheduled-registry", value = "true")
public class WriterApi {

    @Field
    public CompletionStage<Author> writer(@Source Book book, DataLoader<String, Author> authors) {
        return authors.load(book.authorId());
    }
}
