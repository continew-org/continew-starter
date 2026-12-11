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

import org.springframework.http.MediaType;
import org.springframework.util.FastByteArrayOutputStream;
import top.continew.starter.core.util.ServletUtils;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * 可重复读取请求体的包装器，支持文件流及超大请求直接透传，非文件小请求可重复读取
 * <p>
 * 虽然这里可以多次读取流里面的数据，但是建议还是调用 {@code getContentAsString()} / {@code getCachedContent()} 方法，
 * 已经把内容缓存在内存中了。
 * </p>
 *
 * @author Jasmine
 * @since 2.12.1
 */
public class RepeatReadRequestWrapper extends HttpServletRequestWrapper {

    /**
     * 默认最大请求体缓存字节数（10 MB）
     *
     * @since 3.1.0
     */
    public static final int DEFAULT_MAX_CACHE_BYTES = 10 * 1024 * 1024;

    private static final int MAX_INITIAL_BUFFER_SIZE = 64 * 1024;
    private static final int READ_BUFFER_SIZE = 8192;

    /**
     * 缓存内容
     */
    private final FastByteArrayOutputStream cachedContent;

    /**
     * 共享只读缓存字节数组（未缓存或超限透传时为 {@code null}）
     */
    private final byte[] cachedBody;

    /**
     * 是否未读取原始流并直接透传到底层请求
     */
    private final boolean passthrough;

    /**
     * 未知长度请求超限时用于无损透传的组合流
     */
    private final ServletInputStream passthroughInputStream;

    /**
     * 已校验的字符集
     */
    private final Charset charset;

    /**
     * 字符编码名
     */
    private final String characterEncoding;

    /**
     * Constructs a request object wrapping the given request.
     *
     * @param request the {@link HttpServletRequest} to be wrapped.
     * @throws IOException              if an I/O error occurs while reading the request body
     * @throws IllegalArgumentException if the request is null
     */
    public RepeatReadRequestWrapper(HttpServletRequest request) throws IOException {
        this(request, DEFAULT_MAX_CACHE_BYTES);
    }

    /**
     * Constructs a request object wrapping the given request with an explicit cache limit.
     *
     * @param request       the {@link HttpServletRequest} to be wrapped.
     * @param maxCacheBytes maximum bytes to buffer in memory ({@code 0} disables caching)
     * @throws IOException              if an I/O error occurs while reading the request body
     * @throws IllegalArgumentException if the request is null or {@code maxCacheBytes} is negative
     * @since 3.1.0
     */
    public RepeatReadRequestWrapper(HttpServletRequest request, int maxCacheBytes)
        throws IOException {
        super(request);
        if (maxCacheBytes < 0) {
            throw new IllegalArgumentException("maxCacheBytes must not be negative: "
                + maxCacheBytes);
        }
        this.charset = resolveCharset(request.getCharacterEncoding());
        this.characterEncoding = this.charset.name();
        long contentLength = super.getRequest().getContentLengthLong();
        boolean skip = shouldSkipCaching(request, contentLength, maxCacheBytes);
        if (skip) {
            this.cachedContent = new FastByteArrayOutputStream();
            this.cachedBody = null;
            this.passthrough = true;
            this.passthroughInputStream = null;
            return;
        }
        int initialCapacity = (contentLength > 0)
            ? (int) Math.min(contentLength, MAX_INITIAL_BUFFER_SIZE)
            : 256;
        this.cachedContent = new FastByteArrayOutputStream(initialCapacity);
        if (ServletUtils.isForm(request)) {
            writeRequestParametersToCachedContent();
            this.cachedBody = this.cachedContent.toByteArrayUnsafe();
            this.passthrough = false;
            this.passthroughInputStream = null;
            return;
        }
        ServletInputStream rawInputStream = request.getInputStream();
        ServletInputStream overflowStream = rawInputStream != null
            ? readLimited(rawInputStream, maxCacheBytes)
            : null;
        if (overflowStream != null) {
            this.cachedBody = null;
            this.passthrough = false;
            this.passthroughInputStream = overflowStream;
        } else {
            this.cachedBody = this.cachedContent.toByteArrayUnsafe();
            this.passthrough = false;
            this.passthroughInputStream = null;
        }
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        if (this.passthrough) {
            return super.getRequest().getInputStream();
        }
        if (this.passthroughInputStream != null) {
            return this.passthroughInputStream;
        }
        return new ContentCachingInputStream(this.cachedBody);
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (this.passthrough) {
            return super.getRequest().getReader();
        }
        return new BufferedReader(new InputStreamReader(getInputStream(), this.charset));
    }

    private ServletInputStream readLimited(ServletInputStream rawInputStream, int maxCacheBytes)
        throws IOException {
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        long totalRead = 0L;
        while (true) {
            int maxToRead = (int) Math.min(buffer.length, (long) maxCacheBytes - totalRead + 1L);
            int bytesRead = rawInputStream.read(buffer, 0, maxToRead);
            if (bytesRead == -1) {
                return null;
            }
            this.cachedContent.write(buffer, 0, bytesRead);
            totalRead += bytesRead;
            if (totalRead > maxCacheBytes) {
                byte[] prefix = this.cachedContent.toByteArrayUnsafe();
                this.cachedContent.reset();
                return new PassthroughServletInputStream(
                    new SequenceInputStream(new ByteArrayInputStream(prefix), rawInputStream));
            }
        }
    }

