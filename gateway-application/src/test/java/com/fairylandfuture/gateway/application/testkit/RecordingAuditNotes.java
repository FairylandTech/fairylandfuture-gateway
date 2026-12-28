package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.port.AuditNotes;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 记录用例为操作日志补充的说明。接口层把同一个请求的说明合并后写入操作日志,这里按调用的顺序全部保留,
 * 包括后来回滚的修改留下的。
 */
public final class RecordingAuditNotes implements AuditNotes {

    private final List<String> notes = new CopyOnWriteArrayList<>();

    @Override
    public void note(String detail) {
        notes.add(detail);
    }

    public List<String> notes() {
        return List.copyOf(notes);
    }

    /**
     * 最近的一条说明。
     */
    public String last() {
        if (notes.isEmpty()) {
            throw new AssertionError("还没有记录过说明");
        }
        return notes.getLast();
    }

    /**
     * 丢掉准备数据时留下的说明。
     */
    public void clear() {
        notes.clear();
    }
}
