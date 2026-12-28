/*
 * Copyright (c) 2022-present Charles7c Authors. All Rights Reserved.
 * <p>
 * Licensed under the GNU LESSER GENERAL PUBLIC LICENSE 3.0;
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.gnu.org/licenses/lgpl.html
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package top.continew.starter.core.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import cn.hutool.core.util.IdUtil;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 文件工具类测试
 *
 * <p>
 * 锁定上传文件名的时间戳/UUID 规则与路径穿越剥离行为，以及下载响应头的编码与写出契约。
 * </p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class FileUploadUtilsTest {

    /**
     * 目标文件名格式：原文件前缀 - 16 位毫秒时间戳 . 扩展名
     */
    private static final Pattern KEEP_ORIGINAL_NAME_PATTERN = Pattern
        .compile("^report-\\d{17}\\.txt$");

    /**
     * 目标文件名格式：32 位十六进制 UUID . 扩展名
     */
    private static final Pattern UUID_NAME_PATTERN = Pattern.compile("^[0-9a-f]{32}\\.txt$");

    /**
     * 无法从原文件名提取前缀时的目标文件名格式：UUID - 时间戳
     */
    private static final Pattern FALLBACK_NAME_PATTERN = Pattern
        .compile("^[0-9a-f]{32}-\\d{17}(\\.[^.]+)?$");

    private static final String FIXED_UUID = "0123456789abcdef0123456789abcdef";

    @Test
    @DisplayName("上传保留原文件名时以 前缀-时间戳 命名")
    void shouldKeepOriginalFilenameWithTimestamp(@TempDir Path tempDir) {
        MockMultipartFile multipartFile = new MockMultipartFile("file", "report.txt",
            MediaType.TEXT_PLAIN_VALUE, "upload".getBytes(StandardCharsets.UTF_8));
        File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), true);
        assertThat(dest).isNotNull();
        assertThat(dest.getName()).matches(KEEP_ORIGINAL_NAME_PATTERN);
        assertThat(dest).hasBinaryContent("upload".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("上传不保留原文件名时以 UUID 命名")
    void shouldUseUuidFilenameWithoutKeepOriginal(@TempDir Path tempDir) {
        MockMultipartFile multipartFile = new MockMultipartFile("file", "report.txt",
            MediaType.TEXT_PLAIN_VALUE, "upload".getBytes(StandardCharsets.UTF_8));
        File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), false);
        assertThat(dest).isNotNull();
        assertThat(dest.getName()).matches(UUID_NAME_PATTERN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"../../evil.txt", "..\\..\\evil.txt"})
    @DisplayName("上传剥离原文件名中的目录成分，路径穿越字符不落盘（锁定当前行为）")
    void shouldStripPathComponentsOnUpload(String originalFilename, @TempDir Path tempDir) {
        MockMultipartFile multipartFile = new MockMultipartFile("file", originalFilename,
            MediaType.TEXT_PLAIN_VALUE, "upload".getBytes(StandardCharsets.UTF_8));
        File uuidDest = FileUploadUtils.upload(multipartFile, tempDir.toString(), false);
        assertThat(uuidDest).isNotNull().hasParent(tempDir.toFile());
        assertThat(uuidDest.getName()).matches(UUID_NAME_PATTERN);

        File keepDest = FileUploadUtils.upload(multipartFile, tempDir.toString(), true);
        assertThat(keepDest).isNotNull().hasParent(tempDir.toFile());
        assertThat(keepDest.getName()).matches("^evil-\\d{17}\\.txt$");
    }

    @Test
    @DisplayName("目标目录路径被同名文件占用时上传返回 null 且不残留文件")
    void shouldReturnNullWhenUploadFails(@TempDir Path tempDir) throws IOException {
        File blockingFile = tempDir.resolve("blocked.txt").toFile();
        assertThat(blockingFile.createNewFile()).isTrue();
        MockMultipartFile multipartFile = new MockMultipartFile("file", "report.txt",
            MediaType.TEXT_PLAIN_VALUE, "upload".getBytes(StandardCharsets.UTF_8));
        // 目标目录路径已存在同名文件，创建目录失败，上传在写入临时文件前即终止
        File dest = FileUploadUtils.upload(multipartFile, blockingFile.getPath(), true);
        assertThat(dest).isNull();
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertThat(entries).containsExactly(blockingFile.toPath());
        }
    }

    @Test
    @DisplayName("无扩展名文件名上传不产生尾部点，空白或 null 原文件名回退为 UUID")
    void shouldHandleNoExtensionAndBlankFilenamesOnUpload(@TempDir Path tempDir) {
        MockMultipartFile noExt = new MockMultipartFile("file", "README",
            MediaType.TEXT_PLAIN_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        File noExtDest = FileUploadUtils.upload(noExt, tempDir.toString(), true);
        assertThat(noExtDest).isNotNull();
        assertThat(noExtDest.getName()).matches("^README-\\d{17}$");

        File noExtUuidDest = FileUploadUtils.upload(noExt, tempDir.toString(), false);
        assertThat(noExtUuidDest).isNotNull();
        assertThat(noExtUuidDest.getName()).matches("^[0-9a-f]{32}$");

        MockMultipartFile blankName = new MockMultipartFile("file", "",
            MediaType.APPLICATION_OCTET_STREAM_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        File blankDest = FileUploadUtils.upload(blankName, tempDir.toString(), false);
        assertThat(blankDest).isNotNull();
        assertThat(blankDest.getName()).matches("^[0-9a-f]{32}$");

        MockMultipartFile nullName = new MockMultipartFile("file", null,
            MediaType.APPLICATION_OCTET_STREAM_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        File nullDest = FileUploadUtils.upload(nullName, tempDir.toString(), true);
        assertThat(nullDest).isNotNull();
        assertThat(nullDest.getName()).matches(FALLBACK_NAME_PATTERN);

        MockMultipartFile spacedName = new MockMultipartFile("file", "  report.txt  ",
            MediaType.TEXT_PLAIN_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        File spacedDest = FileUploadUtils.upload(spacedName, tempDir.toString(), true);
        assertThat(spacedDest).isNotNull();
        assertThat(spacedDest.getName()).matches(KEEP_ORIGINAL_NAME_PATTERN);
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "..", "...", "....", ".env", "   ", "  .  ", "../../.."})
    @DisplayName("仅点或空白前缀的原文件名不产生隐藏文件名")
    void shouldFallbackToUuidWhenPrefixIsDotsOrBlank(String originalFilename,
        @TempDir Path tempDir) {
        MockMultipartFile multipartFile = new MockMultipartFile("file", originalFilename,
            MediaType.TEXT_PLAIN_VALUE, "hello".getBytes(StandardCharsets.UTF_8));
        File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), true);
        assertThat(dest).isNotNull().hasParent(tempDir.toFile());
        assertThat(dest.getName()).doesNotStartWith(".").matches(FALLBACK_NAME_PATTERN);
    }

    @Test
    @DisplayName("上传参数为空或路径为空白时抛出 IllegalArgumentException")
    void shouldRejectNullOrBlankUploadArguments(@TempDir Path tempDir) {
        MockMultipartFile multipartFile = new MockMultipartFile("file", "report.txt",
            MediaType.TEXT_PLAIN_VALUE, "upload".getBytes(StandardCharsets.UTF_8));
        String tempPath = tempDir.toString();
        assertThatThrownBy(() -> FileUploadUtils.upload(null, tempPath, false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileUploadUtils.upload(multipartFile, null, false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileUploadUtils.upload(multipartFile, " ", false))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("目标路径在写入前被替换为目录外符号链接时不被写穿")
    void shouldNotWriteThroughSymlinkedDestination(@TempDir Path tempDir,
        @TempDir Path outsideDir) throws IOException {
        assumeSymbolicLinksSupported(tempDir);
        Path outsideFile = Files.writeString(outsideDir.resolve("target.txt"), "outside");
        Path destPath = tempDir.resolve(FIXED_UUID + ".txt");
        byte[] content = "uploaded".getBytes(StandardCharsets.UTF_8);
        MultipartFile multipartFile = mock(MultipartFile.class);
        when(multipartFile.getOriginalFilename()).thenReturn("report.txt");
        when(multipartFile.getInputStream()).thenAnswer(invocation -> {
            Files.createSymbolicLink(destPath, outsideFile);
            return new ByteArrayInputStream(content);
        });
        try (MockedStatic<IdUtil> idUtil = mockStatic(IdUtil.class)) {
            idUtil.when(IdUtil::fastSimpleUUID).thenReturn(FIXED_UUID);
            File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), false);
            assertThat(dest).isNotNull().hasName(FIXED_UUID + ".txt");
        }
        assertThat(Files.isSymbolicLink(destPath)).isFalse();
        assertThat(Files.readAllBytes(destPath)).isEqualTo(content);
        assertThat(Files.readString(outsideFile)).isEqualTo("outside");
    }

    @Test
    @DisplayName("目标文件已是目录外符号链接时拒绝上传且不修改链接目标")
    void shouldRejectPreExistingSymlinkDestination(@TempDir Path tempDir,
        @TempDir Path outsideDir) throws IOException {
        assumeSymbolicLinksSupported(tempDir);
        Path outsideFile = Files.writeString(outsideDir.resolve("target.txt"), "outside");
        Path destPath = tempDir.resolve(FIXED_UUID + ".txt");
        Files.createSymbolicLink(destPath, outsideFile);
        MultipartFile multipartFile = mock(MultipartFile.class);
        when(multipartFile.getOriginalFilename()).thenReturn("report.txt");
        when(multipartFile.getInputStream())
            .thenReturn(new ByteArrayInputStream("uploaded".getBytes(StandardCharsets.UTF_8)));
        try (MockedStatic<IdUtil> idUtil = mockStatic(IdUtil.class)) {
            idUtil.when(IdUtil::fastSimpleUUID).thenReturn(FIXED_UUID);
            File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), false);
            assertThat(dest).isNull();
        }
        assertThat(Files.isSymbolicLink(destPath)).isTrue();
        assertThat(Files.readString(outsideFile)).isEqualTo("outside");
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertThat(entries).noneMatch(path -> path.getFileName().toString().endsWith(".tmp"));
        }
    }

    private static void assumeSymbolicLinksSupported(Path tempDir) {
        Path probeTarget = tempDir.resolve("symlink-probe-target");
        Path probeLink = tempDir.resolve("symlink-probe-link");
        boolean supported;
        try {
            Files.writeString(probeTarget, "probe");
            Files.createSymbolicLink(probeLink, probeTarget);
            supported = true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            supported = false;
        } finally {
            try {
                Files.deleteIfExists(probeLink);
                Files.deleteIfExists(probeTarget);
            } catch (IOException e) {
                // 探测文件清理失败不影响用例结果
            }
        }
        Assumptions.assumeTrue(supported, "当前环境不支持或无权限创建符号链接，跳过相关用例");
    }

    @Test
    @DisplayName("读取源流失败时清理目标目录内的临时文件")
    void shouldCleanUpTempFileWhenReadFails(@TempDir Path tempDir) throws IOException {
        MultipartFile multipartFile = mock(MultipartFile.class);
        when(multipartFile.getOriginalFilename()).thenReturn("report.txt");
        when(multipartFile.getInputStream()).thenReturn(new InputStream() {

            @Override
            public int read() throws IOException {
                throw new IOException("read failed");
            }
        });
        try (MockedStatic<IdUtil> idUtil = mockStatic(IdUtil.class)) {
            idUtil.when(IdUtil::fastSimpleUUID).thenReturn(FIXED_UUID);
            File dest = FileUploadUtils.upload(multipartFile, tempDir.toString(), false);
            assertThat(dest).isNull();
        }
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    @DisplayName("按文件下载设置 Content-Length 与响应头并写出内容")
    void shouldDownloadFile(@TempDir Path tempDir) throws IOException {
        File file = tempDir.resolve("report.txt").toFile();
        byte[] content = "download-content".getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), content);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FileUploadUtils.download(response, file);
        assertThat(response.getCharacterEncoding()).isEqualTo(StandardCharsets.UTF_8.name());
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        assertThat(response.getContentLengthLong()).isEqualTo(content.length);
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=report.txt");
        assertThat(response.getContentAsByteArray()).isEqualTo(content);
    }

    @Test
    @DisplayName("按流下载对中文文件名做 URL 编码")
    void shouldEncodeChineseFilenameOnDownload() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        InputStream inputStream = new ByteArrayInputStream("数据".getBytes(StandardCharsets.UTF_8));
        FileUploadUtils.download(response, inputStream, "报表.txt");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=%E6%8A%A5%E8%A1%A8.txt");
        assertThat(response.getContentAsByteArray())
            .isEqualTo("数据".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("按流下载不设置 Content-Length，null 文件名按空值处理并关闭输入流")
    void shouldDownloadStreamWithoutContentLengthAndCloseStream() throws IOException {
        byte[] content = "stream-content".getBytes(StandardCharsets.UTF_8);
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream inputStream = new ByteArrayInputStream(content) {

            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        FileUploadUtils.download(response, inputStream, null);
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=");
        assertThat(response.getHeader(HttpHeaders.CONTENT_LENGTH)).isNull();
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        assertThat(response.getContentAsByteArray()).isEqualTo(content);
        assertThat(closed).isTrue();
    }

    @Test
    @DisplayName("按流下载时 response 为 null 仍关闭输入流")
    void shouldCloseInputStreamWhenDownloadResponseIsNull() {
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream inputStream = new ByteArrayInputStream(new byte[0]) {

            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        assertThatThrownBy(() -> FileUploadUtils.download(null, inputStream, "report.txt"))
            .isInstanceOf(NullPointerException.class);
        assertThat(closed).isTrue();
    }

    @Test
    @DisplayName("文件不存在时按文件下载抛出 IOException 且不污染响应头")
    void shouldThrowWhenDownloadMissingFile(@TempDir Path tempDir) {
        File missing = tempDir.resolve("missing.txt").toFile();
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> FileUploadUtils.download(response, missing))
            .isInstanceOf(IOException.class);
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
        assertThat(response.getHeader(HttpHeaders.CONTENT_LENGTH)).isNull();
        assertThat(response.getContentType()).isNull();
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    @DisplayName("下载参数为空时抛出 NullPointerException")
    void shouldRejectNullDownloadArguments(@TempDir Path tempDir) throws IOException {
        File file = Files.writeString(tempDir.resolve("report.txt"), "content").toFile();
        MockHttpServletResponse response = new MockHttpServletResponse();
        InputStream inputStream = new ByteArrayInputStream(new byte[0]);
        assertThatThrownBy(() -> FileUploadUtils.download(null, file))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> FileUploadUtils.download(response, (File) null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> FileUploadUtils.download(null, inputStream, "report.txt"))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> FileUploadUtils.download(response, (InputStream) null,
            "report.txt")).isInstanceOf(NullPointerException.class);
    }
}
