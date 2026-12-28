package com.fairylandfuture.gateway.domain.port;

import java.io.IOException;
import java.io.InputStream;

/**
 * 静态文件的存放位置。
 */
public interface ReleaseStorage {

    /**
     * 接收并检查上传的 zip。
     */
    StagedRelease stage(InputStream upload) throws IOException;

    /**
     * 放到正式位置,但还不对外生效。
     */
    void install(StagedRelease staged, long siteId, int number);

    boolean exists(long siteId, int number);

    /**
     * 让指定版本对外生效。切换是原子操作,访客不会看到中间状态。
     */
    void activate(long siteId, int number);

    /**
     * 让站点回到没有发布过的状态。
     */
    void deactivate(long siteId);

    void deleteRelease(long siteId, int number);

    void deleteSite(long siteId);
}
