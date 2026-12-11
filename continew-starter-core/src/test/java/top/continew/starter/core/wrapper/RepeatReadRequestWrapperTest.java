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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import top.continew.starter.core.util.ServletUtils;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link RepeatReadRequestWrapper} 请求体缓存与透传测试
 *
 * @author luoqiz
 * @since 3.1.0
 */
class RepeatReadRequestWrapperTest {

    @Test
    @DisplayName("表单多值参数与空值按标准 x-www-form-urlencoded 序列化")
    void shouldSerializeMultiValueAndNullFormParameters() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/form");
        request.setContentType("APPLICATION/X-WWW-FORM-URLENCODED; charset=UTF-8");
        Map<String, String[]> params = new LinkedHashMap<>();
        params.put("id", new String[] {"1", "2"});
        params.put("tag", new String[] {"a", null, "b"});
        params.put("empty", new String[] {null});
        params.put("none", new String[0]);
        request.setParameters(params);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request);
        assertThat(wrapper.getContentAsString()).isEqualTo("id=1&id=2&tag=a&tag=b&empty=&none=");
        assertThat(new String(wrapper.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
            .isEqualTo("id=1&id=2&tag=a&tag=b&empty=&none=");
    }

    @Test
    @DisplayName("多次调用 getInputStream 返回独立流实例且正确维护 isFinished")
    void shouldReturnIndependentInputStreamsWithAccurateIsFinished() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/users");
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent("abcdef".getBytes(StandardCharsets.UTF_8));

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request);
        ServletInputStream stream1 = wrapper.getInputStream();
        ServletInputStream stream2 = wrapper.getInputStream();

        assertThat(stream1).isNotSameAs(stream2);
        assertThat(stream1.isFinished()).isFalse();
        assertThat(stream1.read()).isEqualTo('a');
        assertThat(stream2.read()).isEqualTo('a');
        assertThat(stream1.readAllBytes()).isEqualTo("bcdef".getBytes(StandardCharsets.UTF_8));
        assertThat(stream1.isFinished()).isTrue();
        assertThat(stream2.isFinished()).isFalse();
        assertThat(stream2.readAllBytes()).isEqualTo("bcdef".getBytes(StandardCharsets.UTF_8));
        assertThat(stream2.isFinished()).isTrue();
    }

    @Test
    @DisplayName("已知长度超限时直接透传原始流，不缓存正文")
    void shouldPassthroughWhenKnownContentLengthExceedsMaxCacheBytes() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/data");
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        byte[] body = "0123456789".getBytes(StandardCharsets.UTF_8);
        request.setContent(body);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 5);
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    @DisplayName("未知长度流超限时无损透传全部字节，且 getReader 与 getInputStream 均不丢前缀")
    void shouldPassthroughUnknownLengthOverflowStreamWithoutDataLoss() throws IOException {
        byte[] payload = "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new UnknownLengthRequest(payload);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 5);
        assertThat(wrapper.getContentAsString()).isNull();
        ServletInputStream stream = wrapper.getInputStream();
        assertThat(stream.isFinished()).isFalse();
        assertThat(stream.readAllBytes()).isEqualTo(payload);
        assertThat(stream.isFinished()).isTrue();

        MockHttpServletRequest readerRequest = new UnknownLengthRequest(payload);
        readerRequest.setContentType(MediaType.TEXT_PLAIN_VALUE);
        RepeatReadRequestWrapper readerWrapper = new RepeatReadRequestWrapper(readerRequest, 5);
        assertThat(readerWrapper.getReader().readLine()).isEqualTo("0123456789ABCDEF");
    }

    @Test
    @DisplayName("未知长度流恰好等于上限时仍可完整缓存并重复读取")
    void shouldCacheUnknownLengthBodyAtExactLimit() throws IOException {
        byte[] payload = "12345".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new UnknownLengthRequest(payload);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 5);
        assertThat(wrapper.getContentAsString()).isEqualTo("12345");
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(payload);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(payload);
    }

    @Test
    @DisplayName("application/octet-stream 与 maxCacheBytes=0 直接透传，负数抛异常")
    void shouldSkipCachingForOctetStreamAndValidateBounds() throws IOException {
        MockHttpServletRequest binaryRequest = new MockHttpServletRequest("POST", "/api/bin");
        binaryRequest.setContentType("APPLICATION/OCTET-STREAM; charset=binary");
        binaryRequest.setContent("raw".getBytes(StandardCharsets.UTF_8));
        RepeatReadRequestWrapper binaryWrapper = new RepeatReadRequestWrapper(binaryRequest);
        assertThat(binaryWrapper.getContentAsString()).isNull();
        assertThat(binaryWrapper.getInputStream().readAllBytes())
            .isEqualTo("raw".getBytes(StandardCharsets.UTF_8));

        MockHttpServletRequest jsonRequest = new MockHttpServletRequest("POST", "/api/json");
        jsonRequest.setContentType(MediaType.APPLICATION_JSON_VALUE);
        jsonRequest.setContent("{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        RepeatReadRequestWrapper disabledWrapper = new RepeatReadRequestWrapper(jsonRequest, 0);
        assertThat(disabledWrapper.getContentAsString()).isNull();
        assertThat(disabledWrapper.getInputStream().readAllBytes())
            .isEqualTo("{\"a\":1}".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(jsonRequest, -1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("非法字符集回退 UTF-8 且 ServletUtils 大小写与空参安全")
    void shouldFallbackCharsetAndSupportCaseInsensitiveServletUtils() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/test");
        request.setCharacterEncoding("bad charset!");
        request.setContentType("APPLICATION/JSON");
        request.setContent("{\"msg\":\"中文\"}".getBytes(StandardCharsets.UTF_8));

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request);
        assertThat(wrapper.getCharacterEncoding()).isEqualTo(StandardCharsets.UTF_8.name());
        assertThat(wrapper.getContentAsString()).isEqualTo("{\"msg\":\"中文\"}");

        assertThat(ServletUtils.isMultipart(null)).isFalse();
        assertThat(ServletUtils.isForm(null)).isFalse();
        assertThat(ServletUtils.isStream(null)).isFalse();

        MockHttpServletResponse sseResponse = new MockHttpServletResponse();
        sseResponse.setContentType("TEXT/EVENT-STREAM; charset=UTF-8");
        assertThat(ServletUtils.isStream(sseResponse)).isTrue();
    }

    private static final class UnknownLengthRequest extends MockHttpServletRequest {

        private final byte[] payload;

        private UnknownLengthRequest(byte[] payload) {
            super("POST", "/api/chunked");
            this.payload = payload;
        }

        @Override
        public int getContentLength() {
            return -1;
        }

        @Override
        public long getContentLengthLong() {
            return -1L;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream delegate = new ByteArrayInputStream(this.payload);
            return new ServletInputStream() {

                @Override
                public boolean isFinished() {
                    return delegate.available() == 0;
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
                public int read() {
                    return delegate.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return delegate.read(b, off, len);
                }
            };
        }
    }
}
