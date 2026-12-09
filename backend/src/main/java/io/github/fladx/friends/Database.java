package io.github.fladx.friends;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

record Database(String url, String user, String password) {
    @FunctionalInterface interface Job<T> { T run(Connection connection) throws SQLException; }
    @FunctionalInterface interface Row<T> { T map(ResultSet row) throws SQLException; }

    <T> T transaction(Job<T> work) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        }
    }

    static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = prepare(connection, sql, args)) { return statement.executeUpdate(); }
    }

    static <T> List<T> select(Connection connection, String sql, Row<T> mapper, Object... args) throws SQLException {
        try (var statement = prepare(connection, sql, args); var rows = statement.executeQuery()) {
            List<T> results = new ArrayList<>();
            while (rows.next()) results.add(mapper.map(rows));
            return List.copyOf(results);
        }
    }

    static <T> Optional<T> first(Connection connection, String sql, Row<T> mapper, Object... args) throws SQLException {
        return select(connection, sql, mapper, args).stream().findFirst();
    }

    private static PreparedStatement prepare(Connection connection, String sql, Object... args) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            return statement;
        } catch (SQLException | RuntimeException error) {
            try { statement.close(); }
            catch (SQLException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }
}
