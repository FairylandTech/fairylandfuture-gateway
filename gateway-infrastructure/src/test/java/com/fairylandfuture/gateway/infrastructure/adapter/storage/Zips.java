package com.fairylandfuture.gateway.infrastructure.adapter.storage;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 在内存里生成测试用的 zip。用 commons-compress 写,文件名不受检查,还能放进符号链接和重复的路径。
 */
final class Zips {

    private Zips() {
    }

    /**
     * 参数依次是文件名、内容、文件名、内容……文件名以 / 结尾的是目录,内容为空。
     */
    static byte[] zip(String... namesAndContents) {
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            entries.add(file(namesAndContents[i], namesAndContents[i + 1]));
        }
        return zip(entries);
    }

    static byte[] zip(List<Entry> entries) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipArchiveOutputStream(bytes)) {
            for (Entry entry : entries) {
                out.putArchiveEntry(entry.entry);
                out.write(entry.content);
                out.closeArchiveEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    static Entry file(String name, String content) {
        return new Entry(new ZipArchiveEntry(name), content);
    }

    /**
     * 符号链接在 zip 里是一个带链接标志的文件,内容是它指向的路径。
     */
    static Entry symlink(String name, String target) {
        var link = new ZipArchiveEntry(name);
        link.setUnixMode(UnixStat.LINK_FLAG | 0777);
        return new Entry(link, target);
    }

    static final class Entry {

        private final ZipArchiveEntry entry;
        private final byte[] content;

        private Entry(ZipArchiveEntry entry, String content) {
            this.entry = entry;
            this.content = content.getBytes(StandardCharsets.UTF_8);
        }
    }
}
