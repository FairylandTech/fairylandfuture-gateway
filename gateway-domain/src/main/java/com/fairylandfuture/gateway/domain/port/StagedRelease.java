package com.fairylandfuture.gateway.domain.port;

/**
 * 已通过检查、等待发布的文件。用完必须关闭,没有发布的会被删除。
 */
public interface StagedRelease extends AutoCloseable {

    long getSize();

    int getFileCount();

    String getSha256();

    @Override
    void close();
}
