package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class LockedWriteErrorTest {
    @Test
    void recognisesWrappedSqliteBusy() {
        var e = new IllegalStateException(
                "An exception thrown while executing sql: INSERT ...",
                new SQLException("[SQLITE_BUSY] The database file is locked (database is locked)"));
        assertTrue(ADataController.isLockedError(e));
    }

    @Test
    void ignoresOtherErrors() {
        var e = new IllegalStateException("x", new SQLException("[SQLITE_CONSTRAINT] FOREIGN KEY constraint failed"));
        assertFalse(ADataController.isLockedError(e));
    }
}
