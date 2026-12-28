package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.domain.port.ReleaseStorage;
import com.fairylandfuture.gateway.domain.port.StagedRelease;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 代替站点目录。上传的内容原样保存,不解压也不检查:size 是字节数,fileCount 固定为 1,
 * sha256 是内容的校验值。zip 的格式和大小限制由 gateway-infrastructure 的 FileReleaseStorage 负责。
 */
public final class FakeReleaseStorage implements ReleaseStorage {

    private final Map<Long, Map<Integer, byte[]>> releases = new TreeMap<>();
    private final Map<Long, Integer> active = new TreeMap<>();
    private final List<Staged> staged = new ArrayList<>();
    /**
     * 不为 null 时,接收上传失败,例如 zip 无法解压。
     */
    public volatile IOException stageFailure;
    /**
     * 写不了版本目录。
     */
    public volatile boolean failInstall;
    /**
     * 切换不了对外生效的版本。
     */
    public volatile boolean failActivate;
    /**
     * 删除不了站点的目录。
     */
    public volatile boolean failDeleteSite;

    @Override
    public synchronized StagedRelease stage(InputStream upload) throws IOException {
        byte[] content = upload.readAllBytes();
        if (stageFailure != null) {
            throw stageFailure;
        }
        Staged release = new Staged(content);
        staged.add(release);
        return release;
    }

    @Override
    public synchronized void install(StagedRelease release, long siteId, int number) {
        if (failInstall) {
            throw new UncheckedIOException("写入版本 " + number + " 失败", new IOException("设备上没有空间"));
        }
        // 已有的内容只可能是上次没有完成的发布,直接替换
        releases.computeIfAbsent(siteId, id -> new TreeMap<>()).put(number, ((Staged) release).content);
    }

    @Override
    public synchronized boolean exists(long siteId, int number) {
        return releases.getOrDefault(siteId, Map.of()).containsKey(number);
    }

    @Override
    public synchronized void activate(long siteId, int number) {
        if (failActivate || !exists(siteId, number)) {
            throw new UncheckedIOException("切换站点 " + siteId + " 的版本失败",
                    new IOException(failActivate ? "没有权限" : "版本目录不存在:" + number));
        }
        active.put(siteId, number);
    }

    @Override
    public synchronized void deactivate(long siteId) {
        active.remove(siteId);
    }

    @Override
    public synchronized void deleteRelease(long siteId, int number) {
        releases.getOrDefault(siteId, new TreeMap<>()).remove(number);
    }

    @Override
    public synchronized void deleteSite(long siteId) {
        if (failDeleteSite) {
            throw new UncheckedIOException("删除站点 " + siteId + " 的目录失败", new IOException("没有权限"));
        }
        releases.remove(siteId);
        active.remove(siteId);
    }

    /**
     * 站点对外生效的版本,没有时为 null。
     */
    public synchronized Integer active(long siteId) {
        return active.get(siteId);
    }

    /**
     * 站点对外生效的内容。
     */
    public synchronized byte[] served(long siteId) {
        Integer number = active.get(siteId);
        if (number == null) {
            throw new AssertionError("站点 " + siteId + " 没有对外生效的版本");
        }
        return releases.get(siteId).get(number);
    }

    /**
     * 站点目录里有文件的版本,从小到大。
     */
    public synchronized List<Integer> installed(long siteId) {
        return List.copyOf(releases.getOrDefault(siteId, Map.of()).keySet());
    }

    /**
     * 绕过 manager 改掉对外生效的版本,模拟切换途中断电或从备份恢复。null 表示没有链接。
     */
    public synchronized void point(long siteId, Integer number) {
        if (number == null) {
            active.remove(siteId);
        } else {
            active.put(siteId, number);
        }
    }

    /**
     * 还没有关闭的上传。用完没有关闭的会留下临时文件。
     */
    public synchronized int openStaged() {
        return (int) staged.stream().filter(release -> !release.closed).count();
    }

    private static final class Staged implements StagedRelease {

        private final byte[] content;
        private final String sha256;
        private volatile boolean closed;

        private Staged(byte[] content) {
            this.content = content;
            this.sha256 = HexFormat.of().formatHex(Hashes.newSha256().digest(content));
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public int getFileCount() {
            return 1;
        }

        @Override
        public String getSha256() {
            return sha256;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
