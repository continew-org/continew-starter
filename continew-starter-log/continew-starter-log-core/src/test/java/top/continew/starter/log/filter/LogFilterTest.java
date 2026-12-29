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

package top.continew.starter.log.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import top.continew.starter.core.wrapper.RepeatReadRequestWrapper;
import top.continew.starter.core.wrapper.RepeatReadResponseWrapper;
import top.continew.starter.log.model.LogProperties;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 日志过滤器测试
 *
 * @author Charles7c
 * @since 3.0.0
 */
class LogFilterTest {

    /**
     * 请求路径等于配置的错误路径时不过滤
     */
    @Test
    @DisplayName("请求路径等于配置的错误路径时不过滤")
    void shouldNotFilterConfiguredErrorPath() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("spring.web.error.path", "/custom-error");
        LogFilter filter = new LogFilter(new LogProperties(), environment);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/custom-error");

        assertThat(filter.isNotFilter(request)).isTrue();
    }

    /**
     * 未配置错误路径时按默认值 /error 放行
     */
    @Test
    @DisplayName("未配置错误路径时默认放行 /error")
    void shouldNotFilterDefaultErrorPath() {
        LogFilter filter = new LogFilter(new LogProperties(), new MockEnvironment());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");

        assertThat(filter.isNotFilter(request)).isTrue();
    }

    /**
     * 普通请求仍然过滤
     */
    @Test
    @DisplayName("普通请求仍然过滤")
    void shouldFilterNormalRequest() {
        LogFilter filter = new LogFilter(new LogProperties(), new MockEnvironment());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users");

        assertThat(filter.isNotFilter(request)).isFalse();
    }

    /**
     * 错误路径请求不包装请求与响应，直接放行
     */
    @Test
    @DisplayName("错误路径请求不包装请求与响应")
    void shouldPassThroughErrorPathWithoutWrapping() throws Exception {
        LogFilter filter = new LogFilter(new LogProperties(), new MockEnvironment());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    /**
     * 正常请求按配置的请求与响应缓存上限包装，并复用已包装的请求响应实例
     */
    @Test
    @DisplayName("按配置上限包装请求响应并复用已包装实例")
    void shouldWrapRequestAndResponseWithConfiguredLimits() throws Exception {
        LogProperties properties = new LogProperties();
        properties.setMaxRequestBodyCacheBytes(5);
        properties.setMaxResponseBodyCacheBytes(5);
        LogFilter filter = new LogFilter(properties, new MockEnvironment());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/users");
        request.setContentType("application/json");
        byte[] payload = "123456".getBytes(StandardCharsets.UTF_8);
        request.setContent(payload);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        ArgumentCaptor<HttpServletRequest> requestCaptor =
            ArgumentCaptor.forClass(HttpServletRequest.class);
        ArgumentCaptor<HttpServletResponse> responseCaptor =
            ArgumentCaptor.forClass(HttpServletResponse.class);
        verify(chain).doFilter(requestCaptor.capture(), responseCaptor.capture());
        RepeatReadRequestWrapper wrappedRequest =
            (RepeatReadRequestWrapper) requestCaptor.getValue();
        RepeatReadResponseWrapper wrappedResponse =
            (RepeatReadResponseWrapper) responseCaptor.getValue();
        assertThat(wrappedRequest.isBodyCached()).isFalse();
        assertThat(wrappedRequest.getInputStream().readAllBytes()).isEqualTo(payload);
        wrappedResponse.getOutputStream().write("123456".getBytes(StandardCharsets.UTF_8));
        assertThat(wrappedResponse.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray())
            .isEqualTo("123456".getBytes(StandardCharsets.UTF_8));

        RepeatReadRequestWrapper preWrappedRequest = new RepeatReadRequestWrapper(request, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        RepeatReadResponseWrapper preWrappedResponse =
            new RepeatReadResponseWrapper(response, 1024);
        FilterChain reuseChain = mock(FilterChain.class);
        filter.doFilter(preWrappedRequest, preWrappedResponse, reuseChain);

        verify(reuseChain).doFilter(preWrappedRequest, preWrappedResponse);
    }

    /**
     * 默认软模式包装已知长度表单请求后下游参数解析可用且正文可重读
     */
    @Test
    @DisplayName("默认软模式包装已知长度表单请求后下游参数解析可用且正文可重读")
    void shouldKeepFormParametersAvailableInSoftMode() throws Exception {
        byte[] rawBody = "tag=a&tag=b&name=%E4%B8%AD%E6%96%87".getBytes(
            StandardCharsets.UTF_8);
        FormRequest request = new FormRequest(rawBody);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();
        FilterChain chain = (req, resp) -> {
            HttpServletRequest wrapped = (HttpServletRequest) req;
            captured.set(wrapped);
            assertThat(wrapped.getParameter("name")).isEqualTo("中文");
            assertThat(wrapped.getParameterValues("tag")).containsExactly("a", "b");
        };

        new LogFilter(new LogProperties(), new MockEnvironment()).doFilter(request, response,
            chain);

        RepeatReadRequestWrapper wrapped = (RepeatReadRequestWrapper) captured.get();
        assertThat(wrapped.isBodyCached()).isTrue();
        assertThat(wrapped.getContentAsString()).isEqualTo("tag=a&tag=b&name=%E4%B8%AD%E6%96%87");
        assertThat(wrapped.getInputStream().readAllBytes()).isEqualTo(rawBody);
    }

    /**
     * 配置的表单参数上限传递到请求包装器，超限正文参数被忽略
     */
    @Test
    @DisplayName("表单参数上限配置传递到请求包装器")
    void shouldApplyConfiguredFormParameterLimit() throws Exception {
        byte[] rawBody = "tag=a&tag=b&tag=c&tag=d".getBytes(StandardCharsets.UTF_8);
        FormRequest request = new FormRequest(rawBody);
        LogProperties properties = new LogProperties();
        properties.setMaxFormParameterCount(3);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();
        FilterChain chain = (req, resp) -> {
            HttpServletRequest wrapped = (HttpServletRequest) req;
            captured.set(wrapped);
            assertThat(wrapped.getParameterValues("tag")).containsExactly("a", "b", "c");
        };

        new LogFilter(properties, new MockEnvironment()).doFilter(request, response, chain);

        assertThat(captured.get()).isNotNull();
    }

    /**
     * 模拟真实容器语义的表单请求：读取原始流后仅返回查询参数
     */
    private static final class FormRequest extends MockHttpServletRequest {

        private final byte[] rawBody;

        private boolean usingInputStream;

        FormRequest(byte[] rawBody) {
            super("POST", "/api/form");
            setContentType("application/x-www-form-urlencoded");
            setCharacterEncoding("UTF-8");
            setContent(rawBody);
            this.rawBody = rawBody;
        }

        @Override
        public int getContentLength() {
            return this.rawBody.length;
        }

        @Override
        public long getContentLengthLong() {
            return this.rawBody.length;
        }

        @Override
        public ServletInputStream getInputStream() {
            this.usingInputStream = true;
            return super.getInputStream();
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            return this.usingInputStream ? Collections.emptyMap() : this.bodyParameters();
        }

        @Override
        public String getParameter(String name) {
            String[] values = this.getParameterValues(name);
            return values == null || values.length == 0 ? null : values[0];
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

        private Map<String, String[]> bodyParameters() {
            Map<String, String[]> parameters = new LinkedHashMap<>();
            for (String segment : new String(this.rawBody, StandardCharsets.UTF_8).split("&")) {
                if (segment.isEmpty()) {
                    continue;
                }
                int separator = segment.indexOf('=');
                String name = URLDecoder.decode(separator < 0 ? segment
                    : segment.substring(0, separator), StandardCharsets.UTF_8);
                String value = separator < 0 ? ""
                    : URLDecoder.decode(segment.substring(separator + 1),
                        StandardCharsets.UTF_8);
                parameters.computeIfAbsent(name, key -> new String[0]);
                String[] existing = parameters.get(name);
                String[] merged = Arrays.copyOf(existing, existing.length + 1);
                merged[existing.length] = value;
                parameters.put(name, merged);
            }
            return parameters;
        }
    }
}
