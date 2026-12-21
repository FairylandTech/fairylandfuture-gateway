package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.FakeKong.Mode;
import com.fairylandfuture.gateway.IntegrationTest;
import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import com.fairylandfuture.gateway.domain.repository.ReleaseRepository;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.util.FileSystemUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ReleaseTest extends IntegrationTest {

    private static final String STATIC_SITE = """
            {"name":"官网","domains":["www.example.com"],
             "rules":[{"path":"/","type":"STATIC","spaFallback":true}]}""";

    @Autowired
    ReleaseServiceApplication service;
    @Autowired
    ReleaseRepository releases;

    private static byte[] zip(String... namesAndContents) throws IOException {
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            entries.add(new Entry(new ZipArchiveEntry(namesAndContents[i]), namesAndContents[i + 1]));
        }
        return zip(entries);
    }

    private static byte[] zip(List<Entry> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipArchiveOutputStream(bytes)) {
            for (Entry entry : entries) {
                out.putArchiveEntry(entry.entry);
                out.write(entry.content.getBytes(StandardCharsets.UTF_8));
                out.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }

    // ---------- 发布和切换 ----------

    private static Path siteDir() {
        return sitesDir().resolve("1");
    }

    private static Path current() {
        return siteDir().resolve("current");
    }

    private static String served(String file) throws IOException {
        return Files.readString(current().resolve(file));
    }

    private static List<String> releaseDirs() throws IOException {
        try (var files = Files.list(siteDir().resolve("releases"))) {
            return files.map(path -> path.getFileName().toString()).toList();
        }
    }

    private static String permissions(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }

    @BeforeEach
    void createStaticSite() throws IOException {
        FileSystemUtils.deleteRecursively(siteDir());
        assertThat(call(HttpMethod.POST, "/api/v1/sites", STATIC_SITE)).hasStatus(201).bodyJson()
                .isLenientlyEqualTo("""
                        {"data":{"id":1,"rules":[{"path":"/","type":"STATIC","spaFallback":true}],
                         "currentRelease":null}}""");
        assertThat(kong.config).contains("url: http://static:8080/spa/1/");
    }

    @AfterEach
    void leavesNoTemporaryFiles() throws IOException {
        try (var files = Files.list(sitesDir().resolve(".tmp"))) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void publishesZip() throws IOException {
        assertThat(upload(zip("index.html", "v1", "assets/app.js", "js"))).hasStatus(201).bodyJson()
                .isLenientlyEqualTo("""
                        {"data":{"number":1,"size":4,"fileCount":2,"current":true}}""");

        assertThat(served("index.html")).isEqualTo("v1");
        assertThat(served("assets/app.js")).isEqualTo("js");
        assertThat(Files.readSymbolicLink(current())).as("相对路径,在 static 容器里也有效").isEqualTo(Path.of("releases/1"));
        assertThat(permissions(siteDir().resolve("releases/1/assets"))).isEqualTo("rwxr-xr-x");
        assertThat(permissions(siteDir().resolve("releases/1/assets/app.js"))).isEqualTo("rw-r--r--");
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1", null)).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"currentRelease\":1}}");
    }

    @Test
    void publishingDoesNotTouchKong() throws IOException {
        kong.mode = Mode.ERROR;
        assertThat(upload(zip("index.html", "v1"))).hasStatus(201);
    }

    @Test
    void rollsBackAndForward() throws IOException {
        upload(zip("index.html", "v1"));
        upload(zip("index.html", "v2"));
        assertThat(served("index.html")).isEqualTo("v2");

        assertThat(activate(1)).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"data\":{\"number\":1,\"current\":true}}");
        assertThat(served("index.html")).isEqualTo("v1");
        assertThat(call(HttpMethod.GET, "/api/v1/sites/1/releases", null)).bodyJson().isLenientlyEqualTo("""
                {"data":[{"number":2,"current":false},{"number":1,"current":true}]}""");

        assertThat(activate(2)).hasStatusOk();
        assertThat(served("index.html")).isEqualTo("v2");
        assertThat(activate(9)).hasStatus(404);
        assertThat(served("index.html")).isEqualTo("v2");
    }

    // ---------- 不合格的 zip ----------

    @Test
    void keepsLatestReleases() throws IOException {
        for (int i = 1; i <= 5; i++) {
            upload(zip("index.html", "v" + i));
        }
        assertThat(releases.findAll(1)).extracting(ReleaseDomain::getNumber).containsExactly(5, 4, 3);
        assertThat(releaseDirs()).containsExactlyInAnyOrder("3", "4", "5");

        activate(3);
        upload(zip("index.html", "v6"));
        assertThat(served("index.html")).isEqualTo("v6");
        assertThat(releases.findAll(1)).extracting(ReleaseDomain::getNumber).containsExactly(6, 5, 4);
    }

    @Test
    void concurrentUploadsGetDifferentNumbers() throws Exception {
        List<Callable<Integer>> tasks = IntStream.range(0, 6)
                .<Callable<Integer>>mapToObj(i -> () -> upload(zip("index.html", "x" + i)).getResponse().getStatus()).toList();
        try (var pool = Executors.newFixedThreadPool(6)) {
            assertThat(pool.invokeAll(tasks).stream().map(Future::resultNow)).containsOnly(201);
        }
        assertThat(releases.findAll(1)).extracting(ReleaseDomain::getNumber).containsExactly(6, 5, 4);
        assertThat(Files.readSymbolicLink(current())).isEqualTo(Path.of("releases/6"));
        assertThat(releaseDirs()).containsExactlyInAnyOrder("4", "5", "6");
    }

    @Test
    void uploadingTheCurrentReleaseAgainChangesNothing() throws IOException {
        byte[] first = zip("index.html", "v1");
        assertThat(upload(first)).hasStatus(201);
        assertThat(upload(first)).hasStatus(200).bodyJson()
                .isLenientlyEqualTo("{\"code\":200,\"data\":{\"number\":1,\"current\":true}}");
        assertThat(releaseDirs()).containsExactly("1");

        upload(zip("index.html", "v2"));
        assertThat(upload(first)).as("与以前的版本相同时仍然新建").hasStatus(201).bodyJson()
                .isLenientlyEqualTo("{\"data\":{\"number\":3,\"current\":true}}");
        assertThat(served("index.html")).isEqualTo("v1");
    }

    /**
     * 网络超时后重试,可能同时有几个相同的上传。
     */
    @Test
    void concurrentIdenticalUploadsCreateOneRelease() throws Exception {
        byte[] zip = zip("index.html", "x");
        List<Callable<Integer>> tasks = IntStream.range(0, 6)
                .<Callable<Integer>>mapToObj(i -> () -> upload(zip).getResponse().getStatus()).toList();
        try (var pool = Executors.newFixedThreadPool(6)) {
            assertThat(pool.invokeAll(tasks).stream().map(Future::resultNow).sorted())
                    .containsExactly(200, 200, 200, 200, 200, 201);
        }
        assertThat(releaseDirs()).containsExactly("1");
    }

    @Test
    void uploadingAgainRepairsMissingFiles() throws IOException {
        byte[] zip = zip("index.html", "v1");
        upload(zip);
        FileSystemUtils.deleteRecursively(siteDir().resolve("releases/1"));
        assertThat(upload(zip)).hasStatus(201);
        assertThat(served("index.html")).isEqualTo("v1");
    }

    @Test
    void failedUploadKeepsCurrentRelease() throws IOException {
        upload(zip("index.html", "v1"));
        byte[] next = zip("index.html", "v2", "a.txt", "x".repeat(5000));
        for (byte[] bad : List.of(java.util.Arrays.copyOf(next, next.length - 30), zip("index.html", "v2", "../a", "x"),
                zip("readme.txt", "v2"), zip("index.html", "v2", "big.txt", "0".repeat(3_000_000)))) {
            assertThat(upload(bad)).hasStatus(422);
            assertThat(served("index.html")).isEqualTo("v1");
        }
        assertThat(releases.findAll(1)).extracting(ReleaseDomain::getNumber).containsExactly(1);
        assertThat(upload(next)).hasStatus(201);
    }

    @Test
    void deletingSiteDeletesFiles() throws IOException {
        upload(zip("index.html", "v1"));
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(204);
        assertThat(siteDir()).doesNotExist();
    }

    @Test
    void keepsFilesWhenDeletingSiteFails() throws IOException {
        upload(zip("index.html", "v1"));
        kong.mode = Mode.ERROR;
        assertThat(call(HttpMethod.DELETE, "/api/v1/sites/1", null)).hasStatus(503);
        assertThat(served("index.html")).isEqualTo("v1");
    }

    @Test
    void restoresLinkFromDatabaseOnStartup() throws IOException {
        upload(zip("index.html", "v1"));
        upload(zip("index.html", "v2"));
        Files.delete(current());
        Files.createSymbolicLink(current(), Path.of("releases/1"));
        service.restoreAll();
        assertThat(served("index.html")).isEqualTo("v2");
    }

    @Test
    void replacesLeftoverOfUnfinishedRelease() throws IOException {
        Files.createDirectories(siteDir().resolve("releases/1"));
        Files.writeString(siteDir().resolve("releases/1/old.txt"), "old");
        upload(zip("index.html", "v1"));
        assertThat(current().resolve("old.txt")).doesNotExist();
    }

    @Test
    void needsStaticRule() throws IOException {
        createUpstream("a", "a:80");
        createSite("api.example.com", "/", "a");
        assertThat(upload(2, zip("index.html", "x"))).hasStatus(409).bodyText().contains("STATIC");
        assertThat(upload(99, zip("index.html", "x"))).hasStatus(404);
    }

    @ParameterizedTest
    @ValueSource(strings = {"../evil.txt", "a/../../evil.txt", "/etc/evil.txt", "a//b.txt", "./a.txt", "a/./b.txt",
            "a\\..\\..\\evil.txt", "a/b\\c.txt", "a\nb.txt"})
    void rejectsUnsafePath(String name) throws IOException {
        assertThat(upload(zip("index.html", "x", name, "evil"))).hasStatus(422).bodyText().contains("不允许的路径");
        assertNothingPublished();
    }

    // ---------- 规则校验 ----------

    @Test
    void rejectsTooLongFileName() throws IOException {
        assertThat(upload(zip("index.html", "x", "a".repeat(256), "x"))).hasStatus(422);
        assertThat(upload(zip("index.html", "x", "a/".repeat(3000) + "a", "x"))).hasStatus(422);
    }

    @Test
    void rejectsSymlink() throws IOException {
        var link = new ZipArchiveEntry("link");
        link.setUnixMode(UnixStat.LINK_FLAG | 0777);
        var entries = new ArrayList<>(List.of(new Entry(new ZipArchiveEntry("index.html"), "x"),
                new Entry(link, "/etc/passwd")));
        assertThat(upload(zip(entries))).hasStatus(422).bodyText().contains("符号链接");
        assertNothingPublished();
    }

    // ---------- 工具方法 ----------

    @Test
    void rejectsDuplicatePath() throws IOException {
        assertThat(upload(zip("index.html", "a", "x", "1", "x", "2"))).hasStatus(422).bodyText().contains("重复");
        assertThat(upload(zip("index.html", "a", "x", "1", "x/y", "2"))).hasStatus(422).bodyText().contains("重复");
    }

    @Test
    void explainsWrongRootDirectory() throws IOException {
        assertThat(upload(zip("dist/index.html", "x"))).hasStatus(422).bodyText().contains("dist/index.html");
        assertThat(upload(zip("readme.txt", "x"))).hasStatus(422).bodyText().contains("没有 index.html");
    }

    @Test
    void enforcesLimits() throws IOException {
        byte[] random = new byte[1_100_000];
        new Random(1).nextBytes(random);
        assertThat(upload(random)).hasStatus(413).bodyJson().isLenientlyEqualTo("""
                {"errorCode":"PACKAGE_TOO_LARGE","details":{"maxUploadBytes":1048576}}""");

        // 高压缩比:zip 很小,解压后超过 2 MB
        byte[] bomb = zip("index.html", "x", "big.txt", "0".repeat(3_000_000));
        assertThat(bomb.length).isLessThan(10_000);
        assertThat(upload(bomb)).hasStatus(422).bodyText()
                .contains("2 MB", "\"errorCode\":\"PACKAGE_TOO_LARGE\"", "\"maxExtractedBytes\":2097152");

        String[] many = new String[22];
        for (int i = 0; i < 11; i++) {
            many[i * 2] = i == 0 ? "index.html" : i + ".txt";
            many[i * 2 + 1] = "x";
        }
        assertThat(upload(zip(many))).hasStatus(422).bodyText().contains("\"maxFiles\":10");

        String[] directories = new String[24];
        for (int i = 0; i < 12; i++) {
            directories[i * 2] = i == 0 ? "index.html" : i + "/";
            directories[i * 2 + 1] = "";
        }
        assertThat(upload(zip(directories))).hasStatus(422).bodyText().contains("目录数量");
        assertNothingPublished();
    }

    @Test
    void rejectsBrokenUpload() throws IOException {
        assertThat(upload(new byte[0])).hasStatus(422);
        assertThat(upload("not a zip".getBytes(StandardCharsets.UTF_8))).hasStatus(422);
        byte[] zip = zip("index.html", "x".repeat(1000));
        assertThat(upload(java.util.Arrays.copyOf(zip, zip.length / 2))).hasStatus(422);
        assertThat(call(HttpMethod.POST, "/api/v1/sites/1/releases", "{}")).hasStatus(415);
    }

    @Test
    void ignoresMacMetadata() throws IOException {
        assertThat(upload(zip("index.html", "x", "__MACOSX/._index.html", "m", ".DS_Store", "m", "a/.DS_Store", "m")))
                .hasStatus(201).bodyJson().isLenientlyEqualTo("{\"data\":{\"fileCount\":1}}");
        assertThat(current().resolve("__MACOSX")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"path\":\"/\",\"type\":\"STATIC\",\"upstream\":\"a\"}",
            "{\"path\":\"/\",\"type\":\"STATIC\",\"websocket\":true}",
            "{\"path\":\"/\",\"type\":\"PROXY\"}",
            "{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"a\",\"stripPrefix\":true}",
            "{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"a\",\"spaFallback\":true}"})
    void rejectsFieldsOfTheOtherType(String rule) {
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.POST, "/api/v1/sites", """
                {"name":"x","domains":["x.example.com"],"rules":[%s]}""".formatted(rule))).hasStatus(422);
    }

    @Test
    void combinesStaticAndProxyRules() {
        createUpstream("a", "a:80");
        assertThat(call(HttpMethod.PUT, "/api/v1/sites/1", """
                {"name":"官网","domains":["www.example.com"],"rules":[
                  {"path":"/","type":"STATIC"},{"path":"/api/","type":"PROXY","upstream":"a"}]}"""))
                .hasStatusOk().bodyJson().isLenientlyEqualTo("""
                        {"data":{"rules":[{"path":"/","type":"STATIC","spaFallback":false},
                                  {"path":"/api/","type":"PROXY","upstream":"a","websocket":false}]}}""");
        assertThat(kong.config).contains("url: http://static:8080/plain/1/", "host: up-1");
    }

    private MvcTestResult upload(byte[] zip) {
        return upload(1, zip);
    }

    private MvcTestResult upload(long siteId, byte[] zip) {
        return mvc.post().uri("/api/v1/sites/" + siteId + "/releases").header("Authorization", "Bearer " + KEY)
                .contentType("application/zip").content(zip).exchange();
    }

    private MvcTestResult activate(int number) {
        return call(HttpMethod.POST, "/api/v1/sites/1/releases/" + number + "/activate", null);
    }

    private void assertNothingPublished() {
        assertThat(count("releases")).isZero();
        assertThat(current()).doesNotExist();
        assertThat(configDir.getParent().resolve("evil.txt")).doesNotExist();
    }

    private static class Entry {
        final ZipArchiveEntry entry;
        final String content;

        Entry(ZipArchiveEntry entry, String content) {
            this.entry = entry;
            this.content = content;
        }
    }
}
