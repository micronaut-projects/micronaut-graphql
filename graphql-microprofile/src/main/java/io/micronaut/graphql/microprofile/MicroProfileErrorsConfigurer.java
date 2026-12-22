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
package io.micronaut.graphql.microprofile;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Maps the error configuration of MicroProfile GraphQL onto that of Micronaut GraphQL, from the
 * configuration of the application, its environment variables and system properties, and the
 * file of MicroProfile Config:
 *
 * <ul>
 *     <li>{@value #DEFAULT_ERROR_MESSAGE} onto {@code graphql.execution.errors.default-message},
 *     unless that is set;</li>
 *     <li>{@value #SHOW_ERROR_MESSAGE}, or {@value #EXCEPTIONS_WHITE_LIST}, onto
 *     {@code graphql.execution.errors.show-messages-for}, in addition to its own;</li>
 *     <li>{@value #HIDE_ERROR_MESSAGE}, or {@value #EXCEPTIONS_BLACK_LIST}, onto
 *     {@code graphql.execution.errors.hide-messages-for}, in addition to its own.</li>
 * </ul>
 *
 * <p>A property of MicroProfile Config is read by its name, by its name in kebab case, and by its
 * name in lower case, which an environment variable such as {@code MP_GRAPHQL_DEFAULTERRORMESSAGE}
 * gives. {@link MicroProfileExceptionResolver} shows the messages of checked exceptions.</p>
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = GraphQLExecutionConfiguration.class)
final class MicroProfileErrorsConfigurer implements BeanCreatedEventListener<GraphQLExecutionConfiguration> {

    /**
     * The message of an error whose exception message is hidden.
     */
    static final String DEFAULT_ERROR_MESSAGE = "mp.graphql.defaultErrorMessage";

    /**
     * The value of {@value #DEFAULT_ERROR_MESSAGE} when it is not set, as MicroProfile GraphQL defines it.
     */
    static final String SERVER_ERROR = "Server Error";

    /**
     * The exceptions whose messages are shown, as the {@code ConfigKey} of MicroProfile GraphQL names them.
     */
    static final String EXCEPTIONS_WHITE_LIST = "mp.graphql.exceptionsWhiteList";

    /**
     * The exceptions whose messages are hidden, as the {@code ConfigKey} of MicroProfile GraphQL names them.
     */
    static final String EXCEPTIONS_BLACK_LIST = "mp.graphql.exceptionsBlackList";

    /**
     * The exceptions whose messages are shown, as the specification of MicroProfile GraphQL names them.
     */
    static final String SHOW_ERROR_MESSAGE = "mp.graphql.showErrorMessage";

    /**
     * The exceptions whose messages are hidden, as the specification of MicroProfile GraphQL names them.
     */
    static final String HIDE_ERROR_MESSAGE = "mp.graphql.hideErrorMessage";

    private static final String ERRORS = GraphQLExecutionConfiguration.PREFIX + "."
        + GraphQLExecutionConfiguration.ErrorsConfiguration.PREFIX + ".";

    private final Environment environment;

    /**
     * @param environment the environment, which has the configuration of the application
     */
    MicroProfileErrorsConfigurer(Environment environment) {
        this.environment = environment;
    }

    @Override
    public GraphQLExecutionConfiguration onCreated(BeanCreatedEvent<GraphQLExecutionConfiguration> event) {
        // the configuration of the errors is bound to that of the execution, as a bean only when it has properties
        GraphQLExecutionConfiguration.ErrorsConfiguration errors = event.getBean().getErrors();
        if (!environment.containsProperty(ERRORS + "default-message")) {
            errors.setDefaultMessage(property(DEFAULT_ERROR_MESSAGE).orElse(SERVER_ERROR));
        }
        List<String> show = classNames(SHOW_ERROR_MESSAGE, EXCEPTIONS_WHITE_LIST);
        if (!show.isEmpty()) {
            errors.setShowMessagesFor(union(errors.getShowMessagesFor(), show));
        }
        List<String> hide = classNames(HIDE_ERROR_MESSAGE, EXCEPTIONS_BLACK_LIST);
        if (!hide.isEmpty()) {
            errors.setHideMessagesFor(union(errors.getHideMessagesFor(), hide));
        }
        return event.getBean();
    }

    private Optional<String> property(String key) {
        for (String name : names(key)) {
            Optional<String> value = environment.getProperty(name, String.class);
            if (value.isPresent()) {
                return value;
            }
        }
        return Optional.empty();
    }

    /**
     * @return the class names that the properties list, as a comma-separated list or a list
     */
    private List<String> classNames(String... keys) {
        List<String> classNames = new ArrayList<>();
        for (String key : keys) {
            for (String name : names(key)) {
                Optional<List<String>> values = environment.getProperty(name, Argument.listOf(String.class));
                if (values.isPresent()) {
                    for (String value : values.get()) {
                        for (String className : value.split(",")) {
                            if (!className.isBlank()) {
                                classNames.add(className.strip());
                            }
                        }
                    }
                    break;
                }
            }
        }
        return classNames;
    }

    private static Set<String> names(String key) {
        Set<String> names = new LinkedHashSet<>();
        names.add(key);
        names.add(NameUtils.hyphenate(key));
        names.add(key.toLowerCase(Locale.ROOT));
        return names;
    }

    private static List<String> union(List<String> configured, List<String> mapped) {
        Set<String> union = new LinkedHashSet<>(configured);
        union.addAll(mapped);
        return List.copyOf(union);
    }
}
