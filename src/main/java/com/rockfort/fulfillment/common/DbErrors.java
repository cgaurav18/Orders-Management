package com.rockfort.fulfillment.common;

import java.sql.SQLException;

/** Helpers to classify database errors precisely instead of guessing. */
public final class DbErrors {

    /** PostgreSQL SQLSTATE for unique_violation. */
    private static final String UNIQUE_VIOLATION = "23505";

    private DbErrors() {
    }

    public static boolean isUniqueViolation(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
