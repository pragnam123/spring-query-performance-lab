package com.example.querylab.config;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Counts SQL DML/DQL statements executed by Hibernate during the current request.
 */
public class SqlStatementInspector implements StatementInspector {

    @Override
    public String inspect(String sql) {
        if (sql != null) {
            String normalized = sql.stripLeading().toUpperCase();
            if (normalized.startsWith("SELECT")
                    || normalized.startsWith("INSERT")
                    || normalized.startsWith("UPDATE")
                    || normalized.startsWith("DELETE")) {
                QueryCountHolder.increment();
            }
        }
        return sql;
    }
}
