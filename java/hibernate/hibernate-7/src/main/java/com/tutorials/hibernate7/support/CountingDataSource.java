package com.tutorials.hibernate7.support;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * A tiny pooling {@link DataSource} that counts what reaches the JDBC driver: single statement
 * executions, rows added to a batch and batches sent.
 *
 * <p>Hibernate's own {@code Statistics} counts prepared statements, which is the right measure
 * for the N+1 problem (lesson 4) but cannot tell a batch of 20 inserts from 20 separate inserts.
 * Counting {@code executeBatch()} on the real driver can, which is what lesson 11 needs.
 *
 * <p>Hibernate gets it through the standard setting {@code jakarta.persistence.nonJtaDataSource}
 * (a {@code DataSource} instance or a JNDI name). It is support code for the tutorial, not a
 * production pool: use HikariCP or your application server's pool for that.
 *
 * @author Animesh Kumar Dubey
 */
public final class CountingDataSource implements DataSource, AutoCloseable {

    private final String url;
    private final String user;
    private final String password;
    private final Deque<Connection> idle = new ArrayDeque<>();
    private final List<Connection> physical = new ArrayList<>();
    private final AtomicInteger executions = new AtomicInteger();
    private final AtomicInteger batchedRows = new AtomicInteger();
    private final AtomicInteger batches = new AtomicInteger();

    /**
     * Creates the data source; no connection is opened until the first {@link #getConnection()}.
     *
     * @param url JDBC URL
     * @param user user name
     * @param password password
     */
    public CountingDataSource(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /** @return the JDBC URL */
    public String url() {
        return url;
    }

    /** @return statements executed one by one (execute, executeQuery, executeUpdate) */
    public int executions() {
        return executions.get();
    }

    /** @return rows added to a batch with addBatch() */
    public int batchedRows() {
        return batchedRows.get();
    }

    /** @return batches sent with executeBatch() */
    public int batches() {
        return batches.get();
    }

    /** Sets every counter back to zero. */
    public void reset() {
        executions.set(0);
        batchedRows.set(0);
        batches.set(0);
    }

    @Override
    public synchronized Connection getConnection() throws SQLException {
        Connection target = idle.poll();
        if (target == null) {
            target = DriverManager.getConnection(url, user, password);
            physical.add(target);
        }
        return pooled(target);
    }

    @Override
    public Connection getConnection(String username, String pass) throws SQLException {
        throw new SQLFeatureNotSupportedException("credentials are fixed per data source");
    }

    private synchronized void release(Connection target) throws SQLException {
        if (!target.getAutoCommit()) {
            // Never hand a connection with an open transaction to the next session.
            target.rollback();
            target.setAutoCommit(true);
        }
        idle.push(target);
    }

    /** Closes every physical connection. */
    @Override
    public synchronized void close() {
        for (Connection each : physical) {
            try {
                each.close();
            } catch (SQLException ignored) {
                // closing a broken connection: nothing more to do
            }
        }
        physical.clear();
        idle.clear();
    }

    private Connection pooled(Connection target) {
        boolean[] closed = {false};
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "close":
                    if (!closed[0]) {
                        closed[0] = true;
                        release(target);
                    }
                    return null;
                case "isClosed":
                    return closed[0];
                default:
                    Object result = invoke(target, method, args);
                    return result instanceof Statement ? counting((Statement) result) : result;
            }
        };
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private Statement counting(Statement target) {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "execute":
                case "executeQuery":
                case "executeUpdate":
                case "executeLargeUpdate":
                    executions.incrementAndGet();
                    break;
                case "addBatch":
                    batchedRows.incrementAndGet();
                    break;
                case "executeBatch":
                case "executeLargeBatch":
                    batches.incrementAndGet();
                    break;
                default:
                    break;
            }
            return invoke(target, method, args);
        };
        Class<?> type = target instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
        if (target instanceof java.sql.CallableStatement) {
            type = java.sql.CallableStatement.class;
        }
        return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @Override
    public PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        // not used
    }

    @Override
    public void setLoginTimeout(int seconds) {
        // not used
    }

    @Override
    public int getLoginTimeout() {
        return 0;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
