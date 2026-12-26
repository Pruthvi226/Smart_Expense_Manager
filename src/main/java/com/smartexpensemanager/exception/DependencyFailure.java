package com.smartexpensemanager.exception;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

public final class DependencyFailure {
    private DependencyFailure() {}

    public static boolean unavailable(Throwable cause) {
        for (int depth = 0; cause != null && depth < 20; cause = cause.getCause(), depth++) {
            if (cause instanceof CannotCreateTransactionException ||
                    cause instanceof DataAccessResourceFailureException ||
                    cause instanceof TransientDataAccessException ||
                    cause instanceof java.sql.SQLTransientException ||
                    cause instanceof org.hibernate.exception.JDBCConnectionException ||
                    (cause instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08"))) {
                return true;
            }
        }
        return false;
    }

    public static void respond(HttpServletResponse response) throws IOException {
        response.resetBuffer();
        response.setStatus(503);
        response.setHeader("Retry-After", "2");
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":503,\"message\":\"Service temporarily unavailable\"}");
    }
}
