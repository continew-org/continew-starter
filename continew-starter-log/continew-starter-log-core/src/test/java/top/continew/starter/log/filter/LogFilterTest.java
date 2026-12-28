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
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;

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
}