    private void writeRequestParametersToCachedContent() {
        try {
            if (this.cachedContent.size() == 0) {
                Map<String, String[]> form = super.getParameterMap();
                if (form == null || form.isEmpty()) {
                    return;
                }
                boolean firstEntry = true;
                for (Map.Entry<String, String[]> entry : form.entrySet()) {
                    if (entry.getKey() == null) {
                        continue;
                    }
                    if (!firstEntry) {
                        this.cachedContent.write('&');
                    }
                    writeFormParameter(entry.getKey(), entry.getValue());
                    firstEntry = false;
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write request parameters to cached content",
                ex);
        }
    }

    /**
     * 将单个表单参数（name=value1&name=value2...）写入缓存
     *
     * @param name   参数名
     * @param values 参数值数组
     */
    private void writeFormParameter(String name, String[] values) throws IOException {
        byte[] encodedName = URLEncoder.encode(name, this.charset).getBytes(StandardCharsets.UTF_8);
        if (values == null || values.length == 0) {
            this.cachedContent.write(encodedName);
            this.cachedContent.write('=');
            return;
        }
        boolean written = false;
        for (String value : values) {
            if (value == null) {
                continue;
            }
            if (written) {
                this.cachedContent.write('&');
            }
            this.cachedContent.write(encodedName);
            this.cachedContent.write('=');
            this.cachedContent.write(URLEncoder.encode(value, this.charset)
                .getBytes(StandardCharsets.UTF_8));
            written = true;
        }
        if (!written) {
            this.cachedContent.write(encodedName);
            this.cachedContent.write('=');
        }
    }

    private static boolean shouldSkipCaching(HttpServletRequest request, long contentLength,
        int maxCacheBytes) {
        return maxCacheBytes == 0 || contentLength > maxCacheBytes
            || ServletUtils.isMultipart(request) || isOctetStream(request.getContentType());
    }

    private static boolean isOctetStream(String contentType) {
        if (contentType == null) {
            return false;
        }
        int semicolonIndex = contentType.indexOf(';');
        String mediaType = (semicolonIndex >= 0
            ? contentType.substring(0, semicolonIndex)
            : contentType).trim().toLowerCase(Locale.ROOT);
        return MediaType.APPLICATION_OCTET_STREAM_VALUE.equals(mediaType);
    }

    private static Charset resolveCharset(String encoding) {
        if (encoding == null || encoding.isEmpty()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding);
        } catch (IllegalArgumentException ignored) {
            return StandardCharsets.UTF_8;
        }
    }

    @Override
    public String getCharacterEncoding() {
        return this.characterEncoding;
    }

    /**
     * 获取缓存的请求体内容
     *
     * @return 缓存的请求体；请求体未缓存（超限、禁用缓存或二进制透传）时返回 {@code null}
     */
    public String getContentAsString() {
        return this.cachedBody == null ? null : this.cachedContent.toString(this.charset);
    }

    public FastByteArrayOutputStream getCachedContent() {
        return cachedContent;
    }

    /**
     * Body 缓存的 ServletInputStream 实现
     */
    private static class ContentCachingInputStream extends ServletInputStream {

        private final InputStream delegate;

        ContentCachingInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public boolean isFinished() {
            try {
                return this.delegate.available() == 0;
            } catch (IOException ex) {
                return true;
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int read() throws IOException {
            return this.delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return this.delegate.read(b, off, len);
        }

        @Override
        public int read(byte[] b) throws IOException {
            return this.delegate.read(b);
        }

        @Override
        public long skip(long n) throws IOException {
            return this.delegate.skip(n);
        }

        @Override
        public int available() throws IOException {
            return this.delegate.available();
        }

        @Override
        public void close() throws IOException {
            this.delegate.close();
        }

        @Override
        public synchronized void mark(int readlimit) {
            this.delegate.mark(readlimit);
        }

        @Override
        public synchronized void reset() throws IOException {
            this.delegate.reset();
        }

        @Override
        public boolean markSupported() {
            return this.delegate.markSupported();
        }
    }

    /**
     * 未知长度请求超限后的无损透传流
     */
    private static class PassthroughServletInputStream extends ServletInputStream {

        private final InputStream delegate;
        private boolean finished;

        PassthroughServletInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isFinished() {
            return this.finished;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int read() throws IOException {
            int value = this.delegate.read();
            if (value == -1) {
                this.finished = true;
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = this.delegate.read(b, off, len);
            if (count == -1) {
                this.finished = true;
            }
            return count;
        }

        @Override
        public int read(byte[] b) throws IOException {
            return read(b, 0, b.length);
        }

        @Override
        public long skip(long n) throws IOException {
            return this.delegate.skip(n);
        }

        @Override
        public int available() throws IOException {
            return this.delegate.available();
        }

        @Override
        public void close() throws IOException {
            this.delegate.close();
        }
    }
}
