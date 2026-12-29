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

package top.continew.starter.core.wrapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 可重复读取响应内容的包装器
 * <p>
 * 写入时会先写出到原始响应流，再按需镜像到有界内存缓存：原始流保证数据实时推送给客户端，
 * 避免网关（如 Spring Cloud Gateway 代理 Servlet 服务）在响应体较大时因通道提前关闭而截断响应；
 * 流式响应（SSE）、二进制/附件下载响应及超过缓存上限的大响应不做缓存处理。
 * SSE 等跳过缓存的响应须在获取输出流或 Writer 之前设置 Content-Type；获取写入流后再切换类型
 * 仅丢弃缓存，已创建的写入流继续向原始响应输出。
 *
 * @author echo
 * @author Charles7c
 * @since 2.10.0
 */
public class RepeatReadResponseWrapper extends HttpServletResponseWrapper {

    /**
     * 默认最大响应体缓存字节数（1 MB）
     *
     * @since 3.1.0
     */
    public static final int DEFAULT_MAX_CACHE_BYTES = 1024 * 1024;

    private static final MediaType APPLICATION_PLUS_JSON = new MediaType("application", "*+json");

    private static final Set<String> BINARY_MEDIA_TYPES = Set.of(
        MediaType.APPLICATION_OCTET_STREAM_VALUE,
        MediaType.APPLICATION_PDF_VALUE,
        "application/zip",
        "application/gzip",
        "application/x-gzip",
        "application/x-tar",
        "application/x-rar-compressed",
        "application/x-7z-compressed",
        "application/x-bzip2",
        "application/java-archive",
        "application/vnd.ms-excel",
        "application/msword",
        "application/vnd.ms-powerpoint",
        "application/wasm");

    private final int maxCacheBytes;

    private ByteArrayOutputStream cachedOutputStream;

    /**
     * 原始响应输出流（记忆化，避免重复调用 {@code super.getOutputStream()} 触发 IllegalStateException）
     */
    private ServletOutputStream originalOutputStream;

    /**
     * 同时写入缓存与原始响应流的输出流（记忆化）
     */
    private ServletOutputStream cachingOutputStream;

    /**
     * 同时写入缓存与原始响应流的字符写入器（记忆化）
     */
    private PrintWriter cachedWriter;

    /**
     * 流式响应直接委托给底层响应的写入器（记忆化）
     */
    private PrintWriter delegatedWriter;

    /**
     * 创建 {@link #cachedWriter} 时锁定的字符集，确保解码与编码字符集一致
     */
    private Charset writerCharset;

    /**
     * 是否为流式响应
     */
    private boolean isStreamingResponse;

    /**
     * 是否为二进制媒体类型响应
     */
    private boolean binaryContentType;

    /**
     * 是否为附件下载响应
     */
    private boolean attachmentDisposition;

    /**
     * 本次响应缓存是否已失效（超限、跳过写入或响应头切换为不缓存）
     */
    private boolean cacheDropped;

    private boolean outputStreamObtained;

    private boolean writerObtained;

    /**
     * 输出流代际：reset/resetBuffer 后旧输出流写入被忽略
     */
    private int streamGeneration;

    /**
     * 构造无界缓存的响应包装器
     *
     * @param response 原始响应对象
     */
    public RepeatReadResponseWrapper(HttpServletResponse response) {
        this(response, -1, false);
    }

    /**
     * 构造指定最大缓存字节数的响应包装器
     *
     * @param response      原始响应对象
     * @param maxCacheBytes 最大缓存字节数，{@code 0} 表示禁用缓存
     * @throws IllegalArgumentException 最大缓存字节数为负
     * @since 3.1.0
     */
    public RepeatReadResponseWrapper(HttpServletResponse response, int maxCacheBytes) {
        this(response, maxCacheBytes, true);
    }

