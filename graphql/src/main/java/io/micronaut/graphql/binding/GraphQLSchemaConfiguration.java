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
package io.micronaut.graphql.binding;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.scheduling.TaskExecutors;

import java.util.List;

/**
 * Configuration of the schema that is built from {@code @GraphQLApi} beans.
 *
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLSchemaConfiguration.PREFIX)
public class GraphQLSchemaConfiguration {

    /**
     * The prefix of the schema configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".schema";

    /**
     * The property that enables the endpoint that prints the schema.
     */
    public static final String PRINTER_ENABLED_CONFIG = PREFIX + ".printer.enabled";

    /**
     * The property that enables the check that the SDL files on the classpath are those that the
     * application was compiled with.
     */
    public static final String CHECK_FILES_CONFIG = PREFIX + ".check-files";

    /**
     * The default value of whether the SDL files on the classpath are checked.
     */
    public static final boolean DEFAULT_CHECK_FILES = true;

    /**
     * The default value of whether blocking resolver methods run on an executor.
     */
    public static final boolean DEFAULT_OFFLOAD_BLOCKING = true;

    private List<String> locations = List.of();
    private boolean offloadBlocking = DEFAULT_OFFLOAD_BLOCKING;
    private boolean checkFiles = DEFAULT_CHECK_FILES;
    private String blockingExecutor = TaskExecutors.BLOCKING;
    private PrinterConfiguration printer = new PrinterConfiguration();

    /**
     * @return the locations of the SDL files
     */
    public List<String> getLocations() {
        return locations;
    }

    /**
     * Sets the locations of the SDL files, such as {@code classpath:graphql/schema.graphqls}.
     * By default, the files that the annotation processor found under
     * {@code src/main/resources/graphql} when the application compiled.
     *
     * @param locations the locations of the SDL files
     */
    public void setLocations(List<String> locations) {
        this.locations = List.copyOf(locations);
    }

    /**
     * @return whether the SDL files on the classpath are checked
     */
    public boolean isCheckFiles() {
        return checkFiles;
    }

    /**
     * Sets whether the application fails to start when an SDL file on the classpath is not the
     * one that the application was compiled with: one that changed, was added or was deleted
     * since, which the application would not load, as it builds the schema that the annotation
     * processor compiled into its classes. Default {@value #DEFAULT_CHECK_FILES}.
     *
     * @param checkFiles whether the SDL files on the classpath are checked
     */
    public void setCheckFiles(boolean checkFiles) {
        this.checkFiles = checkFiles;
    }

    /**
     * @return whether blocking resolver methods run on an executor
     */
    public boolean isOffloadBlocking() {
        return offloadBlocking;
    }

    /**
     * Sets whether resolver methods that block run on the {@link #getBlockingExecutor() blocking
     * executor}, rather than on the thread that executes the request, which is an event loop
     * thread for HTTP and WebSocket requests. A method blocks unless it returns a
     * {@code CompletionStage} or a reactive type, or is annotated with {@code @NonBlocking}.
     * A method annotated with {@code @ExecuteOn} runs on the executor it names.
     * Default {@value #DEFAULT_OFFLOAD_BLOCKING}.
     *
     * @param offloadBlocking whether blocking resolver methods run on an executor
     */
    public void setOffloadBlocking(boolean offloadBlocking) {
        this.offloadBlocking = offloadBlocking;
    }

    /**
     * @return the name of the executor that runs blocking resolver methods
     */
    public String getBlockingExecutor() {
        return blockingExecutor;
    }

    /**
     * Sets the name of the executor that runs blocking resolver methods.
     * Default {@value TaskExecutors#BLOCKING}.
     *
     * @param blockingExecutor the name of the executor
     */
    public void setBlockingExecutor(String blockingExecutor) {
        this.blockingExecutor = blockingExecutor;
    }

    /**
     * @return the schema printer endpoint configuration
     * @since 6.0.0
     */
    public PrinterConfiguration getPrinter() {
        return printer;
    }

    /**
     * Sets the schema printer endpoint configuration.
     *
     * @param printer the schema printer configuration
     * @since 6.0.0
     */
    public void setPrinter(PrinterConfiguration printer) {
        this.printer = printer;
    }

    /**
     * Configuration of the {@code /graphql/schema} SDL printer endpoint.
     *
     * @since 6.0.0
     */
    @ConfigurationProperties(PrinterConfiguration.PREFIX)
    public static class PrinterConfiguration implements Toggleable {

        /**
         * The prefix of the schema printer configuration properties.
         */
        public static final String PREFIX = "printer";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = false;

        private boolean enabled = DEFAULT_ENABLED;

        /**
         * @return whether the schema printer endpoint is enabled
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether the {@code /graphql/schema} endpoint serves the schema as SDL.
         * Default {@value #DEFAULT_ENABLED}.
         *
         * @param enabled whether the endpoint is enabled
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
