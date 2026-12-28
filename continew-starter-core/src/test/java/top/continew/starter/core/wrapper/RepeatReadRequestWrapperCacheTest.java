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
import org.springframework.mock.web.MockHttpServletRequest;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 可重复读请求包装器的有界策略、透传与重复读取测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class RepeatReadRequestWrapperCacheTest {

    @Test
    @DisplayName("默认上限与单参无界语义保持兼容，不存在(int)构造重载")
    void defaultLimitAndUnboundedSingleArgShouldBeCompatible() throws Exception {
        assertThat(RepeatReadRequestWrapper.DEFAULT_MAX_CACHE_BYTES).isEqualTo(10 * 1024 * 1024);
        assertThatThrownBy(() -> RepeatReadRequestWrapper.class
            .getConstructor(HttpServletRequest.class, int.class))
            .isInstanceOf(NoSuchMethodException.class);

        byte[] body = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper unbounded =
            new RepeatReadRequestWrapper(jsonRequest(body));
        RepeatReadRequestWrapper negativeBound = new RepeatReadRequestWrapper(jsonRequest(body),
            -1L);

        assertThat(unbounded.isBodyCached()).isTrue();
        assertThat(unbounded.getContentAsString()).isEqualTo("{\"amount\":100}");
        assertThat(negativeBound.isBodyCached()).isTrue();
        assertThat(negativeBound.getContentAsString()).isEqualTo("{\"amount\":100}");
    }

    @Test
    @DisplayName("构造参数为空或非法时明确拒绝")
    void constructorShouldRejectNullAndNegativeArguments() {
        MockHttpServletRequest request = jsonRequest(new byte[0]);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(null, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, -1L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 10L, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("严格模式已知 Content-Length 超限时在读取前即抛出")
    void strictModeShouldRejectKnownOversizedContentLengthBeforeReading() {
        byte[] body = new byte[100];
        CountingServletInputStream stream = new CountingServletInputStream(body, Integer.MAX_VALUE);
        AtomicBoolean streamObtained = new AtomicBoolean();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test") {

            @Override
            public ServletInputStream getInputStream() {
                streamObtained.set(true);
                return stream;
            }
        };
        request.setContentType("application/json");
        request.setContent(body);

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 50L))
            .isInstanceOf(RequestBodySizeExceededException.class);
        assertThat(streamObtained).isFalse();
        assertThat(stream.bytesRead).isZero();
    }

    @Test
    @DisplayName("严格模式未知长度超限时尽快停止读取并抛出")
    void strictModeShouldStopReadingChunkedBodyWhenExceeded() {
        byte[] body = new byte[100];
        CountingServletInputStream stream = new CountingServletInputStream(body, 10);
        MockHttpServletRequest request = unknownLengthRequest(stream);

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 25L))
            .isInstanceOf(RequestBodySizeExceededException.class);
        assertThat(stream.bytesRead).isLessThan(body.length);
    }

    @Test
    @DisplayName("严格模式仍缓存 octet-stream 请求体")
    void strictModeShouldCacheOctetStreamBody() throws Exception {
        byte[] body = "0123456789".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = jsonRequest(body);
        request.setContentType("application/octet-stream");

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 100L);

        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getCachedContent().toByteArray()).isEqualTo(body);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    @DisplayName("严格模式 octet-stream 超出上限仍拒绝")
    void strictModeShouldRejectOversizedOctetStreamBody() {
        byte[] body = new byte[100];
        MockHttpServletRequest request = jsonRequest(body);
        request.setContentType("application/octet-stream");

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 50L))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("软模式已知长度超限时不读取、不抛出并完整透传原始请求体")
    void softModeShouldPassThroughKnownOversizedBody() throws Exception {
        byte[] body = new byte[100];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i + 1);
        }
        CountingServletInputStream stream = new CountingServletInputStream(body, Integer.MAX_VALUE);
        AtomicBoolean streamObtained = new AtomicBoolean();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test") {

            @Override
            public ServletInputStream getInputStream() {
                streamObtained.set(true);
                return stream;
            }
        };
        request.setContentType("application/json");
        request.setContent(body);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 50L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(streamObtained).isFalse();
        assertThat(stream.bytesRead).isZero();
        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getCachedContent().size()).isZero();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
        assertThat(stream.bytesRead).isEqualTo(body.length);
    }

    @Test
    @DisplayName("软模式上限为 0 时不缓存并完整透传原始请求体")
    void softModeWithZeroLimitShouldPassThroughBody() throws Exception {
        byte[] body = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = jsonRequest(body);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 0L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getCachedContent().size()).isZero();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    @DisplayName("软模式 octet-stream 不缓存并完整透传")
    void softModeShouldSkipOctetStreamBody() throws Exception {
        byte[] body = "binary-payload".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = jsonRequest(body);
        request.setContentType("application/octet-stream");

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    @DisplayName("multipart 请求在两种策略下均跳过缓存并直接透传")
    void multipartRequestShouldPassThroughForAllPolicies() throws Exception {
        byte[] body = new byte[100];
        for (RepeatReadRequestWrapper.OverflowPolicy policy : RepeatReadRequestWrapper.OverflowPolicy
            .values()) {
            MockHttpServletRequest request = jsonRequest(body);
            request.setContentType("multipart/form-data; boundary=----boundary");

            RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 10L, policy);

            assertThat(wrapper.isBodyCached()).isFalse();
            assertThat(wrapper.getContentAsString()).isNull();
            assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
        }
    }

    @Test
    @DisplayName("软模式未知长度未超限（含恰等上限）时正常缓存")
    void softModeUnknownLengthWithinLimitShouldCache() throws Exception {
        byte[] body = "0123456789012345678901234".getBytes(StandardCharsets.UTF_8);
        CountingServletInputStream stream = new CountingServletInputStream(body, 10);
        MockHttpServletRequest request = unknownLengthRequest(stream);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, body.length,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("0123456789012345678901234");
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    @DisplayName("软模式未知长度超限时无损透传已读前缀与剩余流且不保留缓存")
    void softModeUnknownLengthOverflowShouldPassThroughLosslessly() throws Exception {
        byte[] body = new byte[100];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i + 1);
        }
        CountingServletInputStream stream = new CountingServletInputStream(body, 10);
        MockHttpServletRequest request = unknownLengthRequest(stream);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 25L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getCachedContent().size()).isZero();
        ServletInputStream inputStream = wrapper.getInputStream();
        assertThat(inputStream.readAllBytes()).isEqualTo(body);
        assertThat(inputStream.isFinished()).isTrue();
        assertThat(stream.bytesRead).isEqualTo(body.length);
    }

    @Test
    @DisplayName("透传请求体仅可读取一次，重复或混用 getInputStream/getReader 明确抛错")
    void passthroughStreamShouldOnlyBeReadOnce() throws Exception {
        byte[] body = new byte[100];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i + 1);
        }
        RepeatReadRequestWrapper overflowWrapper = new RepeatReadRequestWrapper(
            unknownLengthRequest(new CountingServletInputStream(body, 10)), 25L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        ServletInputStream inputStream = overflowWrapper.getInputStream();
        assertThat(inputStream.readAllBytes()).isEqualTo(body);
        assertThatThrownBy(overflowWrapper::getInputStream)
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(overflowWrapper::getReader).isInstanceOf(IllegalStateException.class);

        RepeatReadRequestWrapper readerWrapper = new RepeatReadRequestWrapper(
            unknownLengthRequest(new CountingServletInputStream(body, 10)), 25L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        BufferedReader reader = readerWrapper.getReader();
        assertThat(reader.read()).isEqualTo(body[0] & 0xFF);
        assertThatThrownBy(readerWrapper::getReader).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(readerWrapper::getInputStream)
            .isInstanceOf(IllegalStateException.class);

        RepeatReadRequestWrapper skippedWrapper = new RepeatReadRequestWrapper(jsonRequest(body),
            10L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(skippedWrapper.getInputStream().readAllBytes()).isEqualTo(body);
        assertThatThrownBy(skippedWrapper::getInputStream)
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("无界与严格模式表单请求仍按参数序列化缓存且可重复读取")
    void unboundedAndStrictFormParametersShouldSerialize() throws Exception {
        MockHttpServletRequest unboundedRequest = new MockHttpServletRequest("POST", "/form");
        unboundedRequest.setContentType("application/x-www-form-urlencoded");
        unboundedRequest.addParameter("tag", "a");
        unboundedRequest.addParameter("tag", "b");
        RepeatReadRequestWrapper unbounded = new RepeatReadRequestWrapper(unboundedRequest);
        assertThat(unbounded.isBodyCached()).isTrue();
        assertThat(unbounded.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(unbounded.getInputStream().readAllBytes())
            .isEqualTo("tag=a&tag=b".getBytes(StandardCharsets.UTF_8));

        MockHttpServletRequest strictRequest = new MockHttpServletRequest("POST", "/form");
        strictRequest.setContentType("application/x-www-form-urlencoded");
        strictRequest.addParameter("tag", "a");
        strictRequest.addParameter("tag", "b");
        RepeatReadRequestWrapper strict = new RepeatReadRequestWrapper(strictRequest, 1024L);
        assertThat(strict.isBodyCached()).isTrue();
        assertThat(strict.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(strict.getInputStream().readAllBytes())
            .isEqualTo("tag=a&tag=b".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("软模式表单缓存原始请求体而非参数序列化，且不触发容器解析消费流")
    void softModeFormShouldCacheRawBodyWithoutParsingParameters() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        ConsumingFormRequest request = new ConsumingFormRequest(rawBody,
            Map.of("tag", new String[] {"a", "b"}), -1L);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.isParametersConsumed()).isFalse();
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(wrapper.getCachedContent().toByteArray()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
    }

    @Test
    @DisplayName("软模式表单因参数序列化超限的场景改为按原始正文有界缓存")
    void softModeFormWithSerializedParamsOverLimitShouldCacheRawBody() throws Exception {
        byte[] rawBody = "a=1".getBytes(StandardCharsets.UTF_8);
        ConsumingFormRequest request = new ConsumingFormRequest(rawBody,
            Map.of("q", new String[] {"x".repeat(100)}), -1L);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.isParametersConsumed()).isFalse();
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("a=1");
        assertThat(wrapper.getCachedContent().toByteArray()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
    }

    @Test
    @DisplayName("软模式表单未知长度超限时无损透传完整原始正文且不消费参数")
    void softModeFormUnknownLengthOverflowShouldPassThroughCompleteRawBody() throws Exception {
        byte[] rawBody = new byte[100];
        for (int i = 0; i < rawBody.length; i++) {
            rawBody[i] = (byte) (i + 1);
        }
        ConsumingFormRequest request = new ConsumingFormRequest(rawBody,
            Map.of("a", new String[] {"x".repeat(100)}), -1L);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.isParametersConsumed()).isFalse();
        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getCachedContent().size()).isZero();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(request.bytesRead()).isEqualTo(rawBody.length);
    }

    @Test
    @DisplayName("软模式表单已知长度超限时跳过缓存且不读取原始流")
    void softModeFormKnownOversizedShouldSkipWithoutReading() throws Exception {
        byte[] rawBody = new byte[100];
        ConsumingFormRequest request = new ConsumingFormRequest(rawBody,
            Map.of("a", new String[] {"x".repeat(100)}), rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.isParametersConsumed()).isFalse();
        assertThat(request.bytesRead()).isZero();
        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(request.bytesRead()).isEqualTo(rawBody.length);
    }

    @Test
    @DisplayName("严格模式表单参数序列化超限仍拒绝")
    void strictModeOversizedFormParametersShouldReject() {
        byte[] rawBody = "a=raw-body".getBytes(StandardCharsets.UTF_8);
        ConsumingFormRequest request = new ConsumingFormRequest(rawBody,
            Map.of("a", new String[] {"x".repeat(100)}), -1L);

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 10L))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("大表单参数预检超限时快速拒绝且不编码完整内容")
    void oversizedFormParametersShouldBePrechecked() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form");
        request.setContentType("application/x-www-form-urlencoded");
        request.addParameter("a", "x".repeat(1_000_000));

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 1024L))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("缓存成功时每次 getInputStream 返回独立流且可重复读取")
    void cachedInputsShouldBeIndependentAndRepeatable() throws Exception {
        byte[] body = "{\"msg\":\"中文\"}".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(jsonRequest(body));

        ServletInputStream first = wrapper.getInputStream();
        ServletInputStream second = wrapper.getInputStream();
        assertThat(first).isNotSameAs(second);
        assertThat(first.isFinished()).isFalse();
        assertThat(first.readAllBytes()).isEqualTo(body);
        assertThat(first.isFinished()).isTrue();
        assertThat(first.read()).isEqualTo(-1);

        assertThat(second.isFinished()).isFalse();
        second.mark(body.length);
        assertThat(second.read()).isEqualTo(body[0]);
        second.reset();
        assertThat(second.readAllBytes()).isEqualTo(body);
        assertThat(second.isFinished()).isTrue();
    }

    @Test
    @DisplayName("每次 getReader 新建读取器；字符集缺失或非法时回退 UTF-8")
    void readersShouldBeNewEachTimeAndFallbackUtf8() throws Exception {
        byte[] body = "{\"msg\":\"中文\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = jsonRequest(body);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request);

        BufferedReader first = wrapper.getReader();
        BufferedReader second = wrapper.getReader();
        assertThat(first).isNotSameAs(second);
        assertThat(first.readLine()).isEqualTo("{\"msg\":\"中文\"}");
        assertThat(second.readLine()).isEqualTo("{\"msg\":\"中文\"}");

        MockHttpServletRequest invalidCharsetRequest = new MockHttpServletRequest("POST", "/test") {

            @Override
            public String getCharacterEncoding() {
                return "not-a-real-charset";
            }
        };
        invalidCharsetRequest.setContentType("application/json;charset=not-a-real-charset");
        invalidCharsetRequest.setContent(body);
        RepeatReadRequestWrapper invalidCharsetWrapper =
            new RepeatReadRequestWrapper(invalidCharsetRequest);
        assertThat(invalidCharsetWrapper.getCharacterEncoding()).isEqualTo("UTF-8");
        assertThat(invalidCharsetWrapper.getContentAsString()).isEqualTo("{\"msg\":\"中文\"}");
        assertThat(invalidCharsetWrapper.getReader().readLine()).isEqualTo("{\"msg\":\"中文\"}");
    }

    private MockHttpServletRequest jsonRequest(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");
        request.setContentType("application/json");
        request.setContent(body);
        return request;
    }

    private MockHttpServletRequest unknownLengthRequest(ServletInputStream stream) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test") {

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
                return stream;
            }
        };
        request.setContentType("application/json");
        return request;
    }

    private static final class ConsumingFormRequest extends MockHttpServletRequest {

        private final CountingServletInputStream stream;

        private final Map<String, String[]> parameters;

        private final long declaredContentLength;

        private boolean parametersConsumed;

        ConsumingFormRequest(byte[] rawBody, Map<String, String[]> parameters,
            long declaredContentLength) {
            super("POST", "/form");
            setContentType("application/x-www-form-urlencoded");
            setContent(rawBody);
            this.stream = new CountingServletInputStream(rawBody, 10);
            this.parameters = parameters;
            this.declaredContentLength = declaredContentLength;
        }

        @Override
        public int getContentLength() {
            return (int) this.declaredContentLength;
        }

        @Override
        public long getContentLengthLong() {
            return this.declaredContentLength;
        }

        @Override
        public ServletInputStream getInputStream() {
            return this.stream;
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            this.parametersConsumed = true;
            // 容器解析表单参数时会消费请求体
            this.stream.consumeAll();
            return this.parameters;
        }

        boolean isParametersConsumed() {
            return this.parametersConsumed;
        }

        int bytesRead() {
            return this.stream.bytesRead;
        }
    }

    private static final class CountingServletInputStream extends ServletInputStream {

        private final byte[] data;

        private final int maxChunkSize;

        private int position;

        private int bytesRead;

        private boolean finished;

        CountingServletInputStream(byte[] data, int maxChunkSize) {
            this.data = data;
            this.maxChunkSize = maxChunkSize;
        }

        @Override
        public int read() {
            if (this.position >= this.data.length) {
                this.finished = true;
                return -1;
            }
            int value = this.data[this.position++] & 0xFF;
            this.bytesRead++;
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (this.position >= this.data.length) {
                this.finished = true;
                return -1;
            }
            if (len == 0) {
                return 0;
            }
            int count =
                Math.min(Math.min(len, this.maxChunkSize), this.data.length - this.position);
            System.arraycopy(this.data, this.position, b, off, count);
            this.position += count;
            this.bytesRead += count;
            return count;
        }

        void consumeAll() {
            this.position = this.data.length;
            this.finished = true;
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
            // 同步测试流不支持异步监听器
        }
    }
}