    /**
     * 校验原始响应不为 {@code null}
     *
     * @param response 原始响应对象
     * @return 原始响应对象
     * @throws IllegalArgumentException 原始响应为 {@code null}
     */
    private static HttpServletResponse requireResponse(HttpServletResponse response) {
        if (response == null) {
            throw new IllegalArgumentException("response must not be null");
        }
        return response;
    }

    /**
     * 初始化缓存上限，并按初始响应头确定缓存策略
     *
     * @param response              原始响应对象
     * @param maxCacheBytes         最大缓存字节数
     * @param validateNonNegative   是否校验缓存上限非负
     */
    private RepeatReadResponseWrapper(HttpServletResponse response, int maxCacheBytes,
        boolean validateNonNegative) {
        super(requireResponse(response));
        if (validateNonNegative && maxCacheBytes < 0) {
            throw new IllegalArgumentException("maxCacheBytes must not be negative: "
                + maxCacheBytes);
        }
        this.maxCacheBytes = maxCacheBytes;
        this.updateContentTypeFlags(response.getContentType());
        this.updateAttachmentDispositionFromResponse();
    }

    @Override
    public void setContentType(String type) {
        super.setContentType(type);
        if (!this.isCommitted()) {
            this.updateContentTypeFlags(type);
        }
    }

    @Override
    public void setHeader(String name, String value) {
        super.setHeader(name, value);
        if (!this.isCommitted()) {
            this.updateHeaderFlags(name, value, false);
        }
    }

    @Override
    public void addHeader(String name, String value) {
        super.addHeader(name, value);
        if (!this.isCommitted()) {
            this.updateHeaderFlags(name, value, true);
        }
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (this.writerObtained) {
            throw new IllegalStateException(
                "getWriter() has already been called for this response");
        }
        this.outputStreamObtained = true;
        if (this.cachingOutputStream != null) {
            return this.cachingOutputStream;
        }
        if (this.isCacheDisabled() || this.cacheDropped) {
            this.cacheDropped = true;
            return this.getOriginalOutputStream();
        }
        final ServletOutputStream original = this.getOriginalOutputStream();
        this.cachingOutputStream = new TeeServletOutputStream(original);
        return this.cachingOutputStream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (this.outputStreamObtained) {
            throw new IllegalStateException(
                "getOutputStream() has already been called for this response");
        }
        this.writerObtained = true;
        if (this.cachedWriter != null) {
            return this.cachedWriter;
        }
        if (this.delegatedWriter != null) {
            return this.delegatedWriter;
        }
        if (this.isStreamingResponse) {
            this.cacheDropped = true;
            this.delegatedWriter = super.getWriter();
            return this.delegatedWriter;
        }
        final ServletOutputStream original = this.getOriginalOutputStream();
        // 字符按响应编码编码为字节后，直接写入原始字节流，避免 byte -> String -> byte 往返导致的乱码
        OutputStream teeOutputStream = new TeeServletOutputStream(original);
        this.writerCharset = this.getCharset();
        this.cachedWriter =
            new PrintWriter(new OutputStreamWriter(teeOutputStream, this.writerCharset), true);
        return this.cachedWriter;
    }

    @Override
    public void flushBuffer() throws IOException {
        if (this.cachedWriter != null) {
            this.cachedWriter.flush();
        } else if (this.delegatedWriter != null) {
            this.delegatedWriter.flush();
        }
        if (this.cachingOutputStream != null) {
            this.cachingOutputStream.flush();
        }
        super.flushBuffer();
    }

    @Override
    public void resetBuffer() {
        boolean delegatedToRawWriter = this.delegatedWriter != null;
        super.resetBuffer();
        this.streamGeneration++;
        this.cachedOutputStream = null;
        this.cacheDropped = delegatedToRawWriter;
        this.cachedWriter = null;
        this.writerCharset = null;
        this.cachingOutputStream = null;
    }

