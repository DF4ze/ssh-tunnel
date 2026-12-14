package fr.ses10doigts.service;

import fr.ses10doigts.config.DbProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DbServiceTest {

    private DbService service() {
        DbProperties props = new DbProperties();
        DbProperties.Target local = new DbProperties.Target();
        local.setUrl("jdbc:mysql://localhost:1/x");
        props.getTargets().put("local", local);
        return new DbService(props);
    }

    @Test
    void unknownTargetIsReported() {
        assertTrue(service().executeReadOnlyQuery("SELECT 1", "nope").contains("non configurée"));
    }

    @Test
    void writeIsRefusedOnDefaultTarget() {
        assertTrue(service().executeReadOnlyQuery("DELETE FROM t", null).contains("Requête refusée"));
    }

    @Test
    void validationAcceptsReadsOnly() {
        assertDoesNotThrow(() -> DbService.validateReadOnly("SELECT 1;"));
        assertThrows(IllegalArgumentException.class, () -> DbService.validateReadOnly("SELECT 1; DROP TABLE t"));
    }
}
