package com.springer.coffee.app.config;

import org.h2.tools.Server;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.sql.SQLException;

/**
 * Exposes the local in-memory H2 database over TCP so an external client such as
 * IntelliJ's Database tool can inspect the exact schema and rows the application uses.
 *
 * <p>Why this exists: {@code jdbc:h2:mem:coffee} is scoped to the application JVM.
 * Connecting to the same URL from another process creates a different, empty database.
 * A TCP server started inside this JVM bridges that gap.
 *
 * <p>The bean is local-profile only. Never enable it in production: it would expose the
 * database to any process that can reach the port. The server binds to localhost by
 * default; do not add {@code -tcpAllowOthers} unless remote access is explicitly needed.
 *
 * <p>The server is deliberately a JVM-wide singleton. The test suite creates several
 * Spring contexts in one JVM (MOCK, RANDOM_PORT, MockMvc variants); a per-context server
 * would race for port 9092. One server is enough because all contexts share the same
 * {@code mem:coffee} database name and {@code DB_CLOSE_DELAY=-1}.
 */
@Configuration(proxyBeanMethods = false)
@Profile("local")
public class LocalH2ServerConfig {

    private static final Logger log = LoggerFactory.getLogger(LocalH2ServerConfig.class);

    private static Server sharedServer;
    private static int sharedPort = -1;

    @Bean(destroyMethod = "")
    public Server h2TcpServer(@Value("${coffee.local.h2-tcp-port:9092}") int port)
            throws SQLException {
        synchronized (LocalH2ServerConfig.class) {
            if (sharedServer == null) {
                Server server = Server.createTcpServer(
                        "-tcpPort", String.valueOf(port),
                        "-tcpDaemon");
                server.start();
                sharedServer = server;
                sharedPort = server.getPort();
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    Server current = sharedServer;
                    if (current != null) {
                        current.stop();
                    }
                }, "local-h2-tcp-shutdown"));
                log.info("Local H2 TCP server started on tcp://localhost:{} (local profile only)",
                        sharedPort);
            } else {
                log.info("Local H2 TCP server already running on tcp://localhost:{}", sharedPort);
            }
            return sharedServer;
        }
    }
}
