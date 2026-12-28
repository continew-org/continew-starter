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
import org.springframework.util.StreamUtils;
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
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可重复读取请求体的包装器
 * <p>
 * 支持文件流及超大请求直接透传，非文件小请求可重复读取。虽然这里可以多次读取流里面的数据，
 * 但是建议还是调用 {@code getContentAsString()} / {@code getCachedContent()} 方法，
 * 已经把内容缓存在内存中了。
 * 透传请求体（multipart、跳过缓存或超限透传）只可读取一次，重复调用 {@code getInputStream()}
 * 或 {@code getReader()} 会抛出 {@link IllegalStateException}；未缓存时
 * {@code getContentAsString()} 返回 {@code null}。
 * </p>
 * <p>
 * 表单请求（{@code application/x-www-form-urlencoded}）需要同时保证正文可重复读取与参数可用：
 * 无界与严格模式已知 Content-Length 请求按容器解析后的参数序列化缓存；严格模式未知长度请求与软模式
 * 已知长度请求按原始正文有界缓存并由包装器自行解析参数（查询参数与正文参数合并，覆写
 * {@code getParameter*}）；软模式未知 Content-Length 请求跳过缓存且不读取原始流，交由容器完成参数解析。
 * 软模式已知 Content-Length 不超过上限但实际流超限时抛出 {@link RequestBodySizeExceededException}，
 * 避免已消费原始流后参数静默丢失。
 * </p>
 *
 * @author Jasmine
 * @author Charles7c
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
     * 缓存上限溢出策略
     *
     * @since 3.1.0
     */
    public enum OverflowPolicy {

        /**
         * 严格模式：超出上限立即抛出 {@link RequestBodySizeExceededException}
         */
        REJECT,

        /**
         * 软模式：超出上限不缓存，完整透传原始请求体
         */
        PASSTHROUGH
    }

    /**
     * 缓存内容（未缓存时为空）
     */
    private final FastByteArrayOutputStream cachedContent;

    /**
     * 完整缓存的请求体字节（未缓存时为 {@code null}）
     */
    private final byte[] cachedBody;

    /**
     * 是否跳过缓存并直接透传底层请求流
     */
    private final boolean passthrough;

    /**
     * 未知长度请求超限时用于无损透传的组合流
     */
    private final ServletInputStream passthroughInputStream;

    /**
     * 是否已获取透传输入流
     */
    private boolean passthroughInputStreamObtained;

    /**
     * 是否已获取透传读取器
     */
    private boolean passthroughReaderObtained;

    /**
     * 自行解析的表单参数（查询参数与已缓存正文参数合并），未接管容器参数解析时为 {@code null}
     */
    private final Map<String, String[]> formParameters;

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
        this(request, OverflowPolicy.REJECT, -1L);
    }

    /**
     * 构造包装器并按 {@code maxBytes} 有界缓存请求体
     *
     * <p>启用严格模式：拷贝请求体时累计超过 {@code maxBytes} 立即终止并抛出
     * {@link RequestBodySizeExceededException}，不等待流读完；已知 Content-Length 超限时在读取前即抛出。
     * 用于在无 Content-Length（如 chunked 传输）时限制内存占用；{@code maxBytes} 为负时与单参构造等价（无界）。
     * multipart 请求不拷贝请求体，不受该上限约束。</p>
     *
     * @param request  the {@link HttpServletRequest} to be wrapped.
     * @param maxBytes 请求体缓存大小上限（字节），负数表示无界
     * @throws RequestBodySizeExceededException 请求体超过上限
     * @throws IllegalArgumentException         if the request is null
     * @since 3.1.0
     */
    public RepeatReadRequestWrapper(HttpServletRequest request, long maxBytes) throws IOException {
        this(request, OverflowPolicy.REJECT, maxBytes < 0 ? -1L : maxBytes);
    }

    /**
     * 构造带缓存上限与溢出策略的包装器
     *
     * <p>{@link OverflowPolicy#REJECT} 为严格模式，超限抛出
     * {@link RequestBodySizeExceededException}，已知 Content-Length 的表单请求按容器解析后的参数
     * 重新编码缓存，未知长度的表单请求按原始正文有界缓存并自行解析参数；
     * {@link OverflowPolicy#PASSTHROUGH} 为软模式，已知 Content-Length 超限、未知长度读取超限、
     * multipart、octet-stream 或上限为 0 时不缓存，完整透传原始请求体；已知长度不超过上限的表单请求
     * 按原始正文有界缓存并自行解析参数，未知 Content-Length 的表单请求跳过缓存且不读取原始流，
     * 保留容器参数解析语义。两种模式均跳过多文件上传请求；严格模式仍缓存 octet-stream 请求体。</p>
     *
     * @param request       请求对象
     * @param maxCacheBytes 请求体缓存大小上限（字节），{@code 0} 表示不缓存
     * @param policy        溢出策略
     * @throws RequestBodySizeExceededException 严格模式下请求体超过上限
     * @throws IllegalArgumentException         请求对象为空、上限为负或策略为空
     * @since 3.1.0
     */
    public RepeatReadRequestWrapper(HttpServletRequest request, long maxCacheBytes,
        OverflowPolicy policy) throws IOException {
        this(request, requireNonNull(policy), requireNonNegative(maxCacheBytes));
    }

    @SuppressWarnings("java:S2095")
    private RepeatReadRequestWrapper(HttpServletRequest request, OverflowPolicy policy,
        long maxCacheBytes) throws IOException {
        super(requireRequest(request));
        this.charset = resolveCharset(request.getCharacterEncoding());
        this.characterEncoding = this.charset.name();
        long contentLength = super.getRequest().getContentLengthLong();
        int initialCapacity = contentLength > 0
            ? (int) Math.min(contentLength, MAX_INITIAL_BUFFER_SIZE)
            : 256;
        // 缓存缓冲区由字段持有并对外暴露，生命周期覆盖整个请求，不随构造结束关闭
        FastByteArrayOutputStream cache = new FastByteArrayOutputStream(initialCapacity);
        CachedBody cached = this.readBody(request, cache, contentLength, maxCacheBytes, policy);
        this.cachedContent = cache;
        this.cachedBody = cached.body();
        this.passthrough = cached.passthrough();
        this.passthroughInputStream = cached.overflowStream();
        this.formParameters = cached.formBody() ? this.parseFormParameters(cached.body()) : null;
    }

    private CachedBody readBody(HttpServletRequest request, FastByteArrayOutputStream cache,
        long contentLength, long maxCacheBytes, OverflowPolicy policy) throws IOException {
        if (ServletUtils.isMultipart(request)) {
            return CachedBody.skipped();
        }
        if (maxCacheBytes < 0) {
            return this.cacheUnboundedBody(request, cache);
        }
        if (shouldSkipSoftCaching(request, contentLength, maxCacheBytes, policy)) {
            return CachedBody.skipped();
        }
        return this.cacheBoundedBody(request, cache, contentLength, maxCacheBytes, policy);
    }

    private CachedBody cacheUnboundedBody(HttpServletRequest request,
        FastByteArrayOutputStream cache) throws IOException {
        if (ServletUtils.isForm(request)) {
            this.writeRequestParametersToCachedContent(cache, -1L);
        } else {
            StreamUtils.copy(request.getInputStream(), cache);
        }
        return CachedBody.cached(cache.toByteArray());
    }

    private CachedBody cacheBoundedBody(HttpServletRequest request,
        FastByteArrayOutputStream cache, long contentLength, long maxCacheBytes,
        OverflowPolicy policy) throws IOException {
        boolean soft = policy == OverflowPolicy.PASSTHROUGH;
        if (!soft && contentLength > maxCacheBytes) {
            throw new RequestBodySizeExceededException(maxCacheBytes);
        }
        if (ServletUtils.isForm(request)) {
            if (!soft && contentLength >= 0) {
                return this.cacheStrictFormParameters(cache, maxCacheBytes);
            }
            return this.cacheRawFormBody(request, cache, maxCacheBytes);
        }
        if (soft) {
            return this.cacheSoftBody(request, cache, maxCacheBytes);
        }
        this.copyBodyWithStrictLimit(request.getInputStream(), cache, maxCacheBytes);
        return CachedBody.cached(cache.toByteArray());
    }

    private CachedBody cacheStrictFormParameters(FastByteArrayOutputStream cache,
        long maxCacheBytes) throws IOException {
        if (!this.writeRequestParametersToCachedContent(cache, maxCacheBytes)) {
            cache.reset();
            throw new RequestBodySizeExceededException(maxCacheBytes);
        }
        return CachedBody.cached(cache.toByteArray());
    }

    /**
     * 按原始正文有界读取表单请求体，超限立即抛出
     * <p>
     * 读取原始流后容器会跳过正文参数解析，因此完整缓存的正文改由包装器自行解析参数。
     * </p>
     *
     * @param request       请求对象
     * @param cache         缓存目标
     * @param maxCacheBytes 缓存大小上限
     * @return 原始正文已完整缓存的结果
     * @throws IOException                      读取失败
     * @throws RequestBodySizeExceededException 请求体超过上限
     */
    private CachedBody cacheRawFormBody(HttpServletRequest request,
        FastByteArrayOutputStream cache, long maxCacheBytes) throws IOException {
        this.copyBodyWithStrictLimit(request.getInputStream(), cache, maxCacheBytes);
        return CachedBody.formCached(cache.toByteArray());
    }

    private CachedBody cacheSoftBody(HttpServletRequest request,
        FastByteArrayOutputStream cache, long maxCacheBytes) throws IOException {
        ServletInputStream overflowStream = this.copyBodyWithSoftLimit(request.getInputStream(),
            cache, maxCacheBytes);
        if (overflowStream == null) {
            return CachedBody.cached(cache.toByteArray());
        }
        cache.reset();
        return CachedBody.overflow(overflowStream);
    }

    private static boolean shouldSkipSoftCaching(HttpServletRequest request, long contentLength,
        long maxCacheBytes, OverflowPolicy policy) {
        if (policy != OverflowPolicy.PASSTHROUGH) {
            return false;
        }
        if (maxCacheBytes == 0 || contentLength > maxCacheBytes
            || isOctetStream(request.getContentType())) {
            return true;
        }
        // 未知长度表单提前读取原始流会令容器跳过正文参数解析，跳过缓存以保留参数语义
        return contentLength < 0 && ServletUtils.isForm(request);
    }

    /**
     * 按软模式有界读取请求体：未超限时写入缓存并返回 {@code null}；超限时保留已读前缀并拼接剩余原始流返回
     *
     * @param in            原始请求输入流
     * @param cache         缓存目标
     * @param maxCacheBytes 缓存大小上限
     * @return 超限时的完整透传流；未超限时为 {@code null}
     * @throws IOException 读取失败
     */
    private ServletInputStream copyBodyWithSoftLimit(InputStream in,
        FastByteArrayOutputStream cache,
        long maxCacheBytes) throws IOException {
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        long total = 0L;
        while (true) {
            long remaining = maxCacheBytes - total;
            int toRead = (int) Math.min(buffer.length,
                remaining < buffer.length - 1L ? remaining + 1L : buffer.length);
            int read = in.read(buffer, 0, toRead);
            if (read == -1) {
                return null;
            }
            if (read == 0) {
                continue;
            }
            cache.write(buffer, 0, read);
            total += read;
            if (total > maxCacheBytes) {
                // 前缀必须复制为精确长度字节数组，避免底层缓冲容量尾部污染透传流
                byte[] prefix = cache.toByteArray();
                return new PassthroughServletInputStream(new SequenceInputStream(
                    new ByteArrayInputStream(prefix), in));
            }
        }
    }

    /**
     * 按严格模式有界读取请求体：累计超过上限立即抛出
     *
     * @param in            原始请求输入流
     * @param cache         缓存目标
     * @param maxCacheBytes 缓存大小上限
     * @throws IOException                     读取失败
     * @throws RequestBodySizeExceededException 请求体超过上限
     */
    private void copyBodyWithStrictLimit(InputStream in, FastByteArrayOutputStream cache,
        long maxCacheBytes) throws IOException {
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        long total = 0L;
        while (true) {
            long remaining = maxCacheBytes - total;
            int toRead = (int) Math.min(buffer.length,
                remaining < buffer.length - 1L ? remaining + 1L : buffer.length);
            int read = in.read(buffer, 0, toRead);
            if (read == -1) {
                return;
            }
            if (read == 0) {
                continue;
            }
            if (read > remaining) {
                throw new RequestBodySizeExceededException(maxCacheBytes);
            }
            cache.write(buffer, 0, read);
            total += read;
        }
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        if (this.isPassthrough()) {
            if (this.passthroughReaderObtained) {
                throw new IllegalStateException(
                    "getReader() has already been called for this passthrough request");
            }
            if (this.passthroughInputStreamObtained) {
                throw new IllegalStateException(
                    "Passthrough request body can only be read once");
            }
            this.passthroughInputStreamObtained = true;
            return this.passthrough ? super.getRequest().getInputStream()
                : this.passthroughInputStream;
        }
        return new ContentCachingInputStream(this.cachedBody);
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (this.isPassthrough()) {
            if (this.passthroughInputStreamObtained) {
                throw new IllegalStateException(
                    "getInputStream() has already been called for this passthrough request");
            }
            if (this.passthroughReaderObtained) {
                throw new IllegalStateException(
                    "Passthrough request body can only be read once");
            }
            this.passthroughReaderObtained = true;
            return new BufferedReader(new InputStreamReader(this.passthrough
                ? super.getRequest().getInputStream()
                : this.passthroughInputStream, this.charset));
        }
        return new BufferedReader(new InputStreamReader(getInputStream(), this.charset));
    }

    private boolean isPassthrough() {
        return this.passthrough || this.passthroughInputStream != null;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return this.formParameters != null ? this.formParameters : super.getParameterMap();
    }

    @Override
    public String getParameter(String name) {
        if (this.formParameters == null) {
            return super.getParameter(name);
        }
        String[] values = this.formParameters.get(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    @Override
    public String[] getParameterValues(String name) {
        if (this.formParameters == null) {
            return super.getParameterValues(name);
        }
        String[] values = this.formParameters.get(name);
        return values == null ? null : values.clone();
    }

    @Override
    public Enumeration<String> getParameterNames() {
        if (this.formParameters == null) {
            return super.getParameterNames();
        }
        return Collections.enumeration(this.formParameters.keySet());
    }

    /**
     * 合并容器解析的查询参数与自行解析的正文参数
     *
     * @param body 已完整缓存的表单原始正文
     * @return 不可变参数 Map
     */
    private Map<String, String[]> parseFormParameters(byte[] body) {
        Map<String, String[]> parameters = new LinkedHashMap<>();
        Map<String, String[]> containerParameters = super.getParameterMap();
        if (containerParameters != null) {
            for (Map.Entry<String, String[]> entry : containerParameters.entrySet()) {
                String name = entry.getKey();
                String[] values = entry.getValue();
                if (name != null && values != null) {
                    parameters.put(name, values.clone());
                }
            }
        }
        this.appendFormBodyParameters(parameters, new String(body, this.charset));
        return Collections.unmodifiableMap(parameters);
    }

    private void appendFormBodyParameters(Map<String, String[]> parameters, String formBody) {
        int start = 0;
        int length = formBody.length();
        while (start < length) {
            int separator = formBody.indexOf('&', start);
            int end = separator < 0 ? length : separator;
            if (end > start) {
                this.appendFormParameter(parameters, formBody.substring(start, end));
            }
            start = end + 1;
        }
    }

    private void appendFormParameter(Map<String, String[]> parameters, String segment) {
        int separator = segment.indexOf('=');
        String name = this.decodeFormComponent(separator < 0 ? segment
            : segment.substring(0, separator));
        String value = separator < 0 ? ""
            : this.decodeFormComponent(segment.substring(separator + 1));
        String[] existing = parameters.get(name);
        if (existing == null) {
            parameters.put(name, new String[] {value});
            return;
        }
        String[] merged = Arrays.copyOf(existing, existing.length + 1);
        merged[existing.length] = value;
        parameters.put(name, merged);
    }

    private String decodeFormComponent(String value) {
        try {
            return URLDecoder.decode(value, this.charset);
        } catch (IllegalArgumentException ignored) {
            return value;
        }
    }

    /**
     * 将表单参数序列化写入缓存，受 {@code maxCacheBytes} 约束
     *
     * @param cache         缓存目标
     * @param maxCacheBytes 缓存大小上限，负数表示无界
     * @return 序列化结果是否完整写入缓存
     * @throws IOException 编码或写入失败
     */
    private boolean writeRequestParametersToCachedContent(FastByteArrayOutputStream cache,
        long maxCacheBytes) throws IOException {
        Map<String, String[]> form = super.getParameterMap();
        if (form == null || form.isEmpty()) {
            return true;
        }
        if (maxCacheBytes >= 0 && formSizeExceedsLimit(form, maxCacheBytes)) {
            return false;
        }
        boolean firstSegment = true;
        for (Map.Entry<String, String[]> entry : form.entrySet()) {
            int written = writeFormEntry(cache, entry, firstSegment, maxCacheBytes);
            if (written < 0) {
                return false;
            }
            firstSegment = firstSegment && written == 0;
        }
        return true;
    }

    private int writeFormEntry(FastByteArrayOutputStream cache, Map.Entry<String, String[]> entry,
        boolean firstSegment, long maxCacheBytes) throws IOException {
        String name = entry.getKey();
        if (name == null) {
            return 0;
        }
        int written = 0;
        String[] values = entry.getValue();
        if (values != null) {
            for (String value : values) {
                if (value == null) {
                    continue;
                }
                if (!writeFormSegment(cache, name, value, firstSegment && written == 0,
                    maxCacheBytes)) {
                    return -1;
                }
                written++;
            }
        }
        if (written == 0) {
            return writeFormSegment(cache, name, "", firstSegment, maxCacheBytes) ? 1 : -1;
        }
        return written;
    }

    /**
     * 预检表单序列化后的总长度是否超过上限（不构造完整编码串）
     *
     * @param form          表单参数
     * @param maxCacheBytes 缓存大小上限
     * @return 超过上限返回 {@code true}
     */
    private boolean formSizeExceedsLimit(Map<String, String[]> form, long maxCacheBytes) {
        long total = 0L;
        boolean firstSegment = true;
        for (Map.Entry<String, String[]> entry : form.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            total = addEntryLength(total, firstSegment, entry, maxCacheBytes);
            if (total > maxCacheBytes) {
                return true;
            }
            firstSegment = false;
        }
        return false;
    }

    private long addEntryLength(long total, boolean firstSegment,
        Map.Entry<String, String[]> entry, long maxCacheBytes) {
        String name = entry.getKey();
        long length = total;
        boolean first = firstSegment;
        boolean emitted = false;
        String[] values = entry.getValue();
        if (values != null) {
            for (String value : values) {
                if (value == null) {
                    continue;
                }
                length = addSegmentLength(length, first, name, value, maxCacheBytes);
                if (length > maxCacheBytes) {
                    return length;
                }
                first = false;
                emitted = true;
            }
        }
        if (!emitted) {
            return addSegmentLength(length, first, name, "", maxCacheBytes);
        }
        return length;
    }

    private long addSegmentLength(long total, boolean firstSegment, String name, String value,
        long maxCacheBytes) {
        long length = total;
        if (!firstSegment) {
            length += 1L;
        }
        long remaining = maxCacheBytes - length;
        long nameLength = encodedLength(name, this.charset, remaining);
        if (nameLength > remaining) {
            return maxCacheBytes + 1L;
        }
        length += nameLength;
        remaining = maxCacheBytes - length;
        if (remaining < 1L) {
            return maxCacheBytes + 1L;
        }
        length += 1L;
        remaining = maxCacheBytes - length;
        long valueLength = encodedLength(value, this.charset, remaining);
        if (valueLength > remaining) {
            return maxCacheBytes + 1L;
        }
        return length + valueLength;
    }

    private boolean writeFormSegment(FastByteArrayOutputStream cache, String name, String value,
        boolean firstSegment, long maxCacheBytes) throws IOException {
        byte[] nameBytes = URLEncoder.encode(name, this.charset)
            .getBytes(StandardCharsets.UTF_8);
        byte[] valueBytes = URLEncoder.encode(value, this.charset)
            .getBytes(StandardCharsets.UTF_8);
        long needed = nameBytes.length + 1L + valueBytes.length
            + (firstSegment ? 0L : 1L);
        if (maxCacheBytes >= 0 && cache.size() + needed > maxCacheBytes) {
            return false;
        }
        if (!firstSegment) {
            cache.write('&');
        }
        cache.write(nameBytes);
        cache.write('=');
        cache.write(valueBytes);
        return true;
    }

    /**
     * 计算字符串经 URL 编码后的长度，超过 {@code limit} 时提前返回
     *
     * @param value   原始字符串
     * @param charset 字符集
     * @param limit   长度上限（负数表示不限制）
     * @return 编码后长度，超过上限时返回大于上限的值
     */
    private static long encodedLength(String value, Charset charset, long limit) {
        EncodedLengthCounter counter = new EncodedLengthCounter(charset);
        int index = 0;
        int valueLength = value.length();
        while (index < valueLength) {
            char ch = value.charAt(index);
            if (ch < 0x80) {
                counter.addAscii(ch);
                index++;
            } else {
                int charCount = isSurrogatePair(value, index) ? 2 : 1;
                counter.addNonAscii(value, index, charCount);
                index += charCount;
            }
            if (limit >= 0 && counter.length > limit) {
                return counter.length;
            }
        }
        return counter.length;
    }

    private static boolean isSurrogatePair(String value, int index) {
        return Character.isHighSurrogate(value.charAt(index)) && index + 1 < value.length()
            && Character.isLowSurrogate(value.charAt(index + 1));
    }

    private static final class EncodedLengthCounter {

        private final Charset charset;

        private final CharBuffer charBuffer = CharBuffer.allocate(2);

        private final ByteBuffer byteBuffer = ByteBuffer.allocate(16);

        private CharsetEncoder encoder;

        private long length;

        EncodedLengthCounter(Charset charset) {
            this.charset = charset;
        }

        void addAscii(char ch) {
            this.length += isUrlSafeAscii(ch) || ch == ' ' ? 1L : 3L;
        }

        void addNonAscii(String value, int index, int charCount) {
            if (this.encoder == null) {
                this.encoder = this.charset.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            }
            this.charBuffer.clear();
            for (int i = 0; i < charCount; i++) {
                this.charBuffer.put(value.charAt(index + i));
            }
            this.encoder.reset();
            this.charBuffer.flip();
            this.byteBuffer.clear();
            this.encoder.encode(this.charBuffer, this.byteBuffer, false);
            if (this.charBuffer.hasRemaining()) {
                // 孤立代理项按替换字符编码，与 URLEncoder 输出长度一致
                this.encoder.encode(this.charBuffer, this.byteBuffer, true);
            }
            this.length += this.byteBuffer.position() * 3L;
        }
    }

    private static boolean isUrlSafeAscii(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
            || ch == '-' || ch == '_' || ch == '.' || ch == '*';
    }

    private static boolean isOctetStream(String contentType) {
        if (contentType == null) {
            return false;
        }
        int semicolonIndex = contentType.indexOf(';');
        String mediaType = (semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex)
            : contentType).trim();
        return MediaType.APPLICATION_OCTET_STREAM_VALUE.equalsIgnoreCase(mediaType);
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

    private static HttpServletRequest requireRequest(HttpServletRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        return request;
    }

    private static long requireNonNegative(long maxCacheBytes) {
        if (maxCacheBytes < 0) {
            throw new IllegalArgumentException("maxCacheBytes must not be negative: "
                + maxCacheBytes);
        }
        return maxCacheBytes;
    }

    private static OverflowPolicy requireNonNull(OverflowPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("policy must not be null");
        }
        return policy;
    }

    @Override
    public String getCharacterEncoding() {
        return this.characterEncoding;
    }

    /**
     * 获取缓存的请求体内容
     *
     * @return 缓存的请求体内容；multipart、跳过缓存、上限为 0 或超限透传时未缓存请求体，返回 {@code null}
     */
    public String getContentAsString() {
        return this.cachedBody == null ? null : new String(this.cachedBody, this.charset);
    }

    /**
     * 获取缓存内容
     *
     * @return 缓存内容，请求体未缓存时为空
     */
    public FastByteArrayOutputStream getCachedContent() {
        return this.cachedContent;
    }

    /**
     * 请求体是否已完整缓存
     *
     * @return 完整缓存请求体时返回 {@code true}；跳过缓存或超限透传时返回 {@code false}
     * @since 3.1.0
     */
    public boolean isBodyCached() {
        return this.cachedBody != null;
    }

    /**
     * 构造期间解析出的请求体缓存结果
     *
     * @param body           完整缓存的请求体字节
     * @param passthrough    是否跳过缓存并直接透传底层请求流
     * @param overflowStream 未知长度超限时的无损透传流
     * @param formBody       是否为需由包装器自行解析参数的表单原始正文
     */
    private record CachedBody(byte[] body, boolean passthrough,
        ServletInputStream overflowStream, boolean formBody) {

        static CachedBody cached(byte[] body) {
            return new CachedBody(body, false, null, false);
        }

        static CachedBody formCached(byte[] body) {
            return new CachedBody(body, false, null, true);
        }

        static CachedBody skipped() {
            return new CachedBody(null, true, null, false);
        }

        static CachedBody overflow(ServletInputStream overflowStream) {
            return new CachedBody(null, false, overflowStream, false);
        }
    }

    /**
     * Body 缓存的 ServletInputStream 实现
     */
    private static class ContentCachingInputStream extends ServletInputStream {

        private final ByteArrayInputStream delegate;

        ContentCachingInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public boolean isFinished() {
            return this.delegate.available() == 0;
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
            return this.read(b, 0, b.length);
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
