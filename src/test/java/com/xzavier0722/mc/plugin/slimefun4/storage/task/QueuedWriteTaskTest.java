package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueuedWriteTaskTest {
    private static RecordKey insertKey() {
        return new RecordKey(DataScope.BLOCK_RECORD);
    }

    private static RecordKey deleteKey() {
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, "world;1:2:3");
        return key;
    }

    @Test
    void placeBreakPlaceKeepsTheFinalInsertAfterTheDelete() {
        List<String> ran = new ArrayList<>();
        var task = new QueuedWriteTask();
        task.queue(insertKey(), () -> ran.add("insert-1"));
        task.queue(deleteKey(), () -> ran.add("delete"));
        task.queue(insertKey(), () -> ran.add("insert-2"));
        task.run();
        assertEquals(List.of("delete", "insert-2"), ran);
    }

    @Test
    void breakPlaceBreakEndsWithTheDelete() {
        List<String> ran = new ArrayList<>();
        var task = new QueuedWriteTask();
        task.queue(deleteKey(), () -> ran.add("delete-1"));
        task.queue(insertKey(), () -> ran.add("insert"));
        task.queue(deleteKey(), () -> ran.add("delete-2"));
        task.run();
        assertEquals(List.of("insert", "delete-2"), ran);
    }

    @Test
    void distinctKeysKeepSubmissionOrder() {
        List<String> ran = new ArrayList<>();
        var task = new QueuedWriteTask();
        task.queue(insertKey(), () -> ran.add("a"));
        task.queue(deleteKey(), () -> ran.add("b"));
        task.run();
        assertEquals(List.of("a", "b"), ran);
    }
}
