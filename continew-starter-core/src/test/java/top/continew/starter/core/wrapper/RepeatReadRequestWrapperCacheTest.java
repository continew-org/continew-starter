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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
        int defaultMaxCacheBytes = RepeatReadRequestWrapper.DEFAULT_MAX_CACHE_BYTES;
        assertThat(defaultMaxCacheBytes).isEqualTo(10 * 1024 * 1024);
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
    @DisplayName("无界与严格模式已知长度表单请求仍按参数序列化缓存且可重复读取")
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
        strictRequest.setContent(new byte[0]);
        strictRequest.addParameter("tag", "a");
        strictRequest.addParameter("tag", "b");
        RepeatReadRequestWrapper strict = new RepeatReadRequestWrapper(strictRequest, 1024L);
        assertThat(strict.isBodyCached()).isTrue();
        assertThat(strict.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(strict.getInputStream().readAllBytes())
            .isEqualTo("tag=a&tag=b".getBytes(StandardCharsets.UTF_8));
        assertThat(strict.getParameter("tag")).isEqualTo("a");
        assertThat(strict.getParameterValues("tag")).containsExactly("a", "b");
    }

    @Test
    @DisplayName("软模式已知长度表单缓存原始正文并自行解析参数，查询与正文参数合并")
    void softModeKnownLengthFormShouldCacheRawBodyAndParseParameters() throws Exception {
        byte[] rawBody = ("tag=a&tag=b&space=hello+world&empty=&flag&name=%E4%B8%AD%E6%96%87")
            .getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("tag", new String[] {"query"});
        queryParameters.put("q", new String[] {"1"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.isContainerParsedBody()).isFalse();
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo(
            "tag=a&tag=b&space=hello+world&empty=&flag&name=%E4%B8%AD%E6%96%87");
        assertThat(wrapper.getCachedContent().toByteArray()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(request.bytesRead()).isEqualTo(rawBody.length);
        assertThat(wrapper.getParameter("tag")).isEqualTo("query");
        assertThat(wrapper.getParameterValues("tag")).containsExactly("query", "a", "b");
        assertThat(wrapper.getParameter("q")).isEqualTo("1");
        assertThat(wrapper.getParameter("space")).isEqualTo("hello world");
        assertThat(wrapper.getParameter("empty")).isEmpty();
        assertThat(wrapper.getParameter("flag")).isEmpty();
        assertThat(wrapper.getParameter("name")).isEqualTo("中文");
        assertThat(wrapper.getParameter("missing")).isNull();
        assertThat(wrapper.getParameterValues("missing")).isNull();
        assertThat(Collections.list(wrapper.getParameterNames()))
            .containsExactly("tag", "q", "space", "empty", "flag", "name");
        assertThat(wrapper.getParameterMap().get("tag"))
            .containsExactly("query", "a", "b");
        assertThat(wrapper.getParameterMap()).isUnmodifiable();
    }

    @Test
    @DisplayName("软模式已知长度表单恰等上限时仍缓存原始正文并解析参数")
    void softModeKnownLengthFormAtLimitShouldCache() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
            rawBody.length, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(wrapper.getParameterValues("tag")).containsExactly("a", "b");
    }

    @Test
    @DisplayName("软模式已知长度表单实际流超过上限时拒绝且不触发容器参数解析")
    void softModeKnownLengthFormActualOverflowShouldReject() {
        byte[] rawBody = "a=1".repeat(10).getBytes(StandardCharsets.UTF_8);
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), 5L);

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH))
            .isInstanceOf(RequestBodySizeExceededException.class);
        assertThat(request.bytesRead()).isLessThanOrEqualTo(11);
        assertThat(request.isContainerParsedBody()).isFalse();
    }

    @Test
    @DisplayName("严格模式未知长度表单未超限时缓存原始正文并由包装器解析参数")
    void strictModeUnknownLengthFormWithinLimitShouldParseParameters() throws Exception {
        byte[] rawBody = "tag=a&tag=b&name=%E4%B8%AD%E6%96%87&flag".getBytes(
            StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("tag", new String[] {"query"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            -1L);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
            rawBody.length);

        assertThat(request.isContainerParsedBody()).isFalse();
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString())
            .isEqualTo("tag=a&tag=b&name=%E4%B8%AD%E6%96%87&flag");
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(wrapper.getParameterValues("tag")).containsExactly("query", "a", "b");
        assertThat(wrapper.getParameter("name")).isEqualTo("中文");
        assertThat(wrapper.getParameter("flag")).isEmpty();
    }

    @Test
    @DisplayName("严格模式未知长度表单超限时在读取上限附近立即抛出且不解析容器参数")
    void strictModeUnknownLengthFormOverflowShouldRejectBounded() {
        byte[] rawBody = new byte[100];
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), -1L);

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 25L))
            .isInstanceOf(RequestBodySizeExceededException.class);
        assertThat(request.isContainerParsedBody()).isFalse();
        assertThat(request.bytesRead()).isLessThanOrEqualTo(26);
        assertThat(request.bytesRead()).isLessThan(rawBody.length);
    }

    @Test
    @DisplayName("软模式未知长度表单跳过缓存且不读取流，容器参数解析保持可用")
    void softModeUnknownLengthFormShouldSkipCachingAndKeepParameters() throws Exception {
        byte[] rawBody = "tag=a&tag=b&name=%E4%B8%AD%E6%96%87".getBytes(
            StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("q", new String[] {"1"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            -1L);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.bytesRead()).isZero();
        assertThat(request.isContainerParsedBody()).isFalse();
        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getCachedContent().size()).isZero();
        assertThat(wrapper.getParameterValues("tag")).containsExactly("a", "b");
        assertThat(wrapper.getParameter("q")).isEqualTo("1");
        assertThat(wrapper.getParameter("name")).isEqualTo("中文");
        assertThat(request.isContainerParsedBody()).isTrue();

        FormContainerRequest streamRequest = new FormContainerRequest(rawBody,
            queryParameters, -1L);
        RepeatReadRequestWrapper streamWrapper = new RepeatReadRequestWrapper(streamRequest,
            1024L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        ServletInputStream inputStream = streamWrapper.getInputStream();
        assertThat(inputStream.readAllBytes()).isEqualTo(rawBody);
        assertThatThrownBy(streamWrapper::getInputStream)
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("软模式表单已知长度超限时跳过缓存且不读取原始流，参数仍由容器解析")
    void softModeFormKnownOversizedShouldSkipWithoutReading() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.bytesRead()).isZero();
        assertThat(wrapper.isBodyCached()).isFalse();
        assertThat(wrapper.getContentAsString()).isNull();
        assertThat(wrapper.getParameterValues("tag")).containsExactly("a", "b");
        assertThat(request.bytesRead()).isEqualTo(rawBody.length);
    }

    @Test
    @DisplayName("表单参数默认上限 1000，超限忽略后续正文参数且不截断查询参数")
    void formParameterCountLimitShouldApplyByDefault() throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 1500; i++) {
            body.append("a=").append(i).append('&');
        }
        byte[] rawBody = body.toString().getBytes(StandardCharsets.UTF_8);
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(RepeatReadRequestWrapper.DEFAULT_MAX_FORM_PARAMETER_COUNT).isEqualTo(1000);
        String[] values = wrapper.getParameterValues("a");
        assertThat(values).hasSize(1000);
        assertThat(values[0]).isEqualTo("0");
        assertThat(values[999]).isEqualTo("999");
    }

    @Test
    @DisplayName("表单参数上限可配置，查询参数计入上限且不被截断")
    void formParameterCountLimitShouldBeConfigurable() throws Exception {
        byte[] rawBody = "tag=a&tag=b&tag=c".getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("tag", new String[] {"query1", "query2"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH, 3);

        assertThat(wrapper.getParameterValues("tag")).containsExactly("query1", "query2", "a");

        Map<String, String[]> oversizedQuery = new LinkedHashMap<>();
        oversizedQuery.put("q", new String[] {"1", "2", "3"});
        FormContainerRequest queryOnlyRequest = new FormContainerRequest(rawBody, oversizedQuery,
            rawBody.length);
        RepeatReadRequestWrapper queryOnly = new RepeatReadRequestWrapper(queryOnlyRequest, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH, 2);
        assertThat(queryOnly.getParameterValues("q")).containsExactly("1", "2", "3");
        assertThat(queryOnly.getParameter("tag")).isNull();

        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH, -1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("高重复 key 表单按线性合并，达到上限前完整保留顺序")
    void highDuplicateKeyFormShouldMergeLinearlyWithinLimit() {
        int parameterCount = 50_000;
        StringBuilder body = new StringBuilder(parameterCount * 8);
        for (int i = 0; i < parameterCount; i++) {
            body.append("a=").append(i).append('&');
        }
        byte[] rawBody = body.toString().getBytes(StandardCharsets.UTF_8);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            FormContainerRequest request = new FormContainerRequest(rawBody,
                new LinkedHashMap<>(), rawBody.length);
            RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
                rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH,
                parameterCount);

            String[] values = wrapper.getParameterValues("a");
            assertThat(values).hasSize(parameterCount);
            assertThat(values[0]).isEqualTo("0");
            assertThat(values[parameterCount / 2]).isEqualTo(String.valueOf(parameterCount / 2));
            assertThat(values[parameterCount - 1])
                .isEqualTo(String.valueOf(parameterCount - 1));
            assertThat(wrapper.getParameterMap()).isUnmodifiable();
        });
    }

    @Test
    @DisplayName("表单参数延迟到首次访问时解析一次，构造期与缓存正文读取不触发参数解析")
    void formParametersShouldBeParsedLazilyOnce() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("q", new String[] {"1"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(request.parameterMapCalls()).isZero();
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(request.parameterMapCalls()).isZero();

        assertThat(wrapper.getParameter("q")).isEqualTo("1");
        assertThat(request.parameterMapCalls()).isEqualTo(1);
        assertThat(wrapper.getParameterValues("tag")).containsExactly("a", "b");
        assertThat(Collections.list(wrapper.getParameterNames()))
            .containsExactly("q", "tag");
        Map<String, String[]> parameterMap = wrapper.getParameterMap();
        parameterMap.get("tag")[0] = "mutated";
        wrapper.getParameterValues("tag")[0] = "mutated";
        assertThat(wrapper.getParameterValues("tag")).containsExactly("a", "b");
        assertThat(wrapper.getParameterMap().get("tag")).containsExactly("a", "b");
        assertThat(wrapper.getParameterMap()).isUnmodifiable();
        assertThat(wrapper.getInputStream().readAllBytes()).isEqualTo(rawBody);
        assertThat(request.parameterMapCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("并发首次访问表单参数时只解析一次")
    void concurrentFormParameterAccessShouldParseOnce() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("q", new String[] {"1"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        int threadCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<String[]>> futures = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    String[] values = wrapper.getParameterValues("tag");
                    assertThat(wrapper.getParameter("q")).isEqualTo("1");
                    return values;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<String[]> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).containsExactly("a", "b");
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(request.parameterMapCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("无进展 overflow 的自定义编码器不会导致长度估算死循环")
    void stallingEncoderOverflowShouldNotLoopForever() throws Exception {
        Method encodedLength = RepeatReadRequestWrapper.class.getDeclaredMethod("encodedLength",
            String.class, Charset.class, long.class);
        encodedLength.setAccessible(true);
        long length = assertTimeoutPreemptively(Duration.ofSeconds(2),
            () -> (Long) encodedLength.invoke(null, "中文", new StallingCharset(), -1L));
        assertThat(length).isZero();
    }

    @Test
    @DisplayName("上游包装器已合并正文参数且流可重放时不重复追加")
    void upstreamFormParametersShouldNotBeDuplicated() throws Exception {
        byte[] rawBody = "tag=a&tag=b".getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("tag", new String[] {"query"});
        queryParameters.put("q", new String[] {"1"});
        FormContainerRequest request = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);
        RepeatReadRequestWrapper parsedUpstream = new RepeatReadRequestWrapper(request,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(parsedUpstream.getParameterValues("tag"))
            .containsExactly("query", "a", "b");

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(parsedUpstream,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEqualTo("tag=a&tag=b");
        assertThat(wrapper.getParameterValues("tag")).containsExactly("query", "a", "b");
        assertThat(wrapper.getParameter("q")).isEqualTo("1");
        assertThat(wrapper.getParameterMap()).isUnmodifiable();

        FormContainerRequest unparsedRequest = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);
        RepeatReadRequestWrapper unparsedUpstream = new RepeatReadRequestWrapper(
            unparsedRequest, rawBody.length + 16L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        RepeatReadRequestWrapper outer = new RepeatReadRequestWrapper(unparsedUpstream,
            rawBody.length + 16L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(outer.getParameterValues("tag")).containsExactly("query", "a", "b");
        assertThat(unparsedRequest.parameterMapCalls()).isEqualTo(1);

        FormContainerRequest strictRequest = new FormContainerRequest(rawBody, queryParameters,
            rawBody.length);
        RepeatReadRequestWrapper strictUpstream = new RepeatReadRequestWrapper(strictRequest,
            1024L);
        RepeatReadRequestWrapper outerOfStrict = new RepeatReadRequestWrapper(strictUpstream,
            1024L, RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(outerOfStrict.getParameterValues("tag")).containsExactly("query", "a", "b");
    }

    @Test
    @DisplayName("表单 media type 忽略大小写并支持参数，JSON profile 含表单字样不误判")
    void formMediaTypeMatchingShouldBeExactAndCaseInsensitive() throws Exception {
        byte[] rawBody = "a=1&a=2".getBytes(StandardCharsets.UTF_8);
        Map<String, String[]> queryParameters = new LinkedHashMap<>();
        queryParameters.put("q", new String[] {"1"});

        FormContainerRequest upperCaseRequest = new FormContainerRequest(rawBody,
            queryParameters, rawBody.length);
        upperCaseRequest.setContentType("Application/X-WWW-Form-Urlencoded; charset=UTF-8");
        RepeatReadRequestWrapper upperCaseWrapper = new RepeatReadRequestWrapper(
            upperCaseRequest, rawBody.length + 16L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(upperCaseWrapper.getParameterValues("a")).containsExactly("1", "2");

        FormContainerRequest jsonProfileRequest = new FormContainerRequest(rawBody,
            queryParameters, rawBody.length);
        jsonProfileRequest
            .setContentType("application/json; profile=\"application/x-www-form-urlencoded\"");
        RepeatReadRequestWrapper jsonProfileWrapper = new RepeatReadRequestWrapper(
            jsonProfileRequest, rawBody.length + 16L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(jsonProfileWrapper.isBodyCached()).isTrue();
        assertThat(jsonProfileWrapper.getContentAsString()).isEqualTo("a=1&a=2");
        assertThat(jsonProfileRequest.parameterMapCalls()).isZero();
        assertThat(jsonProfileWrapper.getParameter("a")).isNull();
        assertThat(jsonProfileWrapper.getParameter("q")).isEqualTo("1");
    }

    @Test
    @DisplayName("UTF-16 与 UTF-16BE 表单参数长度预检与 URLEncoder 输出一致")
    void statefulCharsetFormLengthShouldMatchUrlEncoder() throws Exception {
        String name = "tag";
        String value = "中中 a中😀%+";
        for (String encoding : new String[] {"UTF-16", "UTF-16BE"}) {
            Charset charset = Charset.forName(encoding);
            String expected = URLEncoder.encode(name, charset) + "="
                + URLEncoder.encode(value, charset);
            int serializedLength = expected.length();

            byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
            MockHttpServletRequest boundaryRequest = formRequest(encoding, name, value);
            RepeatReadRequestWrapper boundary = new RepeatReadRequestWrapper(boundaryRequest,
                serializedLength);
            assertThat(boundary.getCachedContent().toByteArray()).isEqualTo(expectedBytes);

            MockHttpServletRequest overRequest = formRequest(encoding, name, value);
            assertThatThrownBy(
                () -> new RepeatReadRequestWrapper(overRequest, serializedLength - 1))
                .isInstanceOf(RequestBodySizeExceededException.class);

            MockHttpServletRequest unboundedRequest = formRequest(encoding, name, value);
            RepeatReadRequestWrapper unbounded = new RepeatReadRequestWrapper(unboundedRequest);
            assertThat(unbounded.getCachedContent().toByteArray()).isEqualTo(expectedBytes);
        }
    }

    @Test
    @DisplayName("表单非法百分号转义不抛错，其余参数正常解析")
    void malformedFormEncodingShouldNotFail() throws Exception {
        byte[] rawBody = "bad=%zz&ok=1&plus=a+b".getBytes(StandardCharsets.UTF_8);
        FormContainerRequest request = new FormContainerRequest(rawBody,
            new LinkedHashMap<>(), rawBody.length);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        assertThat(wrapper.getParameter("bad")).isEqualTo("%zz");
        assertThat(wrapper.getParameter("ok")).isEqualTo("1");
        assertThat(wrapper.getParameter("plus")).isEqualTo("a b");
    }

    @Test
    @DisplayName("大表单参数预检超限时快速拒绝且不编码完整内容")
    void oversizedFormParametersShouldBePrechecked() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form");
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent(new byte[0]);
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

    @Test
    @DisplayName("跳过缓存的透传请求 getReader 只可读取一次且与 getInputStream 互斥")
    void skippedPassthroughReaderShouldOnlyBeReadOnce() throws Exception {
        byte[] body = "{\"msg\":\"中文\"}".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(jsonRequest(body), 0L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);

        BufferedReader reader = wrapper.getReader();
        assertThat(reader.readLine()).isEqualTo("{\"msg\":\"中文\"}");
        assertThatThrownBy(wrapper::getReader).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(wrapper::getInputStream).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("表单请求无参数时缓存为空正文且不视为未缓存")
    void emptyFormShouldCacheEmptyBody() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form");
        request.setContentType("application/x-www-form-urlencoded");

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request, 1024L);

        assertThat(wrapper.isBodyCached()).isTrue();
        assertThat(wrapper.getContentAsString()).isEmpty();
        assertThat(wrapper.getCachedContent().size()).isZero();
        assertThat(wrapper.getInputStream().readAllBytes()).isEmpty();
    }

    @Test
    @DisplayName("表单包含空名称、空值数组或空值元素时跳过空名称并按空值序列化其余项")
    void formWithNullEntriesShouldSerializeNonNullSegments() throws Exception {
        Map<String, String[]> form = new LinkedHashMap<>();
        form.put(null, new String[] {"ignored"});
        form.put("empty", null);
        form.put("mixed", new String[] {null, "v"});
        form.put("blank", new String[0]);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form") {

            @Override
            public Map<String, String[]> getParameterMap() {
                return form;
            }
        };
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent(new byte[0]);
        String expected = "empty=&mixed=v&blank=";

        RepeatReadRequestWrapper strict = new RepeatReadRequestWrapper(request, 1024L);
        assertThat(strict.getContentAsString()).isEqualTo(expected);

        MockHttpServletRequest unboundedRequest = new MockHttpServletRequest("POST", "/form") {

            @Override
            public Map<String, String[]> getParameterMap() {
                return form;
            }
        };
        unboundedRequest.setContentType("application/x-www-form-urlencoded");
        unboundedRequest.setContent(new byte[0]);
        RepeatReadRequestWrapper unbounded = new RepeatReadRequestWrapper(unboundedRequest);
        assertThat(unbounded.getContentAsString()).isEqualTo(expected);
    }

    @Test
    @DisplayName("表单非 ASCII 与代理对参数按字符集编码，长度预检与写入结果一致")
    void formUnicodeParametersShouldEncodeAndCheckLength() throws Exception {
        String value = "中文😀 a/b";
        String expected = "tag=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
        int serializedLength = expected.length();

        MockHttpServletRequest boundaryRequest = formRequest("UTF-8", "tag", value);
        RepeatReadRequestWrapper boundary = new RepeatReadRequestWrapper(boundaryRequest,
            serializedLength);
        assertThat(boundary.isBodyCached()).isTrue();
        assertThat(boundary.getContentAsString()).isEqualTo(expected);

        MockHttpServletRequest overLimitRequest = formRequest("UTF-8", "tag", value);
        assertThatThrownBy(
            () -> new RepeatReadRequestWrapper(overLimitRequest, serializedLength - 1))
            .isInstanceOf(RequestBodySizeExceededException.class);

        MockHttpServletRequest unboundedRequest = formRequest("UTF-8", "tag", value);
        RepeatReadRequestWrapper unbounded = new RepeatReadRequestWrapper(unboundedRequest);
        assertThat(unbounded.getContentAsString()).isEqualTo(expected);

        String isolatedSurrogate = "x" + (char) 0xD83D + "y";
        String isolatedExpected = "tag="
            + URLEncoder.encode(isolatedSurrogate, StandardCharsets.UTF_8);
        MockHttpServletRequest isolatedBoundaryRequest =
            formRequest("UTF-8", "tag", isolatedSurrogate);
        RepeatReadRequestWrapper isolatedBoundary = new RepeatReadRequestWrapper(
            isolatedBoundaryRequest, isolatedExpected.length());
        assertThat(isolatedBoundary.getContentAsString()).isEqualTo(isolatedExpected);
        MockHttpServletRequest isolatedOverRequest =
            formRequest("UTF-8", "tag", isolatedSurrogate);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(isolatedOverRequest,
            isolatedExpected.length() - 1))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("表单序列化长度边界按名称、等号与值逐段校验")
    void formSerializedBoundaryShouldBeCheckedSegmentBySegment() throws Exception {
        MockHttpServletRequest nameFilledRequest = formRequest("UTF-8", "a", "1");
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(nameFilledRequest, 1L))
            .isInstanceOf(RequestBodySizeExceededException.class);

        MockHttpServletRequest noValueRoomRequest = formRequest("UTF-8", "a", "1");
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(noValueRoomRequest, 2L))
            .isInstanceOf(RequestBodySizeExceededException.class);

        MockHttpServletRequest exactRequest = formRequest("UTF-8", "a", "1");
        RepeatReadRequestWrapper exact = new RepeatReadRequestWrapper(exactRequest, 3L);
        assertThat(exact.getContentAsString()).isEqualTo("a=1");

        MockHttpServletRequest longNameRequest = formRequest("UTF-8", "a".repeat(50), "1");
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(longNameRequest, 10L))
            .isInstanceOf(RequestBodySizeExceededException.class);

        MockHttpServletRequest longValueRequest = formRequest("UTF-8", "a", "x".repeat(50));
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(longValueRequest, 10L))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("表单多参数超出上限时预检拒绝且分号前后长度累计正确")
    void multipleFormSegmentsShouldCountSeparators() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form");
        request.setContentType("application/x-www-form-urlencoded");
        request.setCharacterEncoding("UTF-8");
        request.setContent(new byte[0]);
        request.addParameter("a", "1");
        request.addParameter("b", "2");

        RepeatReadRequestWrapper exact = new RepeatReadRequestWrapper(request, 7L);
        assertThat(exact.getContentAsString()).isEqualTo("a=1&b=2");

        MockHttpServletRequest overflowRequest = new MockHttpServletRequest("POST", "/form");
        overflowRequest.setContentType("application/x-www-form-urlencoded");
        overflowRequest.setCharacterEncoding("UTF-8");
        overflowRequest.setContent(new byte[0]);
        overflowRequest.addParameter("a", "1");
        overflowRequest.addParameter("b", "2");
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(overflowRequest, 6L))
            .isInstanceOf(RequestBodySizeExceededException.class);
    }

    @Test
    @DisplayName("缓存输入流支持可用字节、跳过、单字节与数组读取、关闭及监听器拒绝")
    void cachedInputStreamShouldSupportStandardOperations() throws Exception {
        byte[] body = "abcdef".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(jsonRequest(body));
        ServletInputStream stream = wrapper.getInputStream();

        assertThat(stream.available()).isEqualTo(body.length);
        assertThat(stream.skip(2)).isEqualTo(2);
        assertThat(stream.read()).isEqualTo('c');
        byte[] single = new byte[1];
        assertThat(stream.read(single)).isEqualTo(1);
        assertThat(single[0]).isEqualTo((byte) 'd');
        byte[] remaining = new byte[2];
        assertThat(stream.read(remaining, 0, 2)).isEqualTo(2);
        assertThat(remaining).isEqualTo("ef".getBytes(StandardCharsets.UTF_8));
        assertThat(stream.isFinished()).isTrue();
        assertThat(stream.read()).isEqualTo(-1);
        assertThatThrownBy(() -> stream.setReadListener(null))
            .isInstanceOf(UnsupportedOperationException.class);
        stream.close();
    }

    @Test
    @DisplayName("未知长度溢出透传流支持逐字节、数组、跳过、关闭与监听器拒绝")
    void overflowPassthroughStreamShouldSupportStandardOperations() throws Exception {
        byte[] body = "abcdef".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(
            unknownLengthRequest(new CountingServletInputStream(body, 2)), 3L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        ServletInputStream stream = wrapper.getInputStream();

        assertThat(stream.isFinished()).isFalse();
        assertThat(stream.read()).isEqualTo('a');
        assertThat(stream.skip(1)).isEqualTo(1);
        byte[] single = new byte[1];
        assertThat(stream.read(single)).isEqualTo(1);
        assertThat(single[0]).isEqualTo((byte) 'c');
        assertThat(stream.available()).isNotNegative();
        assertThat(stream.readAllBytes()).isEqualTo("def".getBytes(StandardCharsets.UTF_8));
        assertThat(stream.isFinished()).isTrue();
        assertThat(stream.read()).isEqualTo(-1);
        assertThatThrownBy(() -> stream.setReadListener(null))
            .isInstanceOf(UnsupportedOperationException.class);
        stream.close();
    }

    @Test
    @DisplayName("请求字符集声明为空时回退 UTF-8")
    void emptyCharacterEncodingShouldFallbackUtf8() throws Exception {
        byte[] body = "{\"msg\":\"中文\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test") {

            @Override
            public String getCharacterEncoding() {
                return "";
            }
        };
        request.setContentType("application/json");
        request.setContent(body);

        RepeatReadRequestWrapper wrapper = new RepeatReadRequestWrapper(request);

        assertThat(wrapper.getCharacterEncoding()).isEqualTo("UTF-8");
        assertThat(wrapper.getContentAsString()).isEqualTo("{\"msg\":\"中文\"}");
    }

    @Test
    @DisplayName("请求流偶发返回 0 字节时继续读取直到结束")
    void zeroReadChunksShouldBeSkipped() throws Exception {
        byte[] body = "abcdef".getBytes(StandardCharsets.UTF_8);
        ZeroFirstServletInputStream strictStream = new ZeroFirstServletInputStream(body);
        RepeatReadRequestWrapper strict = new RepeatReadRequestWrapper(
            unknownLengthRequest(strictStream), 100L);
        assertThat(strict.getContentAsString()).isEqualTo("abcdef");

        ZeroFirstServletInputStream softStream = new ZeroFirstServletInputStream(body);
        RepeatReadRequestWrapper soft = new RepeatReadRequestWrapper(
            unknownLengthRequest(softStream), 100L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(soft.getContentAsString()).isEqualTo("abcdef");
    }

    private MockHttpServletRequest formRequest(String encoding, String name, String value) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/form");
        request.setContentType("application/x-www-form-urlencoded");
        request.setCharacterEncoding(encoding);
        request.setContent(new byte[0]);
        request.addParameter(name, value);
        return request;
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

    /**
     * 模拟真实容器语义的表单请求：读取原始流后容器跳过正文参数解析，仅返回查询参数
     */
    private static final class FormContainerRequest extends MockHttpServletRequest {

        private final byte[] rawBody;

        private final CountingServletInputStream stream;

        private final Map<String, String[]> queryParameters;

        private final long declaredContentLength;

        private boolean usingInputStream;

        private boolean containerParsedBody;

        private int parameterMapCalls;

        FormContainerRequest(byte[] rawBody, Map<String, String[]> queryParameters,
            long declaredContentLength) {
            super("POST", "/form");
            setContentType("application/x-www-form-urlencoded");
            setCharacterEncoding("UTF-8");
            setContent(rawBody);
            this.rawBody = rawBody;
            this.stream = new CountingServletInputStream(rawBody, 10);
            this.queryParameters = queryParameters;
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
            this.usingInputStream = true;
            return this.stream;
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            this.parameterMapCalls++;
            if (this.usingInputStream) {
                return this.queryParameters;
            }
            this.containerParsedBody = true;
            this.stream.consumeAll();
            return mergeParameters(this.queryParameters,
                parseForm(new String(this.rawBody, StandardCharsets.UTF_8)));
        }

        @Override
        public String getParameter(String name) {
            return firstValue(this.getParameterMap().get(name));
        }

        @Override
        public String[] getParameterValues(String name) {
            String[] values = this.getParameterMap().get(name);
            return values == null ? null : values.clone();
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(this.getParameterMap().keySet());
        }

        boolean isContainerParsedBody() {
            return this.containerParsedBody;
        }

        int bytesRead() {
            return this.stream.bytesRead;
        }

        int parameterMapCalls() {
            return this.parameterMapCalls;
        }
    }

    private static String firstValue(String[] values) {
        return values == null || values.length == 0 ? null : values[0];
    }

    private static Map<String, String[]> mergeParameters(Map<String, String[]> query,
        Map<String, String[]> body) {
        Map<String, String[]> merged = new LinkedHashMap<>();
        query.forEach((name, values) -> merged.put(name, values.clone()));
        body.forEach((name, values) -> merged.merge(name, values.clone(),
            (left, right) -> concat(left, right)));
        return merged;
    }

    private static Map<String, String[]> parseForm(String form) {
        Map<String, String[]> parameters = new LinkedHashMap<>();
        for (String segment : form.split("&")) {
            if (segment.isEmpty()) {
                continue;
            }
            int separator = segment.indexOf('=');
            String name = URLDecoder.decode(
                separator < 0 ? segment : segment.substring(0, separator),
                StandardCharsets.UTF_8);
            String value = separator < 0 ? ""
                : URLDecoder.decode(segment.substring(separator + 1),
                    StandardCharsets.UTF_8);
            parameters.merge(name, new String[] {value}, (left, right) -> concat(left, right));
        }
        return parameters;
    }

    private static String[] concat(String[] left, String[] right) {
        String[] merged = new String[left.length + right.length];
        System.arraycopy(left, 0, merged, 0, left.length);
        System.arraycopy(right, 0, merged, left.length, right.length);
        return merged;
    }

    private static final class ZeroFirstServletInputStream extends ServletInputStream {

        private final byte[] data;

        private int position;

        private boolean returnedZero;

        ZeroFirstServletInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            return this.position >= this.data.length ? -1 : this.data[this.position++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (this.position >= this.data.length) {
                return -1;
            }
            if (!this.returnedZero) {
                this.returnedZero = true;
                return 0;
            }
            int count = Math.min(len, this.data.length - this.position);
            System.arraycopy(this.data, this.position, b, off, count);
            this.position += count;
            return count;
        }

        @Override
        public boolean isFinished() {
            return this.position >= this.data.length;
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
            this.bytesRead += this.data.length - this.position;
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

    private static final class StallingCharset extends Charset {

        StallingCharset() {
            super("stalling-test-charset", new String[0]);
        }

        @Override
        public boolean contains(Charset cs) {
            return cs == this;
        }

        @Override
        public CharsetDecoder newDecoder() {
            return StandardCharsets.UTF_8.newDecoder();
        }

        @Override
        public CharsetEncoder newEncoder() {
            return new StallingCharsetEncoder(this);
        }
    }

    private static final class StallingCharsetEncoder extends CharsetEncoder {

        StallingCharsetEncoder(Charset cs) {
            super(cs, 1.0f, 3.0f);
        }

        @Override
        protected CoderResult encodeLoop(CharBuffer in, ByteBuffer out) {
            return CoderResult.OVERFLOW;
        }
    }
}
