package com.example.questionnaire.warehouse;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrinoClientTest {

    @Test
    void anUnreadablePasswordFileFailsTheStatementWithAClearMessage() {
        WarehouseProperties p = new WarehouseProperties();
        p.setUrl("jdbc:trino://127.0.0.1:1/iceberg");
        p.setPasswordFile("/nonexistent/trino-password");
        assertThatThrownBy(() -> new TrinoClient(p).execute("SELECT 1"))
                .isInstanceOf(TrinoClient.WarehouseException.class)
                .hasMessageContaining("cannot read the warehouse password file");
    }

    @Test
    void anUnreachableServerSurfacesAsAWarehouseExceptionNamingTheStatement() {
        WarehouseProperties p = new WarehouseProperties();
        p.setUrl("jdbc:trino://127.0.0.1:1/iceberg");
        TrinoClient c = new TrinoClient(p);
        assertThatThrownBy(() -> c.query("SELECT   1\n  FROM t")).isInstanceOf(TrinoClient.WarehouseException.class)
                .hasMessageContaining("SELECT 1 FROM t");
    }
}
