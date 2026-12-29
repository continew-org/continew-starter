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

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.FastByteArrayOutputStream;
import org.springframework.util.StreamUtils;
import top.continew.starter.core.util.ServletUtils;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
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
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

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
 * 已知长度请求按原始正文有界缓存，并在首次调用 {@code getParameter*} 时由包装器自行解析参数
 * （查询参数与正文参数合并，覆写 {@code getParameterMap} / {@code getParameter} /
 * {@code getParameterValues} / {@code getParameterNames}）；软模式未知 Content-Length 请求跳过缓存且
 * 不读取原始流，交由容器完成参数解析。软模式已知 Content-Length 不超过上限但实际流超限时抛出
 * {@link RequestBodySizeExceededException}，避免已消费原始流后参数静默丢失。
 * </p>
 * <p>
 * 自行解析的表单参数合计（含容器解析的查询参数）默认上限为
 * {@value #DEFAULT_MAX_FORM_PARAMETER_COUNT}，可通过四参构造调整；超限时忽略后续正文参数并记录一次
 * 告警，容器已解析的查询参数不会被截断。包装器假定构造前容器尚未解析表单正文参数：若底层为已合并
 * 正文参数的 {@code RepeatReadRequestWrapper} 则直接复用其结果；若其他上游请求已触发容器正文解析且
 * 流仍可重放，底层参数已包含正文参数，包装器无法识别而会重复追加。软模式未知 Content-Length 的表单
 * 请求下游须在读取原始流前访问 {@code getParameter*}，否则容器会跳过正文参数解析；其
 * {@code getContentAsString()} 返回 {@code null} 且不读取流。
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

    /**
     * 默认最大表单参数个数（查询参数与正文参数合计，与容器默认上限对齐）
     *
     * @since 3.1.0
     */
    public static final int DEFAULT_MAX_FORM_PARAMETER_COUNT = 1000;

    private static final Logger LOGGER = LoggerFactory.getLogger(RepeatReadRequestWrapper.class);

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
     * 是否由包装器自行解析已缓存表单正文参数
     */
    private final boolean selfParseFormBody;

    /**
     * 表单参数是否已包含正文参数（由容器序列化或包装器自行解析）
     */
    private final boolean formParametersIncludeBody;

    /**
     * 最大表单参数个数（查询参数与正文参数合计）
     */
    private final int maxFormParameterCount;

    /**
     * 已解析的表单参数（延迟解析并缓存）
     */
    private final AtomicReference<Map<String, String[]>> formParameters = new AtomicReference<>();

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
        this(request, OverflowPolicy.REJECT, -1L, DEFAULT_MAX_FORM_PARAMETER_COUNT);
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
        this(request, OverflowPolicy.REJECT, maxBytes < 0 ? -1L : maxBytes,
            DEFAULT_MAX_FORM_PARAMETER_COUNT);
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
        this(request, requireNonNull(policy), requireNonNegative(maxCacheBytes),
            DEFAULT_MAX_FORM_PARAMETER_COUNT);
    }

    /**
     * 构造带缓存上限、溢出策略与表单参数上限的包装器
     *
     * <p>表单参数上限同时约束容器解析的查询参数与包装器自行解析的正文参数；超出后忽略后续正文参数并
     * 记录一次告警，不截断容器已解析的查询参数。其余语义与
     * {@link #RepeatReadRequestWrapper(HttpServletRequest, long, OverflowPolicy)} 一致。</p>
     *
     * @param request               请求对象
     * @param maxCacheBytes         请求体缓存大小上限（字节），{@code 0} 表示不缓存
     * @param policy                溢出策略
     * @param maxFormParameterCount 表单参数最大个数，必须大于 0
     * @throws RequestBodySizeExceededException 严格模式下请求体超过上限
     * @throws IllegalArgumentException         请求对象为空、上限为负、策略为空或表单参数上限非正数
     * @since 3.1.0
     */
    public RepeatReadRequestWrapper(HttpServletRequest request, long maxCacheBytes,
        OverflowPolicy policy, int maxFormParameterCount) throws IOException {
        this(request, requireNonNull(policy), requireNonNegative(maxCacheBytes),
            requirePositive(maxFormParameterCount));
    }

    /**
     * 初始化字符集与表单参数上限，并按溢出策略读取缓存请求体
     *
     * @param request               请求对象
     * @param policy                溢出策略
     * @param maxCacheBytes         缓存大小上限
     * @param maxFormParameterCount 表单参数最大个数
     * @throws IOException           读取请求体失败
     */
    @SuppressWarnings("java:S2095")
    private RepeatReadRequestWrapper(HttpServletRequest request, OverflowPolicy policy,
        long maxCacheBytes, int maxFormParameterCount) throws IOException {
        super(requireRequest(request));
        this.charset = resolveCharset(request.getCharacterEncoding());
        this.characterEncoding = this.charset.name();
        this.maxFormParameterCount = maxFormParameterCount;
        long contentLength = super.getRequest().getContentLengthLong();
        int initialCapacity = contentLength > 0
            ? (int) Math.min(contentLength, MAX_INITIAL_BUFFER_SIZE)
            : 256;
        // 缓存缓冲区由字段持有并对外暴露，生命周期覆盖整个请求，不随构造结束关闭
        FastByteArrayOutputStream cache = new FastByteArrayOutputStream(initialCapacity);
        CachedBody cached = this.readBody(request, cache, contentLength, maxCacheBytes, policy);
        this.cachedContent = cache;
        this.cachedBody = cached.body;
        this.passthrough = cached.passthrough;
        this.passthroughInputStream = cached.overflowStream;
        this.selfParseFormBody = cached.formBody && !hasUpstreamFormParameters(request);
        this.formParametersIncludeBody = cached.formBody || cached.containerFormParameters;
    }

    /**
     * 根据内容类型、缓存上限与溢出策略读取并缓存请求体
     *
     * @param request       请求对象
     * @param cache         缓存目标
     * @param contentLength 请求体长度
     * @param maxCacheBytes 缓存大小上限
     * @param policy        溢出策略
     * @return 请求体缓存结果
     * @throws IOException   读取失败
     */
    private CachedBody readBody(@NonNull HttpServletRequest request,
        FastByteArrayOutputStream cache,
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

    /**
     * 无界缓存请求体，表单请求缓存序列化后的参数
     *
     * @param request     请求对象
     * @param cache       缓存目标
     * @return 请求体缓存结果
     * @throws IOException 读取失败
     */
    private CachedBody cacheUnboundedBody(@NonNull HttpServletRequest request,
        FastByteArrayOutputStream cache) throws IOException {
        if (ServletUtils.isForm(request)) {
            this.writeRequestParametersToCachedContent(cache, -1L);
            return CachedBody.containerFormCached(cache.toByteArray());
        }
        StreamUtils.copy(request.getInputStream(), cache);
        return CachedBody.cached(cache.toByteArray());
    }

    /**
     * 有界缓存请求体，按严格或软模式处理超限
     *
     * @param request                          请求对象
     * @param cache                            缓存目标
     * @param contentLength                    请求体长度
     * @param maxCacheBytes                    缓存大小上限
     * @param policy                           溢出策略
     * @return 请求体缓存结果
     * @throws IOException                      读取失败
     * @throws RequestBodySizeExceededException 严格模式下请求体超过上限
     */
    private CachedBody cacheBoundedBody(@NonNull HttpServletRequest request,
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

    /**
     * 严格模式下缓存序列化后的表单参数，超过上限时抛出异常
     *
     * @param cache                            缓存目标
     * @param maxCacheBytes                    缓存大小上限
     * @return 请求体缓存结果
     * @throws IOException                      序列化或写入失败
     * @throws RequestBodySizeExceededException 表单参数超过上限
     */
    private CachedBody cacheStrictFormParameters(FastByteArrayOutputStream cache,
        long maxCacheBytes) throws IOException {
        if (!this.writeRequestParametersToCachedContent(cache, maxCacheBytes)) {
            cache.reset();
            throw new RequestBodySizeExceededException(maxCacheBytes);
        }
        return CachedBody.containerFormCached(cache.toByteArray());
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
    private CachedBody cacheRawFormBody(@NonNull HttpServletRequest request,
        FastByteArrayOutputStream cache, long maxCacheBytes) throws IOException {
        this.copyBodyWithStrictLimit(request.getInputStream(), cache, maxCacheBytes);
        return CachedBody.formCached(cache.toByteArray());
    }

    /**
     * 软模式下读取请求体，未超限时缓存，超限时返回拼接剩余数据的透传结果
     *
     * @param request       请求对象
     * @param cache         缓存目标
     * @param maxCacheBytes 缓存大小上限
     * @return 请求体缓存结果
     * @throws IOException   读取失败
     */
    private CachedBody cacheSoftBody(@NonNull HttpServletRequest request,
        FastByteArrayOutputStream cache, long maxCacheBytes) throws IOException {
        ServletInputStream overflowStream = this.copyBodyWithSoftLimit(request.getInputStream(),
            cache, maxCacheBytes);
        if (overflowStream == null) {
            return CachedBody.cached(cache.toByteArray());
        }
        cache.reset();
        return CachedBody.overflow(overflowStream);
    }

    /**
     * 判断软模式下是否应跳过请求体缓存
     *
     * @param request       请求对象
     * @param contentLength 请求体长度
     * @param maxCacheBytes 缓存大小上限
     * @param policy        溢出策略
     * @return 是否跳过缓存
     */
    private static boolean shouldSkipSoftCaching(@NonNull HttpServletRequest request,
        long contentLength,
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

    /**
     * 判断请求是否处于超限或跳过缓存的透传模式
     *
     * @return 是否为透传模式
     */
    private boolean isPassthrough() {
        return this.passthrough || this.passthroughInputStream != null;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        if (!this.selfParseFormBody) {
            return super.getParameterMap();
        }
        Map<String, String[]> parameters = this.parseFormParametersOnce();
        Map<String, String[]> copy = LinkedHashMap.newLinkedHashMap(parameters.size());
        for (Map.Entry<String, String[]> entry : parameters.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(copy);
    }

    @Override
    public String getParameter(String name) {
        if (!this.selfParseFormBody) {
            return super.getParameter(name);
        }
        String[] values = this.parseFormParametersOnce().get(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    @Override
    public String[] getParameterValues(String name) {
        if (!this.selfParseFormBody) {
            return super.getParameterValues(name);
        }
        String[] values = this.parseFormParametersOnce().get(name);
        return values == null ? null : values.clone();
    }

    @Override
    public Enumeration<String> getParameterNames() {
        if (!this.selfParseFormBody) {
            return super.getParameterNames();
        }
        return Collections.enumeration(this.parseFormParametersOnce().keySet());
    }

    /**
     * 延迟解析并缓存自行解析的表单参数
     *
     * <p>构造期已消费原始请求流，容器据此跳过正文参数解析，此处调用 {@code super.getParameterMap()}
     * 仅获取容器解析的查询参数。</p>
     *
     * @return 不可变参数 Map（数组不经外部暴露）
     */
    private Map<String, String[]> parseFormParametersOnce() {
        Map<String, String[]> parameters = this.formParameters.get();
        if (parameters == null) {
            synchronized (this) {
                parameters = this.formParameters.get();
                if (parameters == null) {
                    parameters = this.parseFormParameters();
                    this.formParameters.set(parameters);
                }
            }
        }
        return parameters;
    }

    /**
     * 合并容器查询参数与缓存的表单正文参数
     *
     * @return 不可变参数 Map
     */
    private Map<String, String[]> parseFormParameters() {
        FormParameterCollector collector = new FormParameterCollector(this.charset,
            this.maxFormParameterCount);
        collector.addContainerParameters(super.getParameterMap());
        collector.addFormBody(new String(this.cachedBody, this.charset));
        if (collector.isTruncated()) {
            LOGGER.warn(
                "Form parameter count exceeds limit ({}), remaining body parameters ignored",
                this.maxFormParameterCount);
        }
        return collector.freeze();
    }

    /**
     * 判断请求链上游是否已有包装器包含表单正文参数
     *
     * @param request 请求对象
     * @return 上游是否已包含表单正文参数
     */
    private static boolean hasUpstreamFormParameters(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            if (current instanceof RepeatReadRequestWrapper repeat
                && repeat.formParametersIncludeBody) {
                return true;
            }
            current = wrapper.getRequest();
        }
        return false;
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

    /**
     * 将单个表单参数项序列化写入缓存
     *
     * @param cache         缓存目标
     * @param entry         表单参数项
     * @param firstSegment  是否为首个写入段
     * @param maxCacheBytes 缓存大小上限
     * @return 写入的段数，超过上限时返回 -1
     * @throws IOException   编码或写入失败
     */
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

    /**
     * 累加单个表单参数项编码后的长度，超过上限时返回超限值
     *
     * @param total         已累计长度
     * @param firstSegment  是否为首个写入段
     * @param entry         表单参数项
     * @param maxCacheBytes 缓存大小上限
     * @return 累加后的长度
     */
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

    /**
     * 累加单个 name=value 段编码后的长度，超过上限时返回超限值
     *
     * @param total         已累计长度
     * @param firstSegment  是否为首个写入段
     * @param name          参数名
     * @param value         参数值
     * @param maxCacheBytes 缓存大小上限
     * @return 累加后的长度
     */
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

    /**
     * 将单个 name=value 段经 URL 编码后写入缓存
     *
     * @param cache         缓存目标
     * @param name          参数名
     * @param value         参数值
     * @param firstSegment  是否为首个写入段
     * @param maxCacheBytes 缓存大小上限
     * @return 是否成功写入
     * @throws IOException   编码或写入失败
     */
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
     * <p>按 {@link URLEncoder#encode(String, Charset)} 的分段规则统计：连续需要编码的字符作为同一段
     * 按字符集编码（stateful 字符集在段首只写一次 BOM 或状态头），其余字符直接计 1 个字符长度。</p>
     *
     * @param value   原始字符串
     * @param charset 字符集
     * @param limit   长度上限（负数表示不限制）
     * @return 编码后长度，超过上限时返回大于上限的值
     */
    private static long encodedLength(String value, Charset charset, long limit) {
        EncodedLengthCounter counter = new EncodedLengthCounter(charset, limit);
        int index = 0;
        int valueLength = value.length();
        while (index < valueLength) {
            if (isDirectFormChar(value.charAt(index))) {
                counter.addDirect();
                index++;
            } else {
                int chunkStart = index;
                while (index < valueLength && !isDirectFormChar(value.charAt(index))) {
                    index++;
                }
                counter.addEncodedRange(value, chunkStart, index);
            }
            if (counter.exceedsLimit()) {
                return counter.length;
            }
        }
        return counter.length;
    }

    /**
     * 判断字符是否为 URL 编码后可直接保留的字符
     *
     * @param ch 字符
     * @return 是否可直接保留
     */
    private static boolean isDirectFormChar(char ch) {
        return ch == ' ' || ch < 0x80 && isUrlSafeAscii(ch);
    }

    /**
     * 判断 ASCII 字符是否无需 URL 编码
     *
     * @param ch 字符
     * @return 是否为 URL 安全字符
     */
    private static boolean isUrlSafeAscii(char ch) {
        return ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9'
            || ch == '-' || ch == '_' || ch == '.' || ch == '*';
    }

    private static final class EncodedLengthCounter {

        private final Charset charset;

        private final long limit;

        private final ByteBuffer byteBuffer = ByteBuffer.allocate(64);

        private CharsetEncoder encoder;

        private long length;

        /**
         * 使用字符集与长度上限创建编码长度计数器
         *
         * @param charset 字符集
         * @param limit   长度上限（负数表示不限制）
         */
        EncodedLengthCounter(Charset charset, long limit) {
            this.charset = charset;
            this.limit = limit;
        }

        /**
         * 累加一个无需编码的字符长度
         */
        void addDirect() {
            this.length += 1L;
        }

        /**
         * 统计区间内需要编码的字符编码为 URL 编码后的长度
         *
         * @param value 原始字符串
         * @param start 起始下标
         * @param end   结束下标
         */
        void addEncodedRange(String value, int start, int end) {
            if (this.encoder == null) {
                this.encoder = this.charset.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            }
            this.encoder.reset();
            this.byteBuffer.clear();
            CharBuffer input = CharBuffer.wrap(value, start, end);
            if (this.encodeRange(input)) {
                this.flush();
            }
        }

        /**
         * 编码字符区间并累计产出字节数
         *
         * @param input 待编码字符缓冲
         * @return 是否正常结束编码
         */
        private boolean encodeRange(CharBuffer input) {
            boolean endOfInput = false;
            while (true) {
                int inputPosition = input.position();
                CoderResult result = this.encoder.encode(input, this.byteBuffer, endOfInput);
                boolean progressed = input.position() > inputPosition
                    || this.byteBuffer.position() > 0;
                this.collectBytes();
                if (this.exceedsLimit()) {
                    return false;
                }
                if (result.isOverflow()) {
                    if (!progressed) {
                        // 编码器无进展时终止估算，避免死循环
                        return false;
                    }
                    continue;
                }
                if (!result.isUnderflow() || endOfInput) {
                    return true;
                }
                endOfInput = true;
            }
        }

        /**
         * 冲刷编码器并累计剩余产出字节
         */
        private void flush() {
            while (true) {
                CoderResult result = this.encoder.flush(this.byteBuffer);
                boolean progressed = this.byteBuffer.position() > 0;
                this.collectBytes();
                if (this.exceedsLimit() || !result.isOverflow() || !progressed) {
                    return;
                }
            }
        }

        /**
         * 收集编码缓冲产出字节并换算为 URL 编码后长度
         */
        private void collectBytes() {
            int produced = this.byteBuffer.position();
            if (produced > 0) {
                this.length += produced * 3L;
                this.byteBuffer.clear();
            }
        }

        /**
         * 判断已统计长度是否超过上限
         *
         * @return 是否超过上限
         */
        boolean exceedsLimit() {
            return this.limit >= 0 && this.length > this.limit;
        }
    }

    /**
     * 判断 Content-Type 是否为 application/octet-stream
     *
     * @param contentType Content-Type 值
     * @return 是否为二进制流
     */
    private static boolean isOctetStream(String contentType) {
        if (contentType == null) {
            return false;
        }
        int semicolonIndex = contentType.indexOf(';');
        String mediaType = (semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex)
            : contentType).trim();
        return MediaType.APPLICATION_OCTET_STREAM_VALUE.equalsIgnoreCase(mediaType);
    }

    /**
     * 解析请求字符集，未指定或非法时回退 UTF-8
     *
     * @param encoding 字符集名称
     * @return 字符集
     */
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

    /**
     * 校验请求对象不为 {@code null}
     *
     * @param request 请求对象
     * @return 请求对象
     * @throws IllegalArgumentException 请求对象为 {@code null}
     */
    private static HttpServletRequest requireRequest(HttpServletRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        return request;
    }

    /**
     * 校验缓存大小上限非负
     *
     * @param maxCacheBytes 缓存大小上限
     * @return 缓存大小上限
     * @throws IllegalArgumentException 缓存大小上限为负
     */
    private static long requireNonNegative(long maxCacheBytes) {
        if (maxCacheBytes < 0) {
            throw new IllegalArgumentException("maxCacheBytes must not be negative: "
                + maxCacheBytes);
        }
        return maxCacheBytes;
    }

    /**
     * 校验溢出策略不为 {@code null}
     *
     * @param policy 溢出策略
     * @return 溢出策略
     * @throws IllegalArgumentException 溢出策略为 {@code null}
     */
    private static OverflowPolicy requireNonNull(OverflowPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("policy must not be null");
        }
        return policy;
    }

    /**
     * 校验表单参数上限为正数
     *
     * @param maxFormParameterCount 表单参数最大个数
     * @return 表单参数最大个数
     * @throws IllegalArgumentException 表单参数上限非正数
     */
    private static int requirePositive(int maxFormParameterCount) {
        if (maxFormParameterCount < 1) {
            throw new IllegalArgumentException("maxFormParameterCount must be positive: "
                + maxFormParameterCount);
        }
        return maxFormParameterCount;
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
     */
    private static final class CachedBody {

        private final byte[] body;

        private final boolean passthrough;

        private final ServletInputStream overflowStream;

        private final boolean formBody;

        private final boolean containerFormParameters;

        /**
         * 使用缓存字段创建请求体缓存结果实例
         *
         * @param body                    缓存字节
         * @param passthrough             是否透传原始请求流
         * @param overflowStream          超限后的完整透传流
         * @param formBody                是否为原始表单正文
         * @param containerFormParameters 是否由容器解析表单参数
         */
        private CachedBody(byte[] body, boolean passthrough, ServletInputStream overflowStream,
            boolean formBody, boolean containerFormParameters) {
            this.body = body;
            this.passthrough = passthrough;
            this.overflowStream = overflowStream;
            this.formBody = formBody;
            this.containerFormParameters = containerFormParameters;
        }

        /**
         * 创建完整缓存普通请求体的结果
         *
         * @param body 缓存的请求体字节
         * @return 请求体缓存结果
         */
        static CachedBody cached(byte[] body) {
            return new CachedBody(body, false, null, false, false);
        }

        /**
         * 创建已缓存容器表单参数的结果
         *
         * @param body 序列化后的表单参数
         * @return 请求体缓存结果
         */
        static CachedBody containerFormCached(byte[] body) {
            return new CachedBody(body, false, null, false, true);
        }

        /**
         * 创建已缓存原始表单正文的结果
         *
         * @param body 表单正文
         * @return 请求体缓存结果
         */
        static CachedBody formCached(byte[] body) {
            return new CachedBody(body, false, null, true, false);
        }

        /**
         * 创建跳过缓存并透传原始请求流的结果
         *
         * @return 请求体缓存结果
         */
        static CachedBody skipped() {
            return new CachedBody(null, true, null, false, false);
        }

        /**
         * 创建超限后透传完整请求流的结果
         *
         * @param overflowStream 完整透传输入流
         * @return 请求体缓存结果
         */
        static CachedBody overflow(ServletInputStream overflowStream) {
            return new CachedBody(null, false, overflowStream, false, false);
        }
    }

    /**
     * 合并容器查询参数与自解析正文参数，按上限截断并冻结为不可变参数 Map
     */
    private static final class FormParameterCollector {

        private final Charset charset;

        private final int maxParameterCount;

        private final Map<String, List<String>> parameters = new LinkedHashMap<>();

        private int parameterCount;

        private boolean truncated;

        /**
         * 使用字符集与参数个数上限创建收集器
         *
         * @param charset           字符集
         * @param maxParameterCount 参数个数上限
         */
        FormParameterCollector(Charset charset, int maxParameterCount) {
            this.charset = charset;
            this.maxParameterCount = maxParameterCount;
        }

        /**
         * 添加容器已解析的参数
         *
         * @param containerParameters 容器参数 Map
         */
        void addContainerParameters(Map<String, String[]> containerParameters) {
            if (containerParameters == null) {
                return;
            }
            for (Map.Entry<String, String[]> entry : containerParameters.entrySet()) {
                String name = entry.getKey();
                String[] values = entry.getValue();
                if (name == null || values == null) {
                    continue;
                }
                List<String> target = this.parameters.computeIfAbsent(name,
                    key -> new ArrayList<>());
                for (String value : values) {
                    target.add(value);
                    this.parameterCount++;
                }
            }
        }

        /**
         * 解析并添加表单正文参数，超过上限时标记截断
         *
         * @param formBody 表单正文
         */
        void addFormBody(String formBody) {
            int start = 0;
            int length = formBody.length();
            while (start < length) {
                int separator = formBody.indexOf('&', start);
                int end = separator < 0 ? length : separator;
                if (end > start) {
                    if (this.parameterCount >= this.maxParameterCount) {
                        this.truncated = true;
                        return;
                    }
                    this.addSegment(formBody.substring(start, end));
                }
                start = end + 1;
            }
        }

        /**
         * 解析并添加单个 name=value 段
         *
         * @param segment 表单正文片段
         */
        private void addSegment(String segment) {
            int separator = segment.indexOf('=');
            String name = this.decode(separator < 0 ? segment
                : segment.substring(0, separator));
            String value = separator < 0 ? ""
                : this.decode(segment.substring(separator + 1));
            this.parameters.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
            this.parameterCount++;
        }

        /**
         * 对参数值进行 URL 解码，非法编码时保留原值
         *
         * @param value 原始值
         * @return 解码结果
         */
        private String decode(String value) {
            try {
                return URLDecoder.decode(value, this.charset);
            } catch (IllegalArgumentException ignored) {
                return value;
            }
        }

        /**
         * 判断表单正文参数是否因超过上限被截断
         *
         * @return 是否被截断
         */
        boolean isTruncated() {
            return this.truncated;
        }

        /**
         * 冻结为不可变参数 Map
         *
         * @return 不可变参数 Map
         */
        Map<String, String[]> freeze() {
            Map<String, String[]> frozen = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : this.parameters.entrySet()) {
                frozen.put(entry.getKey(), entry.getValue().toArray(new String[0]));
            }
            return Collections.unmodifiableMap(frozen);
        }
    }

    /**
     * Body 缓存的 ServletInputStream 实现
     */
    private static class ContentCachingInputStream extends ServletInputStream {

        private final ByteArrayInputStream delegate;

        /**
         * 使用缓存字节创建可重复读取的请求输入流
         *
         * @param body 缓存字节
         */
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

        /**
         * 使用透传输入流创建请求输入流
         *
         * @param delegate 原始输入流
         */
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
