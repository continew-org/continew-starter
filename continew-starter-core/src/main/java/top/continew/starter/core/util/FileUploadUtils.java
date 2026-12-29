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

import cn.hutool.core.date.DatePattern;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.io.file.FileNameUtil;
import cn.hutool.core.text.CharSequenceUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.URLUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;
import top.continew.starter.core.constant.StringConstants;

import jakarta.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;

/**
 * 文件工具类
 *
 * @author Zheng Jie（<a href="https://gitee.com/elunez/eladmin">ELADMIN</a>）
 * @author Charles7c
 * @since 1.0.0
 */
public class FileUploadUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(FileUploadUtils.class);

    /**
     * 禁止实例化（工具类）
     */
    private FileUploadUtils() {
    }

    /**
     * 上传
     *
     * @param multipartFile          源文件对象
     * @param filePath               文件路径
     * @param isKeepOriginalFilename 是否保留原文件名
     * @return 目标文件对象；写入失败时返回 null
     * @throws IllegalArgumentException 源文件为空或文件路径为空白
     */
    public static File upload(MultipartFile multipartFile, String filePath,
        boolean isKeepOriginalFilename) {
        if (multipartFile == null) {
            throw new IllegalArgumentException("multipartFile must not be null");
        }
        if (CharSequenceUtil.isBlank(filePath)) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        // 先剥离原始文件名中的任何目录成分（/、\），避免 ../../ 等路径穿越字符进入落盘文件名
        String originalFilename = multipartFile.getOriginalFilename();
        String baseFilename = CharSequenceUtil.isBlank(originalFilename)
            ? StringConstants.EMPTY
            : FileNameUtil.getName(originalFilename.trim());
        String extensionName = CharSequenceUtil
            .nullToEmpty(FileNameUtil.extName(baseFilename))
            .trim();
        String suffix = CharSequenceUtil.isNotBlank(extensionName)
            ? StringConstants.DOT + extensionName
            : StringConstants.EMPTY;
        String fileName;
        if (isKeepOriginalFilename) {
            String prefix = resolveFilenamePrefix(baseFilename);
            String timestamp = DateUtil.format(LocalDateTime.now(ZoneId.systemDefault()),
                DatePattern.PURE_DATETIME_MS_PATTERN);
            fileName = "%s-%s%s".formatted(prefix, timestamp, suffix);
        } else {
            fileName = IdUtil.fastSimpleUUID() + suffix;
        }
        try {
            // 规范化目标目录与目标文件后，校验目标文件严格位于目标目录内，阻断路径穿越
            Path basePath = new File(filePath).getCanonicalFile().toPath();
            Path destPath = new File(basePath.toFile(), fileName).getCanonicalFile().toPath();
            if (!destPath.startsWith(basePath) || destPath.equals(basePath)) {
                throw new IOException("非法文件名: " + originalFilename);
            }
            Files.createDirectories(basePath);
            writeFile(multipartFile, basePath, destPath);
            return destPath.toFile();
        } catch (Exception e) {
            LOGGER.error(e.getMessage(), e);
        }
        return null;
    }

    /**
     * 经目标目录内的临时文件原子替换写入上传文件
     *
     * @param multipartFile 上传文件
     * @param basePath      目标目录
     * @param destPath      目标文件路径
     * @throws IOException   创建临时文件、复制内容或替换目标失败
     */
    private static void writeFile(MultipartFile multipartFile, Path basePath,
        Path destPath) throws IOException {
        // 写入目标目录内的临时文件后再原子替换，避免跟随已存在的目标符号链接写穿目录外；
        // 临时文件（.upload-*.tmp）在替换或清理前于目标目录内短暂可见
        Path tempPath = Files.createTempFile(basePath, ".upload-", ".tmp");
        try {
            copyToTempFile(multipartFile, tempPath);
            moveReplacing(tempPath, destPath);
            tempPath = null;
        } finally {
            if (tempPath != null) {
                deleteTempFileQuietly(tempPath);
            }
        }
    }

    /**
     * 将上传文件内容复制到临时文件
     *
     * @param multipartFile 上传文件
     * @param tempPath      临时文件路径
     * @throws IOException   读取上传内容或写入临时文件失败
     */
    private static void copyToTempFile(MultipartFile multipartFile,
        Path tempPath) throws IOException {
        try (InputStream inputStream = multipartFile.getInputStream()) {
            Files.copy(inputStream, tempPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 删除临时文件，失败时仅记录警告日志
     *
     * @param tempPath 临时文件路径
     */
    private static void deleteTempFileQuietly(Path tempPath) {
        try {
            Files.deleteIfExists(tempPath);
        } catch (IOException e) {
            LOGGER.warn("删除上传临时文件失败: {}", tempPath, e);
        }
    }

    /**
     * 提取并清理文件名前缀，无有效前缀时生成随机 UUID
     *
     * @param filename 原始文件名
     * @return 文件名前缀
     */
    private static String resolveFilenamePrefix(String filename) {
        String prefix = CharSequenceUtil.isBlank(filename)
            ? StringConstants.EMPTY
            : CharSequenceUtil.nullToEmpty(FileNameUtil.getPrefix(filename)).trim();
        prefix = trimDots(prefix).trim();
        return CharSequenceUtil.isBlank(prefix) ? IdUtil.fastSimpleUUID() : prefix;
    }

    /**
     * 去除字符串首尾的点号
     *
     * @param value 原始字符串
     * @return 去除首尾点号后的字符串
     */
    private static String trimDots(String value) {
        int start = 0;
        int end = value.length();
        char dot = StringConstants.DOT.charAt(0);
        while (start < end && value.charAt(start) == dot) {
            start++;
        }
        while (end > start && value.charAt(end - 1) == dot) {
            end--;
        }
        return value.substring(start, end);
    }

    /**
     * 移动文件并替换目标，不支持原子移动时退化为普通替换移动
     *
     * @param source 源文件
     * @param target 目标文件
     * @throws IOException 移动失败
     */
    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 下载文件
     *
     * <p>
     * 写出响应前将 {@code Content-Length} 设置为文件长度；文件无法打开时抛出异常且不修改响应头。
     * </p>
     *
     * @param response 响应对象
     * @param file     文件
     * @throws IOException              文件无法读取或写出失败
     * @throws NullPointerException     {@code response} 或 {@code file} 为 null
     */
    public static void download(HttpServletResponse response, File file) throws IOException {
        Objects.requireNonNull(response, "response must not be null");
        Objects.requireNonNull(file, "file must not be null");
        try (InputStream inputStream = new FileInputStream(file)) {
            response.setContentLengthLong(file.length());
            download(response, inputStream, file.getName());
        }
    }

    /**
     * 下载数据流
     *
     * <p>
     * 流长度未知，不设置 {@code Content-Length}；方法结束（含异常）时关闭 {@code inputStream}，
     * {@code fileName} 为 null 时按空文件名处理。
     * </p>
     *
     * @param response    响应对象
     * @param inputStream 文件流
     * @param fileName    文件名
     * @throws IOException          写出失败
     * @throws NullPointerException {@code response} 或 {@code inputStream} 为 null
     * @since 2.5.0
     */
    public static void download(HttpServletResponse response,
        InputStream inputStream,
        String fileName) throws IOException {
        Objects.requireNonNull(inputStream, "inputStream must not be null");
        try (inputStream) {
            Objects.requireNonNull(response, "response must not be null");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=" + URLUtil.encode(CharSequenceUtil.nullToEmpty(fileName)));
            try (var outputStream = response.getOutputStream()) {
                inputStream.transferTo(outputStream);
            }
        }
    }
}
