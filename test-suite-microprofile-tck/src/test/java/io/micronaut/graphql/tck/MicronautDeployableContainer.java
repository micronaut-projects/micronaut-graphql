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
package io.micronaut.graphql.tck;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.PropertySource;
import io.micronaut.graphql.microprofile.MicroProfilePropertySourceLoader;
import io.micronaut.runtime.server.EmbeddedServer;
import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.arquillian.container.spi.client.protocol.ProtocolDescription;
import org.jboss.arquillian.container.spi.client.protocol.metadata.HTTPContext;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.arquillian.container.spi.client.protocol.metadata.Servlet;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.ArchivePath;
import org.jboss.shrinkwrap.api.Node;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An Arquillian container that runs a deployment of the TCK on an embedded Micronaut server.
 *
 * <p>The classes of the deployment are not loaded from the archive: the harness compiles the
 * TCK's applications with the annotation processors of Micronaut GraphQL, and they are on the
 * classpath already. From the archive, the container reads the
 * {@code microprofile-config.properties} that configures the applications, which an application
 * has on its classpath: its properties are given to the application where the module of
 * MicroProfile GraphQL puts those of that file, which maps their {@code mp.graphql} keys.</p>
 */
public class MicronautDeployableContainer implements DeployableContainer<MicronautContainerConfiguration> {

    private static final String CONFIG_FILE = "META-INF/microprofile-config.properties";

    // the contexts of the deployments, by archive, for the fixtures of the tests
    private static final Map<String, ApplicationContext> DEPLOYED = new ConcurrentHashMap<>();

    private final Map<String, EmbeddedServer> servers = new HashMap<>();
    private MicronautContainerConfiguration configuration = new MicronautContainerConfiguration();

    @Override
    public Class<MicronautContainerConfiguration> getConfigurationClass() {
        return MicronautContainerConfiguration.class;
    }

    @Override
    public void setup(MicronautContainerConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public ProtocolDescription getDefaultProtocol() {
        // the tests run as clients: nothing is added to the archive
        return new ProtocolDescription("Local");
    }

    @Override
    public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
        ApplicationContext context = ApplicationContext.builder()
            // ahead of the file of the jar of the TCK, which the module reads from the classpath
            .propertySources(PropertySource.of("microprofile-config", configProperties(archive),
                MicroProfilePropertySourceLoader.POSITION + 1))
            .properties(Map.of("micronaut.server.port", configuration.getPort()))
            .build();
        EmbeddedServer server;
        try {
            context.start();
            server = context.getBean(EmbeddedServer.class).start();
        } catch (RuntimeException e) {
            context.close();
            throw new DeploymentException("Unable to start " + archive.getName(), e);
        }
        servers.put(archive.getName(), server);
        DEPLOYED.put(archive.getName(), context);
        HTTPContext http = new HTTPContext(server.getHost(), server.getPort());
        // the TCK resolves its paths against the root of the server
        http.add(new Servlet("graphql", ""));
        return new ProtocolMetaData().addContext(http);
    }

    @Override
    public void undeploy(Archive<?> archive) {
        EmbeddedServer server = servers.remove(archive.getName());
        DEPLOYED.remove(archive.getName());
        if (server != null) {
            server.getApplicationContext().close();
        }
    }

    /**
     * @param archiveName the name of the archive of a deployment
     * @return the context of the deployment, while it is deployed
     */
    static Optional<ApplicationContext> deployed(String archiveName) {
        return Optional.ofNullable(DEPLOYED.get(archiveName));
    }

    private static Map<String, Object> configProperties(Archive<?> archive) throws DeploymentException {
        Properties properties = new Properties();
        for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
            Node node = entry.getValue();
            if (node.getAsset() != null && entry.getKey().get().endsWith(CONFIG_FILE)) {
                try (InputStream in = node.getAsset().openStream()) {
                    properties.load(in);
                } catch (IOException e) {
                    throw new DeploymentException("Unable to read " + entry.getKey().get(), e);
                }
            }
        }
        Map<String, Object> values = new HashMap<>();
        properties.stringPropertyNames().forEach(key -> values.put(key, properties.getProperty(key)));
        return values;
    }
}
