package com.xzavier0722.mc.plugin.slimefun4.storage.task;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import java.util.LinkedHashMap;

public class QueuedWriteTask implements Runnable {
    /**
     * 按最后一次提交的顺序保存待写任务。同一个键再次提交时，旧任务被替换并移到队尾：
     * 原先只替换内容、保留旧位置，会让“放置、拆除、再放置”变成“再放置、拆除”，主记录被删掉。
     */
    private final LinkedHashMap<RecordKey, Runnable> tasks = new LinkedHashMap<>();

    private volatile boolean done = false;
    private volatile boolean aborted = false;

    @Override
    public final void run() {
        if (aborted) {
            return;
        }

        var task = next();
        while (!aborted && task != null) {
            try {
                task.run();
            } catch (Throwable e) {
                onError(e);
            }
            task = next();
        }

        try {
            onSuccess();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    protected void onSuccess() {}

    protected void onError(Throwable e) {}

    public synchronized boolean queue(RecordKey key, Runnable next) {
        if (done || aborted) {
            return false;
        }

        tasks.remove(key);
        tasks.put(key, next);
        return true;
    }

    public void abort() {
        aborted = true;
    }

    private synchronized Runnable next() {
        var it = tasks.entrySet().iterator();
        if (!it.hasNext()) {
            done = true;
            return null;
        }
        var next = it.next();
        it.remove();
        return next.getValue();
    }

    @Override
    public String toString() {
        return "QueuedWriteTask{" + "queue=" + tasks.keySet() + '}';
    }
}