    @Override
    public void reset() {
        super.reset();
        this.streamGeneration++;
        this.cachedOutputStream = null;
        this.cacheDropped = false;
        this.cachedWriter = null;
        this.delegatedWriter = null;
        this.writerCharset = null;
        this.cachingOutputStream = null;
        this.originalOutputStream = null;
        this.outputStreamObtained = false;
        this.writerObtained = false;
        this.updateContentTypeFlags(this.getContentType());
        this.updateAttachmentDispositionFromResponse();
    }

    /**
     * 获取缓存的响应内容
     *
     * @return 缓存的响应内容；流式、二进制、附件、禁用缓存或超出缓存上限时返回 {@code null}
     */
    public String getResponseContent() {
        if (this.isCacheDisabled() || this.cacheDropped) {
            return null;
        }
        if (this.cachedWriter != null) {
            this.cachedWriter.flush();
        }
        return this.readCachedContent();
    }

    /**
     * 按写入时使用的字符集读取缓存内容
     *
     * @return 缓存的响应内容，缓存已失效时为 {@code null}
     */
    private String readCachedContent() {
        if (this.cacheDropped) {
            return null;
        }
        if (this.cachedOutputStream == null) {
            return "";
        }
        if (this.cachedWriter != null && this.writerCharset != null) {
            return this.cachedOutputStream.toString(this.writerCharset);
        }
        if (this.cachingOutputStream != null && this.isJsonWithoutCharset()) {
            return this.cachedOutputStream.toString(StandardCharsets.UTF_8);
        }
        return this.cachedOutputStream.toString(this.getCharset());
    }

    /**
     * 是否为流式响应
     *
     * @return 是否为流式响应
     */
    public boolean isStreamingResponse() {
        return this.isStreamingResponse;
    }

    /**
     * 判断当前响应是否禁用缓存
     *
     * @return 流式、二进制、附件响应或缓存上限为 0 时返回 {@code true}
     */
    private boolean isCacheDisabled() {
        return this.isStreamingResponse || this.binaryContentType || this.attachmentDisposition
            || this.maxCacheBytes == 0;
    }

    /**
     * 丢弃已缓存内容并标记缓存失效
     */
    private void dropCache() {
        this.cachedOutputStream = null;
        this.cacheDropped = true;
    }

