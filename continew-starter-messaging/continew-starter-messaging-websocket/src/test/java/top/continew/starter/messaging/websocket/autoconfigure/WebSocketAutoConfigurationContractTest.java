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

package top.continew.starter.messaging.websocket.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.ServletWebSocketHandlerRegistry;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import top.continew.starter.messaging.websocket.core.DefaultWebSocketHandler;
import top.continew.starter.messaging.websocket.core.WebSocketClientService;
import top.continew.starter.messaging.websocket.dao.DefaultWebSocketSessionDao;
import top.continew.starter.messaging.websocket.dao.WebSocketSessionDao;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.util.Arrays;
import java.util.HashMap;

/**
 * WebSocket 自动配置装配契约测试
 *
 * <p>本模块依赖 Servlet 环境（{@code @EnableWebSocket} 注册 {@code WebSocketConfigurer}），
 * 因此使用 {@code WebApplicationContextRunner} 而非普通 runner。装配存在一条硬性要求：
 * {@code WebSocketClientService} 必须由使用方提供，模块默认工厂方法直接抛出
 * {@code NoSuchBeanDefinitionException}，缺实现时应当启动失败而非静默放行，该语义在此固化。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class WebSocketAutoConfigurationContractTest {

    private static final String BASE_PACKAGE = "top.continew.starter.messaging.websocket";

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(WebSocketAutoConfiguration.class))
        .withBean(WebSocketClientService.class, () -> mock(WebSocketClientService.class));

    /**
     * 模块包内扫描到的自动配置类应全部登记进 imports 资源。
     */
    @Test
    void shouldRegisterAllAutoConfigurationsIntoImports() {
        assertThat(AutoConfigurationImportsAssert.findUnregistered(BASE_PACKAGE)).isEmpty();
    }

    /**
     * 默认启用（matchIfMissing）且使用方提供客户端服务时应完整装配。
     */
    @Test
    void shouldRegisterBeansByDefaultWithClientService() {
        this.contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(WebSocketConfigurer.class);
            assertThat(context).hasSingleBean(WebSocketSessionDao.class);
        });
    }

    /**
     * 缺少使用方客户端服务实现时应启动失败，不得静默放行。
     */
    @Test
    void shouldFailWhenClientServiceMissing() {
        WebApplicationContextRunner bareRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebSocketAutoConfiguration.class));
        bareRunner.run(context -> {
            assertThat(context.getStartupFailure()).isNotNull();
            assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class);
        });
    }

    @Test
    void shouldNotResolveClientServiceWhenCustomInterceptorHandlesHandshake() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebSocketAutoConfiguration.class))
            .withBean(HandshakeInterceptor.class, () -> mock(HandshakeInterceptor.class))
            .withBean("lazyClient", WebSocketClientService.class,
                () -> mock(WebSocketClientService.class),
                definition -> definition.setLazyInit(true))
            .run(context -> {
                assertThat(context).hasSingleBean(DefaultWebSocketHandler.class);
                assertThat(context).hasSingleBean(WebSocketConfigurer.class);
                assertThat(context.getBeanFactory().containsSingleton("lazyClient")).isFalse();
            });
    }

    /**
     * 显式关闭后应整体跳过装配，不得产生 WebSocket 侧 Bean。
     */
    @Test
    void shouldSkipWhenDisabled() {
        this.contextRunner.withPropertyValues("continew-starter.messaging.websocket.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(WebSocketConfigurer.class);
                assertThat(context).doesNotHaveBean(WebSocketSessionDao.class);
            });
    }

    /**
     * 使用方自定义会话 DAO 时应替换默认实现（@ConditionalOnMissingBean 退让）。
     */
    @Test
    void shouldUseCustomSessionDaoInsteadOfDefault() {
        WebSocketSessionDao customDao = mock(WebSocketSessionDao.class);
        this.contextRunner.withBean(WebSocketSessionDao.class, () -> customDao)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(WebSocketSessionDao.class);
                assertThat(context.getBean(WebSocketSessionDao.class)).isSameAs(customDao);
                assertThat(context.getBean(WebSocketSessionDao.class))
                    .isNotInstanceOf(DefaultWebSocketSessionDao.class);
            });
    }

    /**
     * path 配置应绑定到 WebSocket 属性。
     */
    @Test
    void shouldBindPathProperty() {
        this.contextRunner.withPropertyValues("continew-starter.messaging.websocket.path=/ws-test")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketProperties properties = context.getBean(WebSocketProperties.class);
                assertThat(properties.getPath()).isEqualTo("/ws-test");
            });
    }

    /**
     * allowed-origin-patterns 配置应绑定到 WebSocket 属性。
     */
    @Test
    void shouldBindAllowedOriginPatternsProperty() {
        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]=https://*.example.com",
            "continew-starter.messaging.websocket.allowed-origin-patterns[1]=http://localhost:[*]")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketProperties properties = context.getBean(WebSocketProperties.class);
                assertThat(properties.getAllowedOriginPatterns())
                    .containsExactly("https://*.example.com", "http://localhost:[*]");
            });
    }

    /**
     * 配置 allowed-origin-patterns 后应仅调用 setAllowedOriginPatterns，不得叠加默认 allowed-origins。
     */
    @Test
    void shouldApplyAllowedOriginPatternsInsteadOfAllowedOrigins() {
        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]=https://*.example.com")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandlerRegistration registration = registerWithMock(context);
                verify(registration).setAllowedOriginPatterns("https://*.example.com");
                verify(registration, never()).setAllowedOrigins(any(String[].class));
            });
    }

    /**
     * 未配置 allowed-origin-patterns 时应沿用 allowed-origins（默认 *）。
     */
    @Test
    void shouldApplyAllowedOriginsWhenPatternsEmpty() {
        this.contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            WebSocketHandlerRegistration registration = registerWithMock(context);
            verify(registration).setAllowedOrigins("*");
            verify(registration, never()).setAllowedOriginPatterns(any(String[].class));
        });
    }

    /**
     * allowed-origin-patterns 与 allowed-origins 均为空时，不放开跨域来源（仅同源）。
     */
    @Test
    void shouldSkipOriginRegistrationWhenBothEmpty() {
        this.contextRunner
            .withPropertyValues("continew-starter.messaging.websocket.allowed-origins=")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandlerRegistration registration = registerWithMock(context);
                verify(registration, never()).setAllowedOriginPatterns(any(String[].class));
                verify(registration, never()).setAllowedOrigins(any(String[].class));
            });
    }

    /**
     * 同时显式配置 allowed-origin-patterns 与 allowed-origins 时，仅 allowed-origin-patterns 生效。
     */
    @Test
    void shouldPreferAllowedOriginPatternsOverExplicitAllowedOrigins() {
        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]=https://*.example.com",
            "continew-starter.messaging.websocket.allowed-origins[0]=https://exact.example.com")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandlerRegistration registration = registerWithMock(context);
                verify(registration).setAllowedOriginPatterns("https://*.example.com");
                verify(registration, never()).setAllowedOrigins(any(String[].class));
            });
    }

    /**
     * allowed-origin-patterns 仅包含空白项时应回落至 allowed-origins，有效项应去除首尾空白。
     */
    @Test
    void shouldIgnoreBlankEntriesAndTrimValidOriginPatterns() {
        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]=   ",
            "continew-starter.messaging.websocket.allowed-origins[0]= https://app.example.com ")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandlerRegistration registration = registerWithMock(context);
                verify(registration, never()).setAllowedOriginPatterns(any(String[].class));
                verify(registration).setAllowedOrigins("https://app.example.com");
            });

        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]= https://*.example.com ",
            "continew-starter.messaging.websocket.allowed-origin-patterns[1]=  ")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandlerRegistration registration = registerWithMock(context);
                verify(registration).setAllowedOriginPatterns("https://*.example.com");
                verify(registration, never()).setAllowedOrigins(any(String[].class));
            });
    }

    /**
     * 编程式传入 null 列表或包含 null 元素的列表时应安全过滤，不抛出 NPE。
     */
    @Test
    void shouldHandleNullListAndNullElementsSafely() {
        WebSocketProperties nullPatternsProps = new WebSocketProperties();
        nullPatternsProps.setAllowedOriginPatterns(null);
        nullPatternsProps.setAllowedOrigins(Arrays.asList(null, " https://app.example.com "));
        WebSocketHandlerRegistration fallbackReg = registerDirect(nullPatternsProps);
        verify(fallbackReg, never()).setAllowedOriginPatterns(any(String[].class));
        verify(fallbackReg).setAllowedOrigins("https://app.example.com");

        WebSocketProperties nullElementProps = new WebSocketProperties();
        nullElementProps.setAllowedOriginPatterns(
            Arrays.asList(null, "  ", " https://*.example.com "));
        WebSocketHandlerRegistration patternReg = registerDirect(nullElementProps);
        verify(patternReg).setAllowedOriginPatterns("https://*.example.com");
        verify(patternReg, never()).setAllowedOrigins(any(String[].class));
    }

    /**
     * 经真实 ServletWebSocketHandlerRegistry 装配后，OriginHandshakeInterceptor 应按通配符放行并拒绝非白名单来源。
     */
    @Test
    void shouldMatchWildcardOriginThroughSpringOriginHandshakeInterceptor() {
        this.contextRunner.withPropertyValues(
            "continew-starter.messaging.websocket.allowed-origin-patterns[0]=https://*.example.com")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandler handler = context.getBean(WebSocketHandler.class);
                OriginHandshakeInterceptor originInterceptor = resolveOriginInterceptor(context);

                MockHttpServletResponse allowedResp = new MockHttpServletResponse();
                assertThat(originInterceptor.beforeHandshake(
                    new ServletServerHttpRequest(handshakeRequest("https://tenant-a.example.com")),
                    new ServletServerHttpResponse(allowedResp), handler, new HashMap<>()))
                    .isTrue();

                for (String rejectedOrigin : new String[] {"https://evil.other.com",
                    "https://evil-example.com", "http://tenant-a.example.com"}) {
                    MockHttpServletResponse rejectedResp = new MockHttpServletResponse();
                    assertThat(originInterceptor.beforeHandshake(
                        new ServletServerHttpRequest(handshakeRequest(rejectedOrigin)),
                        new ServletServerHttpResponse(rejectedResp), handler, new HashMap<>()))
                        .as("Origin %s 应被拦截", rejectedOrigin)
                        .isFalse();
                    assertThat(rejectedResp.getStatus()).isEqualTo(403);
                }
            });
    }

    /**
     * 两者均无有效项时，真实 OriginHandshakeInterceptor 仅放行同源握手并拒绝跨源请求。
     */
    @Test
    void shouldAllowOnlySameOriginWhenBothEmptyThroughSpringOriginInterceptor() {
        this.contextRunner
            .withPropertyValues("continew-starter.messaging.websocket.allowed-origins=")
            .run(context -> {
                assertThat(context).hasNotFailed();
                WebSocketHandler handler = context.getBean(WebSocketHandler.class);
                OriginHandshakeInterceptor originInterceptor = resolveOriginInterceptor(context);

                MockHttpServletResponse sameOriginResp = new MockHttpServletResponse();
                assertThat(originInterceptor.beforeHandshake(
                    new ServletServerHttpRequest(handshakeRequest("https://api.example.com")),
                    new ServletServerHttpResponse(sameOriginResp), handler, new HashMap<>()))
                    .isTrue();

                MockHttpServletResponse crossOriginResp = new MockHttpServletResponse();
                assertThat(originInterceptor.beforeHandshake(
                    new ServletServerHttpRequest(handshakeRequest("https://other.example.com")),
                    new ServletServerHttpResponse(crossOriginResp), handler, new HashMap<>()))
                    .isFalse();
                assertThat(crossOriginResp.getStatus()).isEqualTo(403);
            });
    }

    private OriginHandshakeInterceptor resolveOriginInterceptor(ApplicationContext context) {
        WebSocketConfigurer configurer = context.getBean(WebSocketConfigurer.class);
        ServletWebSocketHandlerRegistry registry = new ServletWebSocketHandlerRegistry();
        configurer.registerWebSocketHandlers(registry);

        SimpleUrlHandlerMapping mapping = (SimpleUrlHandlerMapping) registry.getHandlerMapping();
        WebSocketHttpRequestHandler requestHandler = (WebSocketHttpRequestHandler) mapping
            .getUrlMap()
            .get("/websocket");
        assertThat(requestHandler).isNotNull();
        return requestHandler.getHandshakeInterceptors()
            .stream()
            .filter(OriginHandshakeInterceptor.class::isInstance)
            .map(OriginHandshakeInterceptor.class::cast)
            .findFirst()
            .orElseThrow();
    }

    private WebSocketHandlerRegistration registerWithMock(ApplicationContext context) {
        WebSocketConfigurer configurer = context.getBean(WebSocketConfigurer.class);
        return executeRegistration(configurer);
    }

    private WebSocketHandlerRegistration registerDirect(WebSocketProperties properties) {
        WebSocketAutoConfiguration configuration = new WebSocketAutoConfiguration(properties);
        WebSocketConfigurer configurer = configuration.webSocketConfigurer(
            mock(WebSocketHandler.class), mock(HandshakeInterceptor.class));
        return executeRegistration(configurer);
    }

    private WebSocketHandlerRegistration executeRegistration(WebSocketConfigurer configurer) {
        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration registration = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(any(WebSocketHandler.class), eq("/websocket")))
            .thenReturn(registration);
        when(registration.addInterceptors(any(HandshakeInterceptor.class)))
            .thenReturn(registration);
        configurer.registerWebSocketHandlers(registry);
        return registration;
    }

    private MockHttpServletRequest handshakeRequest(String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/websocket");
        request.setScheme("https");
        request.setServerName("api.example.com");
        request.setServerPort(443);
        request.addHeader(HttpHeaders.ORIGIN, origin);
        return request;
    }
}
