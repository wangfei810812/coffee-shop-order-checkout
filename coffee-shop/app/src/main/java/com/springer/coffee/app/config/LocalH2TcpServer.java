package com.springer.coffee.app.config;

import org.h2.tools.Server;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.sql.SQLException;

/**
 * Exposes the local in-memory H2 database over TCP so an external client such as
 * IntelliJ's Database tool can inspect the exact schema and rows the application uses.
 *
 * <p>Why this exists: {@code jdbc:h2:mem:coffee} is scoped to the application JVM.
 * Connecting to the same URL from another process creates a different, empty database.
 * A TCP server started inside this JVM bridges that gap.
 *
 * <p>Local-profile only. Never enable it in production: it would expose the database to any
 * process that can reach the port. The server binds to localhost by default; do not add
 * {@code -tcpAllowOthers} unless remote access is explicitly needed.
 *
 * <p>The server is deliberately a JVM-wide singleton. The test suite creates several Spring
 * contexts in one JVM (MOCK, RANDOM_PORT, MockMvc variants); a per-context server would race
 * for port 9092. One server is enough because all contexts share the same {@code mem:coffee}
 * database name and {@code DB_CLOSE_DELAY=-1}.
 *
 * <p>Starting it is best effort. A debugging convenience must never make the application
 * fail to boot: when the port is already taken (a second local JVM, or an IDE run), startup
 * logs a warning and continues.
 */
@Component
@Profile("local")
public class LocalH2TcpServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LocalH2TcpServer.class);
    private static final Object LOCK = LocalH2TcpServer.class;

    private static Server sharedServer;
    private static int sharedPort = -1;

    private final int port;
    private volatile boolean running;

    public LocalH2TcpServer(@Value("${coffee.local.h2-tcp-port:9092}") int port) {
        this.port = port;
    }

    @Override
    public void start() {
        synchronized (LOCK) {
            if (sharedServer != null) {
                log.info("Local H2 TCP server already running on tcp://localhost:{}", sharedPort);
                running = true;
                return;
            }
            try {
                Server server = Server.createTcpServer(
                        "-tcpPort", String.valueOf(port),
                        "-tcpDaemon");
                server.start();
                sharedServer = server;
                sharedPort = server.getPort();
                Runtime.getRuntime().addShutdownHook(
                        new Thread(this::stopShared, "local-h2-tcp-shutdown"));
                log.info("Local H2 TCP server started on tcp://localhost:{} (local profile only)",
                        sharedPort);
                running = true;
            } catch (SQLException | RuntimeException e) {
                // Degrade, never fail: the app and the build must start even when another
                // local JVM already owns the port.
                log.warn("Local H2 TCP server not started on port {} ({}). IntelliJ Database "
                                + "inspection is unavailable; set coffee.local.h2-tcp-port to a "
                                + "free port if you need it.",
                        port, e.getMessage());
                running = false;
            }
        }
    }

    private void stopShared() {
        Server current = sharedServer;
        if (current != null) {
            current.stop();
        }
    }

    /**
     * The server is JVM-wide, not context-wide. Stopping it when one Spring context closes
     * (the test suite closes several) would break the others, so shutdown is left to the JVM
     * hook registered in {@link #start()}.
     */
    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