    /**
     * 根据写入的响应头更新流式、二进制与附件标识
     *
     * @param name   响应头名称
     * @param value  响应头值
     * @param append 是否为追加写入
     */
    private void updateHeaderFlags(String name, String value, boolean append) {
        if (name == null) {
            return;
        }
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            this.updateContentTypeHeader(value, append);
        } else if (HttpHeaders.CONTENT_DISPOSITION.equalsIgnoreCase(name)) {
            this.updateContentDispositionHeader(value, append);
        }
    }

    /**
     * 根据写入的 Content-Type 响应头更新流式或二进制标识
     *
     * @param value  Content-Type 响应头值
     * @param append 是否为追加写入
     */
    private void updateContentTypeHeader(String value, boolean append) {
        if (!append) {
            this.updateContentTypeFlags(value);
            return;
        }
        for (String mediaType : extractMediaTypes(value)) {
            if (MediaType.TEXT_EVENT_STREAM_VALUE.equals(mediaType)) {
                this.isStreamingResponse = true;
            } else if (isBinaryMediaType(mediaType)) {
                this.binaryContentType = true;
            }
        }
        if (this.isStreamingResponse || this.binaryContentType) {
            this.dropCache();
        }
    }

    /**
     * 根据写入的 Content-Disposition 响应头更新附件标识
     *
     * @param value  Content-Disposition 响应头值
     * @param append 是否为追加写入
     */
    private void updateContentDispositionHeader(String value, boolean append) {
        boolean attachment = isAttachmentDisposition(value);
        if (append) {
            if (attachment) {
                this.attachmentDisposition = true;
                this.dropCache();
            }
            return;
        }
        this.attachmentDisposition = attachment;
        if (attachment) {
            this.dropCache();
        }
    }

    /**
     * 解析 Content-Type 并更新流式、二进制标识，命中时丢弃缓存
     *
     * @param contentType Content-Type 值
     */
    private void updateContentTypeFlags(String contentType) {
        boolean streaming = false;
        boolean binary = false;
        for (String mediaType : extractMediaTypes(contentType)) {
            if (MediaType.TEXT_EVENT_STREAM_VALUE.equals(mediaType)) {
                streaming = true;
            } else if (isBinaryMediaType(mediaType)) {
                binary = true;
            }
        }
        this.isStreamingResponse = streaming;
        this.binaryContentType = binary;
        if (streaming || binary) {
            this.dropCache();
        }
    }

    /**
     * 根据响应现有 Content-Disposition 头判定是否为附件下载
     */
    private void updateAttachmentDispositionFromResponse() {
        Collection<String> headers = this.getHeaders(HttpHeaders.CONTENT_DISPOSITION);
        boolean attachment = false;
        if (headers != null) {
            for (String value : headers) {
                if (isAttachmentDisposition(value)) {
                    attachment = true;
                    break;
                }
            }
        }
        this.attachmentDisposition = attachment;
        if (attachment) {
            this.dropCache();
        }
    }

    /**
     * 拆分 Content-Type 头中的多个媒体类型
     *
     * @param contentType Content-Type 值
     * @return 媒体类型列表，空值或非法项被忽略
     */
    private static List<String> extractMediaTypes(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return Collections.emptyList();
        }
        List<String> mediaTypes = new ArrayList<>();
        for (String value : contentType.split(",")) {
            String mediaType = extractMediaType(value);
            if (!mediaType.isEmpty()) {
                mediaTypes.add(mediaType);
            }
        }
        return mediaTypes;
    }

    /**
     * 去除参数并规范化单个媒体类型
     *
     * @param contentType 媒体类型字符串
     * @return 小写媒体类型
     */
    private static String extractMediaType(String contentType) {
        int semicolonIndex = contentType.indexOf(';');
        String raw = semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex)
            : contentType;
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 判断媒体类型是否为二进制或文件下载类内容
     *
     * @param mediaType 小写媒体类型
     * @return 是否为二进制媒体类型
     */
    private static boolean isBinaryMediaType(String mediaType) {
        if (mediaType == null || mediaType.isEmpty()) {
            return false;
        }
        return mediaType.startsWith("image/") || mediaType.startsWith("video/")
            || mediaType.startsWith("audio/") || mediaType.startsWith("font/")
            || mediaType.startsWith("application/vnd.openxmlformats-")
            || BINARY_MEDIA_TYPES.contains(mediaType);
    }

    /**
     * 判断 Content-Disposition 是否为附件类型
     *
     * @param headerValue Content-Disposition 头值
     * @return 是否为附件下载
     */
    private static boolean isAttachmentDisposition(String headerValue) {
        if (headerValue == null) {
            return false;
        }
        int semicolonIndex = headerValue.indexOf(';');
        String dispositionType = (semicolonIndex >= 0 ? headerValue.substring(0,
            semicolonIndex) : headerValue).trim();
        return "attachment".equalsIgnoreCase(dispositionType);
    }

    /**
     * 获取原始响应输出流（记忆化）
     *
     * @return 原始响应输出流
     * @throws IOException IO 异常
     */
    private ServletOutputStream getOriginalOutputStream() throws IOException {
        if (this.originalOutputStream == null) {
            this.originalOutputStream = super.getOutputStream();
        }
        return this.originalOutputStream;
    }

    /**
     * Servlet 响应未声明字符集时也可能返回容器默认编码，JSON 字节流的编码须按响应媒体类型判断。
     *
     * @return 是否为未声明字符集的 JSON 响应
     */
    private boolean isJsonWithoutCharset() {
        String contentType = this.getContentType();
        if (contentType == null) {
            return false;
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            return mediaType.isConcrete() && mediaType.getCharset() == null
                && (MediaType.APPLICATION_JSON.includes(mediaType)
                    || APPLICATION_PLUS_JSON.includes(mediaType));
        } catch (InvalidMediaTypeException ignored) {
            return false;
        }
    }

    /**
     * 同时写入原始响应流与有界缓存的输出流
     */
    private final class TeeServletOutputStream extends ServletOutputStream {

        private final ServletOutputStream delegate;

        private final int generation;

        /**
         * 使用原始响应输出流创建同时写入原始流与缓存的输出流
         *
         * @param delegate 原始响应输出流
         */
        TeeServletOutputStream(ServletOutputStream delegate) {
            this.delegate = delegate;
            this.generation = streamGeneration;
        }

        @Override
        public boolean isReady() {
            return this.delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            this.delegate.setWriteListener(writeListener);
        }

        @Override
        public void write(int b) throws IOException {
            if (this.isStale()) {
                return;
            }
            try {
                this.delegate.write(b);
            } catch (IOException | RuntimeException ex) {
                dropCache();
                throw ex;
            }
            this.mirrorToCache(b);
        }

        @Override
        public void write(byte[] b) throws IOException {
            this.write(b, 0, b.length);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (this.isStale()) {
                return;
            }
            try {
                this.delegate.write(b, off, len);
            } catch (IOException | RuntimeException ex) {
                dropCache();
                throw ex;
            }
            this.mirrorToCache(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            if (this.isStale()) {
                return;
            }
            try {
                this.delegate.flush();
            } catch (IOException | RuntimeException ex) {
                dropCache();
                throw ex;
            }
        }

        @Override
        public void close() throws IOException {
            if (this.isStale()) {
                return;
            }
            try {
                this.delegate.close();
            } catch (IOException | RuntimeException ex) {
                dropCache();
                throw ex;
            }
        }

        /**
         * 判断当前输出流是否属于被重置前的旧代际
         *
         * @return 是否已失效
         */
        private boolean isStale() {
            return this.generation != streamGeneration;
        }

        /**
         * 判断当前是否允许继续镜像缓存
         *
         * @return 是否允许缓存
         */
        private boolean shouldCache() {
            return !cacheDropped && !isCacheDisabled();
        }

        /**
         * 将单个字节镜像到有界缓存，不可缓存或超限时丢弃缓存
         *
         * @param b 待写入字节
         */
        private void mirrorToCache(int b) {
            if (!this.shouldCache()) {
                dropCache();
                return;
            }
            if (maxCacheBytes > 0) {
                int currentSize = cachedOutputStream != null ? cachedOutputStream.size() : 0;
                if (currentSize + 1L > maxCacheBytes) {
                    dropCache();
                    return;
                }
            }
            this.ensureCacheBuffer().write(b);
        }

        /**
         * 将字节片段镜像到有界缓存，不可缓存或超限时丢弃缓存
         *
         * @param b   字节数组
         * @param off 起始偏移
         * @param len 写入长度
         */
        private void mirrorToCache(byte[] b, int off, int len) {
            if (len <= 0) {
                return;
            }
            if (!this.shouldCache()) {
                dropCache();
                return;
            }
            if (maxCacheBytes > 0) {
                int currentSize = cachedOutputStream != null ? cachedOutputStream.size() : 0;
                if ((long) currentSize + len > maxCacheBytes) {
                    dropCache();
                    return;
                }
            }
            this.ensureCacheBuffer().write(b, off, len);
        }

        /**
         * 获取缓存缓冲区，不存在时惰性创建
         *
         * @return 缓存缓冲区
         */
        private ByteArrayOutputStream ensureCacheBuffer() {
            if (cachedOutputStream == null) {
                cachedOutputStream = new ByteArrayOutputStream();
            }
            return cachedOutputStream;
        }
    }

    /**
     * 获取响应字符集（未指定或非法时回退到 UTF-8）
     *
     * @return 字符集
     */
    private Charset getCharset() {
        String encoding = this.getCharacterEncoding();
        if (encoding == null || encoding.isEmpty()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding);
        } catch (IllegalArgumentException ignored) {
            return StandardCharsets.UTF_8;
        }
    }
}
