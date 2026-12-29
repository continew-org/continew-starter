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

package top.continew.starter.storage.strategy.impl;

import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.core.util.URLUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.core.util.SpringUtils;
import top.continew.starter.storage.autoconfigure.properties.LocalStorageConfig;
import top.continew.starter.storage.common.constant.StorageConstant;
import top.continew.starter.storage.common.exception.StorageException;
import top.continew.starter.storage.common.util.BoundedInputStream;
import top.continew.starter.storage.domain.model.resp.FileInfo;
import top.continew.starter.storage.domain.model.resp.MultipartInitResp;
import top.continew.starter.storage.domain.model.resp.MultipartUploadResp;
import top.continew.starter.storage.strategy.StorageStrategy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 本地存储策略
 *
 * @author echo
 * @since 2.14.0
 */
public class LocalStorageStrategy implements StorageStrategy {

    private static final Logger LOGGER = LoggerFactory.getLogger(LocalStorageStrategy.class);

    private final LocalStorageConfig config;

    /**
     * 分片上传分片大小
     */
    private final long multipartUploadPartSize;

    /**
     * 分片上传临时根目录
     */
    private final String multipartTempDir;

    /**
     * 动态注册的静态资源路径模式
     */
    private String resourceHandlerPath;

    /**
     * 创建本地存储策略，解析分片参数并初始化临时目录与静态资源映射。
     *
     * @param config 本地存储配置
     */
    public LocalStorageStrategy(LocalStorageConfig config) {
        this.config = config;
        this.multipartUploadPartSize = resolveMultipartUploadPartSize(config);
        this.multipartTempDir = resolveMultipartTempDir(config);
        initTempDir(config.getBucketName());
        registerResources(config);
    }

    /**
     * 注册资源
     *
     * @param config 配置
     */
    public void registerResources(LocalStorageConfig config) {
        if (StrUtil.hasBlank(config.getEndpoint(), config.getBucketName())) {
            return;
        }
        try {
            String endpointPath = URLUtil.url(config.getEndpoint()).getPath();
            if (StrUtil.isBlank(endpointPath)) {
                return;
            }
            // 注册资源映射
            SpringUtils.registerResourceHandler(MapUtil.of(endpointPath, config.getBucketName()));
            this.resourceHandlerPath = endpointPath;
        } catch (Exception e) {
            // 避免因运行环境差异导致启动失败
            LOGGER.warn("注册本地存储静态资源映射失败，将继续使用存储功能: platform={}", config.getPlatform(), e);
        }
    }

    /**
     * 初始化临时目录
     *
     * @param bucket 存储桶
     */
    private void initTempDir(String bucket) {
        Path tempPath = resolveMultipartTempPath(bucket, null);
        try {
            Files.createDirectories(tempPath);
        } catch (IOException e) {
            LOGGER.error("创建临时目录失败", e);
        }
    }

    @Override
    public void upload(String bucket, String path, MultipartFile file) {
        String normalizedPath = normalizePath(path);
        Path filePath = Paths.get(bucket, normalizedPath);
        try {
            // 创建目录
            Files.createDirectories(filePath.getParent());

            // file.getInputStream() 由本方法打开并负责关闭（TempFileMultipartFile 新开文件句柄）
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            throw new StorageException(e.getMessage(), e);
        }
    }

