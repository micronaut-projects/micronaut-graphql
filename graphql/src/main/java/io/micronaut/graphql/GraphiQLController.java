/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.graphql;

import io.micronaut.graphql.ws.GraphQLWsConfiguration;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DefaultPropertyPlaceholderResolver;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.IOUtils;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.core.value.MapPropertyResolver;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static io.micronaut.http.MediaType.TEXT_HTML;

/**
 * The GraphiQL controller serving the GraphiQL HTML page.
 *
 * @author Marcel Overdijk
 * @author James Kleeh
 * @since 1.0
 */
@Controller("${" + GraphQLConfiguration.PREFIX + "." + GraphQLConfiguration.GraphiQLConfiguration.PATH_CONFIG + ":"
        + GraphQLConfiguration.GraphiQLConfiguration.DEFAULT_PATH + "}")
@RequiresGraphQL
@Requires(property = GraphQLConfiguration.GraphiQLConfiguration.ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
public class GraphiQLController {

    /**
     * An exact npm version, or a dist-tag.
     */
    private static final Pattern NPM_VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.+_-]*");

    private final GraphQLConfiguration graphQLConfiguration;
    private final GraphQLConfiguration.GraphiQLConfiguration graphiQLConfiguration;
    private final @Nullable GraphQLWsConfiguration graphQLWsConfiguration;

    private final ResourceResolver resourceResolver;
    private final ConversionService conversionService;
    private final String rawTemplate;
    private final Supplier<String> resolvedTemplate;

    /**
     * Default constructor.
     *
     * @param graphQLConfiguration   the {@link GraphQLConfiguration} instance
     * @param graphQLWsConfiguration the {@link GraphQLWsConfiguration} instance, or {@code null}
     *                               when {@code graphql.graphql-ws.enabled} is {@code false}
     * @param resourceResolver       the {@link ResourceResolver} instance
     * @param conversionService      the {@link ConversionService} instance
     */
    public GraphiQLController(
            GraphQLConfiguration graphQLConfiguration,
            @Nullable GraphQLWsConfiguration graphQLWsConfiguration,
            ResourceResolver resourceResolver,
            ConversionService conversionService) {
        this.graphQLConfiguration = graphQLConfiguration;
        this.graphiQLConfiguration = graphQLConfiguration.getGraphiql();
        this.graphQLWsConfiguration = graphQLWsConfiguration;
        this.resourceResolver = resourceResolver;
        this.conversionService = conversionService;
        // Load the raw template (variables are not yet resolved).
        // This means we fail fast if the template cannot be loaded resulting in a ConfigurationException at startup.
        this.rawTemplate = loadTemplate(graphiQLConfiguration.getTemplatePath());
        this.resolvedTemplate = SupplierUtil.memoized(this::resolvedTemplate);
    }

    /**
     * Handles the incoming GraphiQL {@code GET} requests.
     *
     * @return the GraphiQL page
     */
    @Get(produces = TEXT_HTML + ";charset=UTF-8")
    @Header(name = "X-Content-Type-Options", value = "nosniff")
    public String get() {
        return resolvedTemplate.get();
    }

    private String loadTemplate(final String templateFile) {
        Optional<InputStream> template = resourceResolver.getResourceAsStream(templateFile);
        if (template.isPresent()) {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(template.get(), StandardCharsets.UTF_8))) {
                return IOUtils.readText(in);
            } catch (IOException e) {
                throw new ConfigurationException("Cannot read GraphiQL template: " + templateFile, e);
            }
        } else {
            throw new ConfigurationException("Cannot find GraphiQL template: " + templateFile);
        }
    }

    private String resolvedTemplate() {
        Map<String, String> parameters = new HashMap<>();
        graphiQLConfiguration.getTemplateParameters().forEach((name, value) ->
                // De-capitalize and de-hyphenate the parameter names.
                // Otherwise, `graphiql.template-parameters.magicWord` would be put as `magic-word` in the
                // parameters map as Micronaut normalises properties and stores them lowercase hyphen separated.
                parameters.put(NameUtils.decapitalize(NameUtils.dehyphenate(name)), value));
        // the versions go into URLs of unpkg.com, in HTML attributes and in a script, where no
        // escaping keeps them from naming another package or file: only a version is accepted.
        // Built-in parameters are put last so template-parameters cannot override escaped values.
        parameters.put("graphiqlVersion", npmVersion("graphql.graphiql.version", graphiQLConfiguration.getVersion()));
        parameters.put("graphiqlExplorerPluginVersion", npmVersion("graphql.graphiql.explorer-plugin-version",
                graphiQLConfiguration.getExplorerPluginVersion()));
        parameters.put("graphqlPath", escapeJsString(GraphQLConfiguration.withLeadingSlash(graphQLConfiguration.getPath())));
        String graphQLWsPath = graphQLWsConfiguration != null && graphQLWsConfiguration.isEnabled()
                ? GraphQLConfiguration.withLeadingSlash(graphQLWsConfiguration.getPath()) : "";
        parameters.put("graphqlWsPath", escapeJsString(graphQLWsPath));
        parameters.put("pageTitle", escapeHtml(graphiQLConfiguration.getPageTitle()));
        parameters.put("graphiqlPath", escapeJsString(GraphQLConfiguration.withLeadingSlash(graphiQLConfiguration.getPath())));
        return replaceParameters(this.rawTemplate, parameters);
    }

    private String replaceParameters(final String str, final Map<String, String> parameters) {
        var map = new HashMap<String, Object>(parameters);
        var propertyResolver = new MapPropertyResolver(map);
        var propertyPlaceholderResolver = new DefaultPropertyPlaceholderResolver(propertyResolver, conversionService);
        // a placeholder that no parameter resolves fails with its name, rather than serving the
        // template with the placeholder in it
        return propertyPlaceholderResolver.resolveRequiredPlaceholders(str);
    }

    /**
     * @return the version, if it is an npm version or tag: letters, digits, dots, plus and minus
     * signs, and underscores, starting with a letter or digit
     * @throws ConfigurationException otherwise
     */
    private static String npmVersion(String property, String version) {
        if (!NPM_VERSION.matcher(version).matches()) {
            throw new ConfigurationException(property + " must be an npm version or tag, such as 3.0.6 or latest, but was: "
                    + version);
        }
        return version;
    }

    private static String escapeHtml(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeJsString(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '"' -> sb.append("\\\"");
                case '<' -> sb.append("\\x3c");
                case '>' -> sb.append("\\x3e");
                case '&' -> sb.append("\\x26");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\u2028' -> sb.append("\\u2028");
                case '\u2029' -> sb.append("\\u2029");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
