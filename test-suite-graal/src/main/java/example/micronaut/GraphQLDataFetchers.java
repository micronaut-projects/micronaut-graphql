package example.micronaut;

import graphql.schema.DataFetcher;
import io.micronaut.graphql.pagination.Connection;
import jakarta.inject.Singleton;

import java.util.Map;

@Singleton
public class GraphQLDataFetchers {

    private final DbRepository dbRepository;

    public GraphQLDataFetchers(DbRepository dbRepository) {
        this.dbRepository = dbRepository;
    }

    public DataFetcher<Book> getBookByIdDataFetcher() {
        return dataFetchingEnvironment -> {
            String bookId = dataFetchingEnvironment.getArgument("id");
            return dbRepository.findAllBooks()
                .stream()
                .filter(book -> book.id().equals(bookId))
                .findFirst()
                .orElse(null);
        };
    }

    public DataFetcher<Connection<Book>> getBookPageDataFetcher() {
        return dataFetchingEnvironment -> BookPages.page(dbRepository.findAllBooks(),
            dataFetchingEnvironment.getArgument("first"), dataFetchingEnvironment.getArgument("after"));
    }

    public DataFetcher<Book> getFindBookDataFetcher() {
        return dataFetchingEnvironment -> {
            Map<String, Object> by = dataFetchingEnvironment.getArgument("by");
            return dbRepository.findAllBooks()
                .stream()
                .filter(book -> book.id().equals(by.get("id")) || book.name().equals(by.get("name")))
                .findFirst()
                .orElse(null);
        };
    }

    public DataFetcher<Author> getAuthorDataFetcher() {
        return dataFetchingEnvironment -> {
            Book book = dataFetchingEnvironment.getSource();
            Author authorBook = book.author();
            return dbRepository.findAllAuthors()
                .stream()
                .filter(author -> author.id().equals(authorBook.id()))
                .findFirst()
                .orElse(null);
        };
    }

}
