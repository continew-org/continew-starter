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

import org.springframework.util.FastByteArrayOutputStream;
import org.springframework.util.StreamUtils;
import top.continew.starter.core.constant.StringConstants;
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
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 可重复读取请求体的包装器 支持文件流直接透传，非文件流可重复读取
 * <p>
 * 虽然这里可以多次读取流里面的数据， 但是建议还是调用getContentAsString()/getCachedContent() 方法， 已经把内容缓存在内存中了。
 * </p>
 *
 * @author Jasmine
 * @since 2.12.1
 */
public class RepeatReadRequestWrapper extends HttpServletRequestWrapper {

    /**
     * 缓存内容
     */
    private final FastByteArrayOutputStream cachedContent;

    /*** 用于缓存输入流 */
    private ContentCachingInputStream contentCachingInputStream;

    /**
     * 字符编码
     */
    private final String characterEncoding;

    /**
     * Constructs a request object wrapping the given request.
     *
     * @param request the {@link HttpServletRequest} to be wrapped.
     * @throws IllegalArgumentException if the request is null
     */
    public RepeatReadRequestWrapper(HttpServletRequest request) throws IOException {
        this(request, -1);
    }

    /**
     * 构造包装器并按 {@code maxBytes} 有界缓存请求体
     *
     * <p>拷贝请求体时累计超过 {@code maxBytes} 立即终止并抛出
     * {@link RequestBodySizeExceededException}，不等待流读完，用于在无 Content-Length
     * （如 chunked 传输）时限制内存占用；{@code maxBytes} 为负时与单参构造等价（无界）。
     * multipart 请求不拷贝请求体，不受该上限约束。</p>
     *
     * @param request  the {@link HttpServletRequest} to be wrapped.
     * @param maxBytes 请求体缓存大小上限（字节），负数表示无界
     * @throws RequestBodySizeExceededException 请求体超过上限
     * @throws IllegalArgumentException         if the request is null
     * @since 3.1.0
     */
    public RepeatReadRequestWrapper(HttpServletRequest request, long maxBytes) throws IOException {
        super(request);
        this.characterEncoding = request.getCharacterEncoding() != null
            ? request.getCharacterEncoding()
            : StandardCharsets.UTF_8.name();
        int contentLength = super.getRequest().getContentLength();
        cachedContent = (contentLength > 0)
            ? new FastByteArrayOutputStream(contentLength)
            : new FastByteArrayOutputStream();
        // 判断是否为文件上传请求
        if (!ServletUtils.isMultipart(request)) {
            if (ServletUtils.isForm(request)) {
                writeRequestParametersToCachedContent();
            } else {
                copyBodyToCache(request.getInputStream(), maxBytes);
            }
            contentCachingInputStream = new ContentCachingInputStream(cachedContent.toByteArray());
        }
    }

    /**
     * 拷贝请求体到缓存，{@code maxBytes} 为负时无界，否则累计超过上限即抛出超限异常
     *
     * @param in       请求输入流
     * @param maxBytes 请求体缓存大小上限（字节），负数表示无界
     * @throws IOException 读取失败或超过上限
     */
    private void copyBodyToCache(InputStream in, long maxBytes) throws IOException {
        if (maxBytes < 0) {
            StreamUtils.copy(in, cachedContent);
            return;
        }
        byte[] buffer = new byte[StreamUtils.BUFFER_SIZE];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new RequestBodySizeExceededException(maxBytes);
            }
            cachedContent.write(buffer, 0, read);
        }
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        // 如果是文件上传，直接返回原始输入流
        if (ServletUtils.isMultipart((HttpServletRequest) super.getRequest())) {
            return super.getRequest().getInputStream();
        }
        synchronized (this) {
            contentCachingInputStream.reset();
            return contentCachingInputStream;
        }
    }

    @Override
    public BufferedReader getReader() throws IOException {
        // 如果是文件上传，直接返回原始Reader
        if (ServletUtils.isMultipart((HttpServletRequest) super.getRequest())) {
            return super.getRequest().getReader();
        }

        // BufferedReader不支持多次reset()（除非手动调用 mark() 并控制其生命周期），最安全的方式是每次调用getReader()时基于缓存内容重新创建一个新的BufferedReader实例。
        synchronized (this) {
            return new BufferedReader(
                new InputStreamReader(getInputStream(), getCharacterEncoding()));
        }
    }

    private void writeRequestParametersToCachedContent() {
        try {
            if (this.cachedContent.size() == 0) {
                Map<String, String[]> form = super.getParameterMap();
                int nameCount = 0;
                for (Map.Entry<String, String[]> entry : form.entrySet()) {
                    writeFormParameter(entry.getKey(), entry.getValue());
                    if (++nameCount < form.size()) {
                        this.cachedContent.write(StringConstants.AMP
                            .getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write request parameters to cached content",
                ex);
        }
    }

    /**
     * 将单个表单参数（name=value1&value2...）写入缓存
     *
     * @param name   参数名
     * @param values 参数值数组
     */
    private void writeFormParameter(String name, String[] values) throws IOException {
        this.cachedContent.write(URLEncoder.encode(name, characterEncoding)
            .getBytes(StandardCharsets.UTF_8));
        List<String> formValues = Arrays.asList(values);
        for (int i = 0; i < formValues.size(); i++) {
            String value = formValues.get(i);
            if (value == null) {
                continue;
            }
            this.cachedContent.write(StringConstants.EQUAL_SIGN
                .getBytes(StandardCharsets.UTF_8));
            this.cachedContent.write(URLEncoder.encode(value, characterEncoding)
                .getBytes(StandardCharsets.UTF_8));
            if (i < formValues.size() - 1) {
                this.cachedContent.write(StringConstants.AMP
                    .getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    @Override
    public String getCharacterEncoding() {
        return this.characterEncoding;
    }

    public String getContentAsString() {
        return this.cachedContent.toString(Charset.forName(getCharacterEncoding()));
    }

    public FastByteArrayOutputStream getCachedContent() {
        return cachedContent;
    }

    /**
     * Body 缓存的ServletInputStream实现 DefaultServerRequestBuilder.BodyInputStream
     */
    private static class ContentCachingInputStream extends ServletInputStream {

        private final InputStream delegate;

        ContentCachingInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public boolean isFinished() {
            return false;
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
}
