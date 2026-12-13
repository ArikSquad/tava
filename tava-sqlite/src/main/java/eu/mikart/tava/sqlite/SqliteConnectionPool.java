package eu.mikart.tava.sqlite;

import eu.mikart.tava.jdbc.DelegatingConnection;
import eu.mikart.tava.jdbc.StatementCache;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;

final class SqliteConnectionPool implements AutoCloseable {
    private static final int DEFAULT_MAX_IDLE = Math.max(8, Runtime.getRuntime().availableProcessors() * 2);
    private static final int DEFAULT_STATEMENT_CACHE_SIZE = 64;

    private final String url;
    private final SqliteOptions options;
    private final Connection keepAlive;
    private final ConcurrentLinkedDeque<Connection> idle = new ConcurrentLinkedDeque<>();
    private final AtomicBoolean journalModeApplied = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    SqliteConnectionPool(String url, SqliteOptions options, Connection keepAlive) {
        this.url = url;
        this.options = options;
        this.keepAlive = keepAlive;
        if (keepAlive != null) {
            journalModeApplied.set(true);
        }
    }

    Connection borrow() throws SQLException {
        if (closed.get()) throw new SQLException("SQLite pool is closed");
        Connection physical;
        while ((physical = idle.pollFirst()) != null) {
            try {
                if (!physical.isClosed()) {
                    return new PooledConnection(physical);
                }
            } catch (SQLException ignored) {
                closeQuietly(physical);
            }
        }
        physical = openAndConfigure();
        return new PooledConnection(physical);
    }

    private Connection openAndConfigure() throws SQLException {
        Connection raw = DriverManager.getConnection(url);
        try {
            applyPragmas(raw, options, journalModeApplied.compareAndSet(false, true));
            return StatementCache.wrap(raw, DEFAULT_STATEMENT_CACHE_SIZE);
        } catch (SQLException | RuntimeException failure) {
            closeQuietly(raw);
            throw failure;
        }
    }

    static void applyPragmas(Connection connection, SqliteOptions options, boolean applyJournalMode)
            throws SQLException {
        try (Statement statement = connection.createStatement()) {
            if (applyJournalMode) {
                statement.execute(
                        "PRAGMA journal_mode = " + options.journalMode().name());
            }
            statement.execute("PRAGMA foreign_keys = " + (options.foreignKeys() ? "ON" : "OFF"));
            statement.execute("PRAGMA synchronous = " + options.synchronous().name());
            statement.execute("PRAGMA busy_timeout = " + options.busyTimeout().toMillis());
        }
    }

    private void release(Connection physical) {
        if (closed.get()) {
            closeQuietly(physical);
            return;
        }
        try {
            if (physical.isClosed()) return;
            if (!physical.getAutoCommit()) {
                try {
                    physical.rollback();
                } catch (SQLException ignored) {
                }
                physical.setAutoCommit(true);
            }
        } catch (SQLException failure) {
            closeQuietly(physical);
            return;
        }
        if (idle.size() >= DEFAULT_MAX_IDLE) {
            closeQuietly(physical);
            return;
        }
        idle.offerFirst(physical);
        if (closed.get()) {
            drainIdle();
        }
    }

    private void drainIdle() {
        Connection physical;
        while ((physical = idle.pollFirst()) != null) {
            closeQuietly(physical);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        drainIdle();
        if (keepAlive != null) {
            try {
                keepAlive.close();
            } catch (SQLException failure) {
                throw new IllegalStateException("Close SQLite memory database", failure);
            }
        }
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
        }
    }

    private final class PooledConnection extends DelegatingConnection {
        private boolean released;

        PooledConnection(Connection delegate) {
            super(delegate);
        }

        @Override
        public void close() {
            if (released) return;
            released = true;
            release(delegate);
        }

        @Override
        public boolean isClosed() throws SQLException {
            return released || delegate.isClosed();
        }
    }
}