    @Override
    public void uploadStream(String bucket, String path, InputStream inputStream,
        String contentType, long contentLength) {
        Path filePath = Paths.get(bucket, normalizePath(path));
        Path tempPath = null;
        try {
            Files.createDirectories(filePath.getParent());
            // 流式内容先写同目录唯一暂存，完整接收后再替换目标；失败不破坏既有文件
            // 且不触碰同目录其他对象的同名 .upload-tmp 数据
            tempPath = Files.createTempFile(filePath.getParent(),
                filePath.getFileName() + "-", ".upload-tmp");
            Files.copy(inputStream, tempPath, StandardCopyOption.REPLACE_EXISTING);
            moveIntoPlace(tempPath, filePath);
        } catch (Exception e) {
            throw new StorageException(e.getMessage(), e);
        } finally {
            if (tempPath != null) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException e) {
                    LOGGER.warn("清理上传暂存文件失败: {}", tempPath, e);
                }
            }
        }
    }

    @Override
    public boolean supportUploadStream() {
        return true;
    }

    /**
     * 将暂存文件移入目标位置：优先原子移动，不支持时回退普通覆盖移动
     *
     * @param tempPath 暂存文件
     * @param filePath 目标文件
     * @throws IOException 移动失败时抛出
     */
    private void moveIntoPlace(Path tempPath, Path filePath) throws IOException {
        try {
            Files.move(tempPath, filePath, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tempPath, filePath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 下载文件
     */
    @Override
    public InputStream download(String bucket, String path) {
        Path filePath = Paths.get(bucket, normalizePath(path));
        try {
            return Files.newInputStream(filePath);
        } catch (IOException e) {
            throw new StorageException("本地读取失败: " + e.getMessage(), e);
        }
    }

    @Override
    public InputStream downloadRange(String bucket, String path, long start, long end) {
        if (start < 0 || end < start) {
            throw new StorageException("下载范围非法: start=" + start + ", end=" + end);
        }
        Path filePath = Paths.get(bucket, normalizePath(path));
        try {
            long fileSize = Files.size(filePath);
            if (fileSize <= 0 || start >= fileSize) {
                throw new StorageException("下载范围超出文件边界: start=" + start + ", end="
                    + end + ", size=" + fileSize);
            }
            long realEnd = Math.min(end, fileSize - 1);
            return openRangeStream(filePath, start, realEnd - start + 1);
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException("本地范围读取失败: " + e.getMessage(), e);
        }
    }

    /**
     * 打开限定范围的文件输入流：定位失败时关闭通道防泄漏
     *
     * @param filePath 文件路径
     * @param start    起始偏移
     * @param length   可读长度
     * @return 限长输入流
     * @throws IOException 打开或定位失败时抛出
     */
    private InputStream openRangeStream(Path filePath, long start,
        long length) throws IOException {
        SeekableByteChannel channel = Files.newByteChannel(filePath);
        try {
            channel.position(start);
            return new BoundedInputStream(Channels.newInputStream(channel), length);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    /**
     * 删除文件
     */
    @Override
    public void delete(String bucket, String path) {
        Path filePath = Paths.get(bucket, normalizePath(path));
        try {
            Files.deleteIfExists(filePath);
            // 尝试删除空目录
            deleteEmptyParentDirectories(filePath.getParent());

        } catch (IOException e) {
            throw new StorageException("删除失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void batchDelete(String bucket, List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        List<String> failedPaths = new ArrayList<>();
        Set<Path> parentDirs = new HashSet<>();
        for (String path : paths) {
            try {
                Path filePath = Paths.get(bucket, normalizePath(path));
                Files.deleteIfExists(filePath);
                parentDirs.add(filePath.getParent());
            } catch (IOException e) {
                failedPaths.add(path);
                LOGGER.warn("批量删除本地文件失败: path={}", path, e);
            }
        }
        // 文件删除后统一尝试清理空目录，避免批量删除过程中的重复递归扫描
        for (Path parentDir : parentDirs) {
            deleteEmptyParentDirectories(parentDir);
        }
        if (!failedPaths.isEmpty()) {
            throw new StorageException("批量删除失败，部分文件删除异常: " + failedPaths);
        }
    }

    /**
     * 检查文件是否存在
     */
    @Override
    public boolean exists(String bucket, String path) {
        Path filePath = Paths.get(bucket, normalizePath(path));
        return Files.exists(filePath);
    }

    /**
     * 获取文件信息
     */
    @Override
    public FileInfo getFileInfo(String bucket, String path) {
        String normalizedPath = normalizePath(path);
        Path filePath = Paths.get(bucket, normalizedPath);

        if (!Files.exists(filePath)) {
            return null;
        }

        try {
            BasicFileAttributes attrs = Files.readAttributes(filePath, BasicFileAttributes.class);

            FileInfo fileInfo = new FileInfo();
            fileInfo.setBucket(bucket);
            fileInfo.setPlatform(config.getPlatform());
            fileInfo.setPath(normalizedPath);
            fileInfo.setFullPath(normalizedPath);
            fileInfo.setName(filePath.getFileName().toString());
            fileInfo.setSize(attrs.size());
            fileInfo.setUrl(config.getEndpoint() + StringConstants.SLASH + normalizedPath);
            fileInfo.setUploadTime(
                LocalDateTime.ofInstant(attrs.creationTime().toInstant(), java.time.ZoneId
                    .systemDefault()));

            // 添加元数据
            Map<String, String> metadata = new HashMap<>();
            metadata.put("etag", calculateMD5(filePath));
            fileInfo.setMetadata(metadata);

            return fileInfo;

        } catch (Exception e) {
            throw new StorageException("获取文件信息失败: " + e.getMessage(), e);
        }
    }

    /**
     * 列出文件
     */
    @Override
    public List<FileInfo> list(String bucket, String prefix, int maxKeys) {
        Path basePath = Paths.get(bucket);
        String normalizedPrefix = prefix == null ? null : normalizePath(prefix);
        Path searchPath = normalizedPrefix != null ? basePath.resolve(normalizedPrefix) : basePath;

        try (Stream<Path> stream = Files.walk(searchPath)) {
            // 返回可变列表以保持 StorageStrategy 接口既有契约，允许调用方按需修改结果集
            return stream.filter(Files::isRegularFile).limit(maxKeys).map(path -> {
                String relativePath = basePath.relativize(path).toString();
                return getFileInfo(bucket, relativePath);
            }).filter(Objects::nonNull).collect(Collectors.toList());

        } catch (IOException e) {
            throw new StorageException("列出文件失败: " + e.getMessage(), e);
        }
    }

    /**
     * 复制文件
     */
    @Override
    public void copy(String sourceBucket, String targetBucket, String sourcePath,
        String targetPath) {
        Path source = Paths.get(sourceBucket, normalizePath(sourcePath));
        Path target = Paths.get(targetBucket, normalizePath(targetPath));

        try {
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new StorageException("复制文件失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void move(String sourceBucket, String targetBucket, String sourcePath,
        String targetPath) {
        copy(sourceBucket, targetBucket, sourcePath, targetPath);
        delete(sourceBucket, sourcePath);
    }

    @Override
    public String getPlatform() {
        return config.getPlatform();
    }

    @Override
    public String defaultBucket() {
        return config.getBucketName();
    }

    /**
     * 生成预签名URL（本地存储返回普通URL）
     */
    @Override
    public String generatePresignedUrl(String bucket, String path, long expireSeconds) {
        // 本地存储不支持预签名URL，返回普通URL
        return config.getEndpoint() + StringConstants.SLASH + normalizePath(path);
    }

    /**
     * 生成上传预签名URL（本地存储返回普通URL）
     */
    @Override
    public String generateUploadPresignedUrl(String bucket, String path, long expireSeconds) {
        return config.getEndpoint() + StringConstants.SLASH + normalizePath(path);
    }

    /**
     * 删除空的父目录
     *
     * @param dir 目录
     */
    private void deleteEmptyParentDirectories(Path dir) {
        if (dir == null || !dir.startsWith(config.getBucketName())) {
            return;
        }

        try {
            if (Files.isDirectory(dir) && isDirectoryEmpty(dir)) {
                Files.delete(dir);
                deleteEmptyParentDirectories(dir.getParent());
            }
        } catch (IOException e) {
            // 忽略删除目录失败的错误
        }
    }

    /**
     * 检查目录是否为空
     *
     * @param dir 目录
     * @return 目录是否为空
     * @throws IOException 读取目录失败时抛出
     */
    private boolean isDirectoryEmpty(Path dir) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            return !stream.iterator().hasNext();
        }
    }

    @Override
    public MultipartInitResp initMultipartUpload(String bucket,
        String path,
        String contentType,
        Map<String, String> metadata) {
        try {
            String uploadId = UUID.randomUUID().toString();
            String normalizedPath = normalizePath(path);

            // 创建临时目录
            Path tempUploadPath = resolveMultipartTempPath(bucket, uploadId);
            Files.createDirectories(tempUploadPath);

            // 构建结果
            MultipartInitResp result = new MultipartInitResp();
            result.setBucket(bucket);
            result.setFileId(UUID.randomUUID().toString());
            result.setUploadId(uploadId);
            result.setPlatform(config.getPlatform());
            result.setPath(normalizedPath);
            result.setPartSize(multipartUploadPartSize);
            return result;
        } catch (Exception e) {
            throw new StorageException("初始化分片上传失败: " + e.getMessage(), e);
        }
    }

    @Override
    public MultipartUploadResp uploadPart(String bucket,
        String path,
        String uploadId,
        int partNumber,
        InputStream data) {
        MultipartUploadResp result = new MultipartUploadResp();
        result.setPartNumber(partNumber);

        try {
            // 分片文件路径
            Path partPath =
                resolveMultipartTempPath(bucket, uploadId).resolve(buildPartFileName(partNumber));
            Files.createDirectories(partPath.getParent());

            // 保存分片
            long size = Files.copy(data, partPath, StandardCopyOption.REPLACE_EXISTING);

            // 计算MD5作为ETag
            String eTag = calculateMD5(partPath);

            result.setPartETag(eTag);
            result.setPartSize(size);
            result.setSuccess(true);
            return result;
        } catch (Exception e) {
            result.setSuccess(false);
            result.setErrorMessage(e.getMessage());
            return result;
        }
    }

    @Override
    public FileInfo completeMultipartUpload(String bucket,
        String path,
        String uploadId,
        List<MultipartUploadResp> parts,
        boolean verifyParts) {
        try {
            // 本地存储不需要验证，直接使用传入的分片信息
            String normalizedPath = normalizePath(path);
            Path targetPath = Paths.get(bucket, normalizedPath);
            Files.createDirectories(targetPath.getParent());

            // 合并分片
            try (OutputStream out = Files
                .newOutputStream(targetPath, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {

                // 按分片编号排序
                List<MultipartUploadResp> sortedParts = parts.stream()
                    .filter(MultipartUploadResp::isSuccess)
                    .sorted(Comparator.comparingInt(MultipartUploadResp::getPartNumber))
                    .toList();

                // 逐个读取并写入
                for (MultipartUploadResp part : sortedParts) {
                    Path partPath =
                        resolveMultipartTempPath(bucket, uploadId).resolve(buildPartFileName(part
                            .getPartNumber()));

                    if (!Files.exists(partPath)) {
                        throw new StorageException("分片文件不存在: part " + part.getPartNumber());
                    }

                    Files.copy(partPath, out);
                }
            }

            // 清理临时文件
            cleanupTempFiles(bucket, uploadId);

            // 获取文件信息
            return getFileInfo(bucket, normalizedPath);

        } catch (Exception e) {
            throw new StorageException("完成分片上传失败: " + e.getMessage(), e);
        }
    }

    /**
     * 取消分片上传
     */
    @Override
    public void abortMultipartUpload(String bucket, String path, String uploadId) {
        try {
            // 清理临时文件
            cleanupTempFiles(bucket, uploadId);
        } catch (Exception e) {
            LOGGER.error("取消分片上传失败: uploadId={}", uploadId, e);
        }
    }

    @Override
    public List<MultipartUploadResp> listParts(String bucket, String path, String uploadId) {
        // 本地存储不再维护分片信息，返回空列表
        // 实际分片信息应该从 FileRecorder 获取
        return new ArrayList<>();
    }

    /**
     * 清理临时文件
     *
     * @param bucket   存储桶
     * @param uploadId 分片上传 ID
     */
    private void cleanupTempFiles(String bucket, String uploadId) {
        Path tempUploadPath = resolveMultipartTempPath(bucket, uploadId);
        if (Files.exists(tempUploadPath)) {
            try (Stream<Path> paths = Files.walk(tempUploadPath)) {
                paths.sorted(Comparator.reverseOrder()).forEach(this::deleteIfExistsQuietly);
            } catch (IOException e) {
                LOGGER.error("清理临时文件失败: uploadId={}", uploadId, e);
            }
        }
    }

    /**
     * 删除单个文件，删除失败仅记录日志不中断清理流程
     *
     * @param path 文件路径
     */
    private void deleteIfExistsQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.error("删除分片临时文件失败: path={}", path, e);
        }
    }

    /**
     * 计算文件MD5
     *
     * <p>
     * 此处 MD5 仅用于生成对象存储 ETag 与分片完整性校验（与 S3 ETag 算法一致），<b>不用于密码学安全用途</b>（不做签名、不做防伪完整性保证），故可接受使用 MD5。
     * </p>
     *
     * @param path 文件路径
     * @return 32 位 MD5 字符串
     * @throws IOException              读取文件失败时抛出
     * @throws NoSuchAlgorithmException MD5 算法不可用时抛出
     */
    @SuppressWarnings("java:S4790")
    private String calculateMD5(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("MD5");
        try (InputStream is = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = is.read(buffer)) > 0) {
                md.update(buffer, 0, read);
            }
        }
        byte[] digest = md.digest();
        return HexFormat.of().formatHex(digest).toLowerCase();
    }

    /**
     * 规范化并校验文件路径，统一分隔符并拦截目录穿越。
     *
     * @param rawPath 原始路径
     * @return 规范化后的相对路径
     */
    private String normalizePath(String rawPath) {
        String normalized = rawPath == null ? StringConstants.EMPTY : rawPath.trim();
        normalized =
            normalized.replace("\\", StringConstants.SLASH).replaceAll("/+", StringConstants.SLASH);
        while (normalized.startsWith(StringConstants.SLASH)) {
            normalized = normalized.substring(1);
        }

        Path normalizedPath = Paths.get(normalized).normalize();
        String safePath = normalizedPath.toString().replace("\\", StringConstants.SLASH);
        if (StringConstants.DOUBLE_DOT.equals(safePath) || safePath.startsWith("../")) {
            throw new StorageException("非法路径，包含目录穿越风险: " + rawPath);
        }
        return safePath;
    }

    /**
     * 解析分片大小，未配置或非正数时使用默认值。
     *
     * @param localStorageConfig 本地存储配置
     * @return 分片大小（字节）
     */
    private long resolveMultipartUploadPartSize(LocalStorageConfig localStorageConfig) {
        Long partSize = localStorageConfig.getMultipartUploadPartSize();
        if (partSize == null || partSize <= 0) {
            return StorageConstant.DEFAULT_MULTIPART_UPLOAD_PART_SIZE;
        }
        return partSize;
    }

    /**
     * 解析分片上传临时根目录，未配置时使用默认目录。
     *
     * @param localStorageConfig 本地存储配置
     * @return 临时根目录
     */
    private String resolveMultipartTempDir(LocalStorageConfig localStorageConfig) {
        if (StrUtil.isBlank(localStorageConfig.getMultipartTempDir())) {
            return StorageConstant.DEFAULT_LOCAL_MULTIPART_TEMP_DIR;
        }
        return localStorageConfig.getMultipartTempDir().trim();
    }

    /**
     * 按桶与上传 ID 解析分片临时目录。
     *
     * @param bucket   桶名
     * @param uploadId 上传 ID
     * @return 临时目录路径
     */
    private Path resolveMultipartTempPath(String bucket, String uploadId) {
        Path path = Paths.get(multipartTempDir).resolve(toBucketSegment(bucket));
        if (StrUtil.isNotBlank(uploadId)) {
            path = path.resolve(uploadId);
        }
        return path;
    }

    /**
     * 将桶名转换为可安全用作目录名的一段路径，空桶名映射为 {@code default}。
     *
     * @param bucket 桶名
     * @return 目录名片段
     */
    private String toBucketSegment(String bucket) {
        if (StrUtil.isBlank(bucket)) {
            return "default";
        }
        return bucket.trim().replace("\\", "_").replace("/", "_").replace(":", "_");
    }

    /**
     * 生成分片文件名。
     *
     * @param partNumber 分片编号
     * @return 分片文件名
     */
    private String buildPartFileName(int partNumber) {
        return "part_" + partNumber;
    }

    @Override
    public void cleanup() {
        // 清理静态资源映射
        if (StrUtil.hasBlank(resourceHandlerPath, config.getBucketName())) {
            return;
        }
        try {
            SpringUtils
                .deRegisterResourceHandler(MapUtil.of(resourceHandlerPath, config.getBucketName()));
        } catch (Exception e) {
            LOGGER.warn("清理本地存储静态资源映射失败: platform={}", config.getPlatform(), e);
        }
    }

}
