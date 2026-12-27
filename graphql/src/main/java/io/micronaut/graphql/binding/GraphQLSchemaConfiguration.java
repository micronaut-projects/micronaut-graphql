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
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.scheduling.TaskExecutors;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

    /**
     * The default value of whether unwired schema directives fail startup.
     */
    public static final boolean DEFAULT_CHECK_UNWIRED_DIRECTIVES = true;

    /**
     * The default value of whether resolver {@code DataLoader} parameters are verified at startup.
     */
    public static final boolean DEFAULT_CHECK_DATA_LOADERS = true;

    private List<String> locations = List.of();
    private boolean offloadBlocking = DEFAULT_OFFLOAD_BLOCKING;
    private boolean checkFiles = DEFAULT_CHECK_FILES;
    private boolean checkUnwiredDirectives = DEFAULT_CHECK_UNWIRED_DIRECTIVES;
    private Set<String> inertDirectives = Set.of();
    private boolean checkDataLoaders = DEFAULT_CHECK_DATA_LOADERS;
    private String blockingExecutor = TaskExecutors.BLOCKING;
    private PrinterConfiguration printer = new PrinterConfiguration();
    private ScalarsConfiguration scalars = new ScalarsConfiguration();

    /**
     * @return the locations of the SDL files
     */
    public List<String> getLocations() {
        return locations;
    }

    /**
     * Sets the locations of the SDL files, such as classpath:graphql/schema.graphqls.
     * By default, the files that the annotation processor found under
     * src/main/resources/graphql when the application compiled.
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
     * Sets whether the {@code GraphQL} schema checks fail when an SDL file on the classpath is not
     * the one that the application was compiled with: one that changed, was added or was deleted
     * since, which the application would not load, as it builds the schema that the annotation
     * processor compiled into its classes. The {@code GraphQL} bean is built lazily on first use
     * unless an eager bean (such as {@code ManifestDocumentStore} when persisted-document
     * validation is enabled) requests it during startup. Default {@value #DEFAULT_CHECK_FILES}.
     *
     * @param checkFiles whether the SDL files on the classpath are checked
     */
    public void setCheckFiles(boolean checkFiles) {
        this.checkFiles = checkFiles;
    }

    /**
     * @return whether unwired schema directives fail schema initialization
     * @since 6.0.0
     */
    public boolean isCheckUnwiredDirectives() {
        return checkUnwiredDirectives;
    }

    /**
     * Sets whether schema initialization fails when the schema applies a non-built-in directive
     * that has no {@code SchemaDirectiveWiring} registered and is not listed in
     * {@code inert-directives}. The {@code GraphQL} bean is built lazily on first use unless an
     * eager bean (such as {@code ManifestDocumentStore} when persisted-document validation is
     * enabled) requests it during startup. Default {@value #DEFAULT_CHECK_UNWIRED_DIRECTIVES}.
     *
     * @param checkUnwiredDirectives whether unwired schema directives fail schema initialization
     * @since 6.0.0
     */
    public void setCheckUnwiredDirectives(boolean checkUnwiredDirectives) {
        this.checkUnwiredDirectives = checkUnwiredDirectives;
    }

    /**
     * @return directive names that are intentionally left unwired
     * @since 6.0.0
     */
    public Set<String> getInertDirectives() {
        return inertDirectives;
    }

    /**
     * Sets directive names (without the leading {@code @}) that are intentionally left without a
     * {@code SchemaDirectiveWiring}, such as metadata-only directives.
     *
     * @param inertDirectives the inert directive names
     * @since 6.0.0
     */
    public void setInertDirectives(@Nullable Set<String> inertDirectives) {
        this.inertDirectives = inertDirectives == null ? Set.of() : Set.copyOf(inertDirectives);
    }

    /**
     * @return whether resolver {@code DataLoader} parameters are verified when the schema is built
     * @since 6.0.0
     */
    public boolean isCheckDataLoaders() {
        return checkDataLoaders;
    }

    /**
     * Sets whether schema initialization verifies that resolver {@code DataLoader} parameters have
     * a matching {@link io.micronaut.graphql.DataLoaderRegistrar} (or custom
     * {@code DataLoaderRegistry}). Because the {@code GraphQL} bean is built lazily on first use
     * (unless an eager bean such as {@code ManifestDocumentStore} triggers it), the check runs on
     * first execution by default. Default {@value #DEFAULT_CHECK_DATA_LOADERS}.
     *
     * @param checkDataLoaders whether resolver {@code DataLoader} parameters are verified on schema build
     * @since 6.0.0
     */
    public void setCheckDataLoaders(boolean checkDataLoaders) {
        this.checkDataLoaders = checkDataLoaders;
    }

    /**
     * @return whether blocking resolver methods run on an executor
     */
    public boolean isOffloadBlocking() {
        return offloadBlocking;
    }

    /**
     * Sets whether resolver methods that block run on the blocking
     * executor, rather than on the thread that executes the request, which is an event loop
     * thread for HTTP and WebSocket requests. A method blocks unless it returns a
     * CompletionStage or a reactive type, or is annotated with @NonBlocking.
     * A method annotated with @ExecuteOn runs on the executor it names.
     * Default true.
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
     * Default blocking.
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
     * @return the scalar wiring configuration
     * @since 6.0.0
     */
    public ScalarsConfiguration getScalars() {
        return scalars;
    }

    /**
     * Sets the scalar wiring configuration.
     *
     * @param scalars the scalar configuration
     * @since 6.0.0
     */
    public void setScalars(ScalarsConfiguration scalars) {
        this.scalars = Objects.requireNonNull(scalars);
    }

    /**
     * Configuration for built-in GraphQL scalar wiring.
     *
     * @since 6.0.0
     */
    @ConfigurationProperties(ScalarsConfiguration.PREFIX)
    public static class ScalarsConfiguration {

        /**
         * The prefix of the scalar configuration properties.
         */
        public static final String PREFIX = "scalars";

        private Set<String> disabled = Set.of();
        private Map<String, String> aliases = Map.of();

        /**
         * @return the names of built-in scalars that must not be wired automatically
         */
        public Set<String> getDisabled() {
            return disabled;
        }

        /**
         * Sets the names of built-in scalars (Long, BigInteger, BigDecimal, Date, Time,
         * LocalDateTime, DateTime) to disable from automatic wiring, for example when a custom
         * module supplies them instead.
         *
         * @param disabled the built-in scalar names to disable
         */
        public void setDisabled(@Nullable Set<String> disabled) {
            this.disabled = disabled == null ? Set.of() : Set.copyOf(disabled);
        }

        /**
         * @return aliases mapping built-in scalar names to alternate SDL scalar names
         */
        public Map<String, String> getAliases() {
            return aliases;
        }

        /**
         * Sets aliases mapping built-in scalar names (for example Date or DateTime) to alternate
         * SDL scalar names (for example LocalDate or OffsetDateTime). When a built-in scalar is
         * aliased, it is wired under the alias name instead of its default name.
         *
         * @param aliases the built-in scalar name to SDL alias name map
         */
        public void setAliases(@Nullable @MapFormat(keyFormat = StringConvention.RAW) Map<String, String> aliases) {
            this.aliases = aliases == null ? Map.of() : Map.copyOf(aliases);
        }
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
