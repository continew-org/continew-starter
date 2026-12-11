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
import java.util.Collection;
import java.util.Locale;
import java.util.Set;

/**
 * 可重复读取响应内容的包装器
 * <p>
 * 写入时会先写出到原始响应流，再按需镜像到有界内存缓存：原始流保证数据实时推送给客户端，
 * 避免网关（如 Spring Cloud Gateway 代理 Servlet 服务）在响应体较大时因通道提前关闭而截断响应；
 * 流式响应（SSE）、二进制/附件下载响应及超过缓存上限的大响应不做缓存处理。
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
     * 创建 {@link #cachedWriter} 时锁定的字符集，确保解码与编码字符集一致
     */
    private Charset writerCharset;
    /**
     * 是否已向底层响应直接委托过 {@code super.getWriter()}
     */
    private boolean delegatedToOriginalWriter;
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
     * 本次响应缓存是否因超限、跳过写入或中途切换响应头而失效
     */
    private boolean cacheDropped;

    public RepeatReadResponseWrapper(HttpServletResponse response) {
        this(response, DEFAULT_MAX_CACHE_BYTES);
    }

    /**
     * 构造指定最大缓存字节数的可重复读取响应包装器
     *
     * @param response      原始响应对象
     * @param maxCacheBytes 最大缓存字节数（{@code 0} 表示禁用缓存）
     * @since 3.1.0
     */
    public RepeatReadResponseWrapper(HttpServletResponse response, int maxCacheBytes) {
        super(response);
        if (maxCacheBytes < 0) {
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
        if (cachingOutputStream != null) {
            return cachingOutputStream;
        }
        // 对于 SSE 流式响应，直接返回原始响应流，不做额外包装
        if (isStreamingResponse) {
            return this.getOriginalOutputStream();
        }
        final ServletOutputStream original = this.getOriginalOutputStream();
        cachingOutputStream = new ServletOutputStream() {

            @Override
            public boolean isReady() {
                return original.isReady();
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {
                original.setWriteListener(writeListener);
            }

            @Override
            public void write(int b) throws IOException {
                original.write(b);
                mirrorToCache(b);
            }

            @Override
            public void write(byte[] b) throws IOException {
                original.write(b);
                mirrorToCache(b, 0, b.length);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                original.write(b, off, len);
                mirrorToCache(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                original.flush();
            }

            @Override
            public void close() throws IOException {
                original.close();
            }
        };
        return cachingOutputStream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (cachedWriter != null) {
            return cachedWriter;
        }
        if (delegatedToOriginalWriter || (originalOutputStream == null && isStreamingResponse)) {
            delegatedToOriginalWriter = true;
            if (!isStreamingResponse) {
                cacheDropped = true;
            }
            return super.getWriter();
        }
        final ServletOutputStream original = this.getOriginalOutputStream();
        // 字符按响应编码编码为字节后，直接写入原始字节流，避免 byte -> String -> byte 往返导致的乱码
        OutputStream teeOutputStream = new OutputStream() {

            @Override
            public void write(int b) throws IOException {
                original.write(b);
                mirrorToCache(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                original.write(b, off, len);
                mirrorToCache(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                original.flush();
            }

            @Override
            public void close() throws IOException {
                original.close();
            }
        };
        this.writerCharset = this.getCharset();
        cachedWriter =
            new PrintWriter(new OutputStreamWriter(teeOutputStream, this.writerCharset), true);
        return cachedWriter;
    }

    @Override
    public void flushBuffer() throws IOException {
        if (cachedWriter != null) {
            cachedWriter.flush();
        }
        if (cachingOutputStream != null) {
            cachingOutputStream.flush();
        }
        super.flushBuffer();
    }

    @Override
    public void resetBuffer() {
        super.resetBuffer();
        this.cachedOutputStream = null;
        this.cacheDropped = false;
        this.cachedWriter = null;
        this.writerCharset = null;
    }

    @Override
    public void reset() {
        super.reset();
        this.cachedOutputStream = null;
        this.cacheDropped = false;
        this.cachedWriter = null;
        this.writerCharset = null;
        this.updateContentTypeFlags(this.getContentType());
        this.updateAttachmentDispositionFromResponse();
    }

    /**
     * 获取缓存的响应内容
     *
     * @return 缓存的响应内容；流式、二进制、附件或超出缓存上限时返回 {@code null}
     */
    public String getResponseContent() {
        if (isStreamingResponse || binaryContentType || attachmentDisposition
            || maxCacheBytes == 0) {
            return null;
        }
        if (cachedWriter != null) {
            cachedWriter.flush();
        }
        if (cacheDropped) {
            return null;
        }
        if (cachedOutputStream == null) {
            return "";
        }
        if (cachedWriter != null && writerCharset != null) {
            return cachedOutputStream.toString(writerCharset);
        }
        if (cachedWriter == null && cachingOutputStream != null && this.isJsonWithoutCharset()) {
            return cachedOutputStream.toString(StandardCharsets.UTF_8);
        }
        return cachedOutputStream.toString(this.getCharset());
    }

    /**
     * 是否为流式响应
     *
     * @return 是否为流式响应
     */
    public boolean isStreamingResponse() {
        return isStreamingResponse;
    }

    private boolean shouldCache() {
        return !isStreamingResponse && !binaryContentType && !attachmentDisposition
            && !cacheDropped && maxCacheBytes > 0;
    }

    private void mirrorToCache(int b) {
        if (!shouldCache()) {
            cacheDropped = true;
            return;
        }
        int currentSize = cachedOutputStream != null ? cachedOutputStream.size() : 0;
        if (currentSize + 1L > maxCacheBytes) {
            dropCache();
            return;
        }
        if (cachedOutputStream == null) {
            cachedOutputStream = new ByteArrayOutputStream();
        }
        cachedOutputStream.write(b);
    }

    private void mirrorToCache(byte[] b, int off, int len) {
        if (len <= 0) {
            return;
        }
        if (!shouldCache()) {
            cacheDropped = true;
            return;
        }
        int currentSize = cachedOutputStream != null ? cachedOutputStream.size() : 0;
        if ((long) currentSize + len > maxCacheBytes) {
            dropCache();
            return;
        }
        if (cachedOutputStream == null) {
            cachedOutputStream = new ByteArrayOutputStream();
        }
        cachedOutputStream.write(b, off, len);
    }

    private void dropCache() {
        cachedOutputStream = null;
        cacheDropped = true;
    }

    private void clearCacheOnSkip() {
        if (cachedOutputStream != null) {
            cachedOutputStream = null;
            cacheDropped = true;
        }
    }

    private String resolveEffectiveContentType(String providedType) {
        String effective = this.getContentType();
        return effective != null ? effective : providedType;
    }

    private void updateHeaderFlags(String name, String value, boolean append) {
        if (name == null) {
            return;
        }
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            this.updateContentTypeFlags(append ? this.resolveEffectiveContentType(value) : value);
            return;
        }
        if (HttpHeaders.CONTENT_DISPOSITION.equalsIgnoreCase(name)) {
            if (append) {
                if (isAttachmentDisposition(value)) {
                    this.attachmentDisposition = true;
                    this.clearCacheOnSkip();
                }
            } else {
                this.attachmentDisposition = isAttachmentDisposition(value);
                if (this.attachmentDisposition) {
                    this.clearCacheOnSkip();
                }
            }
        }
    }

    private void updateContentTypeFlags(String contentType) {
        String mediaType = extractMediaType(contentType);
        this.isStreamingResponse = MediaType.TEXT_EVENT_STREAM_VALUE.equals(mediaType);
        this.binaryContentType = isBinaryMediaType(mediaType);
        if (this.isStreamingResponse || this.binaryContentType) {
            this.clearCacheOnSkip();
        }
    }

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
        if (this.attachmentDisposition) {
            this.clearCacheOnSkip();
        }
    }

    private static String extractMediaType(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semicolonIndex = contentType.indexOf(';');
        String raw = semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex) : contentType;
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isBinaryMediaType(String mediaType) {
        if (mediaType == null || mediaType.isEmpty()) {
            return false;
        }
        return mediaType.startsWith("image/") || mediaType.startsWith("video/")
            || mediaType.startsWith("audio/") || mediaType.startsWith("font/")
            || mediaType.startsWith("application/vnd.openxmlformats-")
            || BINARY_MEDIA_TYPES.contains(mediaType);
    }

    private static boolean isAttachmentDisposition(String headerValue) {
        if (headerValue == null) {
            return false;
        }
        int semicolonIndex = headerValue.indexOf(';');
        String dispositionType = (semicolonIndex >= 0
            ? headerValue.substring(0, semicolonIndex)
            : headerValue).trim();
        return "attachment".equalsIgnoreCase(dispositionType);
    }

    /**
     * 获取原始响应输出流（记忆化）
     *
     * @return 原始响应输出流
     * @throws IOException IO 异常
     */
    private ServletOutputStream getOriginalOutputStream() throws IOException {
        if (originalOutputStream == null) {
            originalOutputStream = super.getOutputStream();
        }
        return originalOutputStream;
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
                && (MediaType.APPLICATION_JSON
                    .includes(mediaType) || APPLICATION_PLUS_JSON.includes(mediaType));
        } catch (InvalidMediaTypeException ignored) {
            return false;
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
