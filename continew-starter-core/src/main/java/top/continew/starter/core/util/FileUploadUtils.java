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
import java.nio.file.Files;
import java.nio.file.Path;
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

    private FileUploadUtils() {
    }

    /**
     * 上传
     *
     * @param multipartFile          源文件对象
     * @param filePath               文件路径
     * @param isKeepOriginalFilename 是否保留原文件名
     * @return 目标文件对象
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
        String originalFilename = FileNameUtil.getName(multipartFile.getOriginalFilename());
        String extensionName = FileNameUtil.extName(originalFilename);
        String suffix = CharSequenceUtil.isNotBlank(extensionName)
            ? StringConstants.DOT + extensionName
            : StringConstants.EMPTY;
        String fileName;
        if (isKeepOriginalFilename) {
            String prefix = FileNameUtil.getPrefix(originalFilename);
            if (CharSequenceUtil.isBlank(prefix) || StringConstants.DOT.equals(prefix)
                || "..".equals(prefix)) {
                prefix = IdUtil.fastSimpleUUID();
            }
            fileName = "%s-%s%s".formatted(prefix,
                DateUtil.format(LocalDateTime
                    .now(ZoneId.systemDefault()), DatePattern.PURE_DATETIME_MS_PATTERN),
                suffix);
        } else {
            fileName = IdUtil.fastSimpleUUID() + suffix;
        }
        try {
            // 规范化目标目录与目标文件后，校验目标文件严格位于目标目录内，阻断路径穿越
            Path basePath = new File(filePath).getCanonicalFile().toPath();
            Path destPath = new File(basePath.toFile(), fileName).getCanonicalFile().toPath();
            if (!destPath.startsWith(basePath) || destPath.equals(basePath)) {
                throw new IOException("非法文件名: " + multipartFile.getOriginalFilename());
            }
            Files.createDirectories(destPath.getParent());
            File dest = destPath.toFile();
            multipartFile.transferTo(dest);
            return dest;
        } catch (Exception e) {
            LOGGER.error(e.getMessage(), e);
        }
        return null;
    }

    /**
     * 下载
     *
     * @param response 响应对象
     * @param file     文件
     * @throws IOException IO 异常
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
     * 下载
     *
     * @param response    响应对象
     * @param inputStream 文件流
     * @param fileName    文件名
     * @throws IOException IO 异常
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
