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

package top.continew.starter.core.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import cn.hutool.extra.spring.SpringUtil;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.accept.ContentNegotiationManager;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring 工具类测试
 *
 * <p>
 * 路径匹配为纯逻辑断言；容器相关方法通过静态模拟 {@link SpringUtil} 提供受控上下文。
 * </p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class SpringUtilsTest {

    @Test
    @DisplayName("isMatch 支持 PathPattern 的 ** 通配")
    void shouldMatchDoubleWildcardPattern() {
        assertThat(SpringUtils.isMatch("/user/list", "/user/**")).isTrue();
        assertThat(SpringUtils.isMatch("/user/list/detail", "/user/**")).isTrue();
        assertThat(SpringUtils.isMatch("/role/list", "/user/**")).isFalse();
    }

    @Test
    @DisplayName("isMatch 支持 * 单层与 ? 单字符通配")
    void shouldMatchSingleWildcardPattern() {
        assertThat(SpringUtils.isMatch("/user/list", "/user/*")).isTrue();
        assertThat(SpringUtils.isMatch("/user/list/detail", "/user/*")).isFalse();
        assertThat(SpringUtils.isMatch("/user/1", "/user/?")).isTrue();
        assertThat(SpringUtils.isMatch("/user/12", "/user/?")).isFalse();
    }

    @Test
    @DisplayName("isMatch 精确模式要求路径全等")
    void shouldRequireExactMatchWithoutWildcard() {
        assertThat(SpringUtils.isMatch("/user", "/user")).isTrue();
        assertThat(SpringUtils.isMatch("/user/list", "/user")).isFalse();
    }

    @Test
    @DisplayName("isMatch 列表重载命中任一模式即匹配")
    void shouldMatchAnyPatternInList() {
        assertThat(SpringUtils.isMatch("/user/list", List.of("/role/**", "/user/**"))).isTrue();
        assertThat(SpringUtils.isMatch("/menu/list", List.of("/role/**", "/user/**"))).isFalse();
    }

    @Test
    @DisplayName("isMatch 可变参数重载命中任一模式即匹配")
    void shouldMatchAnyPatternInVarargs() {
        assertThat(SpringUtils.isMatch("/user/list", "/role/**", "/user/**")).isTrue();
        assertThat(SpringUtils.isMatch("/menu/list", "/role/**", "/user/**")).isFalse();
    }

    @Test
    @DisplayName("isMatchAnt 支持 Ant 风格双星跨层匹配")
    void shouldMatchAntStylePattern() {
        assertThat(SpringUtils.isMatchAnt("/user/list", "/user/*")).isTrue();
        assertThat(SpringUtils.isMatchAnt("/a/b/c.html", "/a/b/*")).isTrue();
        assertThat(SpringUtils.isMatchAnt("/a/b/c.html", "/a/*.html")).isFalse();
    }

    @Test
    @DisplayName("isMatchAnt 列表重载命中任一模式即匹配")
    void shouldMatchAnyAntPatternInList() {
        assertThat(SpringUtils.isMatchAnt("/user/list", List.of("/role/*", "/user/*"))).isTrue();
        assertThat(SpringUtils.isMatchAnt("/menu/list", List.of("/role/*", "/user/*"))).isFalse();
    }

    @Test
    @DisplayName("getBean 忽略 Bean 缺失异常时返回 null")
    void shouldReturnNullWhenIgnoreMissingBean() {
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil.when(() -> SpringUtil.getBean(String.class))
                .thenThrow(new NoSuchBeanDefinitionException(String.class));
            assertThat(SpringUtils.getBean(String.class, true)).isNull();
        }
    }

    @Test
    @DisplayName("getBean 不忽略 Bean 缺失异常时原样抛出")
    void shouldThrowWhenNotIgnoreMissingBean() {
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            NoSuchBeanDefinitionException missing = new NoSuchBeanDefinitionException(String.class);
            springUtil.when(() -> SpringUtil.getBean(String.class)).thenThrow(missing);
            Assertions.assertThatThrownBy(() -> SpringUtils.getBean(String.class, false))
                .isSameAs(missing);
        }
    }

    @Test
    @DisplayName("getProxy 从容器返回同类 Bean")
    void shouldReturnBeanFromContainer() {
        String proxy = "container-bean";
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil.when(() -> SpringUtil.getBean(String.class)).thenReturn(proxy);
            assertThat(SpringUtils.getProxy("target")).isEqualTo(proxy);
        }
    }

    @Test
    @DisplayName("deRegisterResourceHandler 按补全的路径模式移除既有映射")
    void shouldRemoveRegisteredResourceHandler() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        Map<Object, Object> handlerMap = new HashMap<>();
        handlerMap.put("/static/**", mock(ResourceHttpRequestHandler.class));
        // SimpleUrlHandlerMapping 的 handlerMap 在容器装配期填充，测试直接注入受控映射表
        ReflectionTestUtils.setField(mapping, "handlerMap", handlerMap);
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            ApplicationContext context = mock(ApplicationContext.class);
            when(context.getBean("resourceHandlerMapping", HandlerMapping.class))
                .thenReturn(mapping);
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);
            SpringUtils.deRegisterResourceHandler(Map.of("/static", "/data/static"));
            assertThat(mapping.getHandlerMap()).doesNotContainKey("/static/**");
        }
    }

    @Test
    @DisplayName("getHandlerMethod 对缺失处理器映射的请求返回 null")
    void shouldReturnNullWhenHandlerMappingMissing() {
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil
                .when(() -> SpringUtil.getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class))
                .thenThrow(new NoSuchBeanDefinitionException(RequestMappingHandlerMapping.class));
            assertThat(SpringUtils.getHandlerMethod(mock(HttpServletRequest.class))).isNull();
        }
    }

    @Test
    @DisplayName("getHandlerMethod 对无处理链的请求返回 null")
    void shouldReturnNullWhenNoHandlerChain() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        RequestMappingHandlerMapping handlerMapping = mock(RequestMappingHandlerMapping.class);
        when(handlerMapping.getHandler(request)).thenReturn(null);
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil
                .when(() -> SpringUtil.getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class))
                .thenReturn(handlerMapping);
            assertThat(SpringUtils.getHandlerMethod(request)).isNull();
        }
    }

    @Test
    @DisplayName("getHandlerMethod 对非 HandlerMethod 处理器返回 null")
    void shouldReturnNullWhenHandlerNotHandlerMethod() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        RequestMappingHandlerMapping handlerMapping = mock(RequestMappingHandlerMapping.class);
        when(handlerMapping.getHandler(request))
            .thenReturn(new HandlerExecutionChain(mock(ResourceHttpRequestHandler.class)));
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil
                .when(() -> SpringUtil.getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class))
                .thenReturn(handlerMapping);
            assertThat(SpringUtils.getHandlerMethod(request)).isNull();
        }
    }

    @Test
    @DisplayName("getHandlerMethod 返回 HandlerMethod 类型处理器")
    void shouldReturnHandlerMethod() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HandlerMethod handlerMethod = mock(HandlerMethod.class);
        RequestMappingHandlerMapping handlerMapping = mock(RequestMappingHandlerMapping.class);
        when(handlerMapping.getHandler(request))
            .thenReturn(new HandlerExecutionChain(handlerMethod));
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            springUtil
                .when(() -> SpringUtil.getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class))
                .thenReturn(handlerMapping);
            assertThat(SpringUtils.getHandlerMethod(request)).isSameAs(handlerMethod);
        }
    }

    @Test
    @DisplayName("registerResourceHandler 注册静态资源映射并移除旧映射")
    void shouldRegisterResourceHandler() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        Map<Object, Object> handlerMap = new HashMap<>();
        ResourceHttpRequestHandler oldHandler = mock(ResourceHttpRequestHandler.class);
        handlerMap.put("/static/**", oldHandler);
        ReflectionTestUtils.setField(mapping, "handlerMap", handlerMap);

        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            GenericWebApplicationContext context = new GenericWebApplicationContext();
            ServletContext servletContext = new MockServletContext();
            context.setServletContext(servletContext);
            context.getBeanFactory().registerSingleton("resourceHandlerMapping", mapping);
            context.getBeanFactory().registerSingleton("mvcContentNegotiationManager",
                new ContentNegotiationManager());
            context.getBeanFactory().registerSingleton("mvcUrlPathHelper", new UrlPathHelper());
            context.refresh();
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(Map.of("/static", "/data/static"));

            assertThat(mapping.getHandlerMap().get("/static/**")).isNotSameAs(oldHandler);
        }
    }

    @Test
    @DisplayName("deRegisterResourceHandler 对未注册模式保持映射表其余键不变")
    void shouldKeepOtherHandlersWhenRemoveAbsentPattern() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        ResourceHttpRequestHandler keptHandler = mock(ResourceHttpRequestHandler.class);
        Map<Object, Object> handlerMap = new HashMap<>();
        handlerMap.put("/static/**", keptHandler);
        // SimpleUrlHandlerMapping 的 handlerMap 在容器装配期填充，测试直接注入受控映射表
        ReflectionTestUtils.setField(mapping, "handlerMap", handlerMap);
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class)) {
            ApplicationContext context = mock(ApplicationContext.class);
            when(context.getBean("resourceHandlerMapping", HandlerMapping.class))
                .thenReturn(mapping);
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);
            SpringUtils.deRegisterResourceHandler(Map.of("/absent", "/data/absent"));
            assertThat(mapping.getHandlerMap()).containsKey("/static/**");
        }
    }

    private static GenericWebApplicationContext buildResourceHandlerContext(
        HandlerMapping mapping) {
        GenericWebApplicationContext context = new GenericWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getBeanFactory().registerSingleton("resourceHandlerMapping", mapping);
        context.getBeanFactory().registerSingleton("mvcContentNegotiationManager",
            new ContentNegotiationManager());
        context.getBeanFactory().registerSingleton("mvcUrlPathHelper", new UrlPathHelper());
        context.refresh();
        return context;
    }

    private static MockHttpServletRequest buildParsedRequest(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        ServletRequestPathUtils.parseAndCache(request);
        return request;
    }

    @Test
    @DisplayName("启用 PathPatternParser 时注册与注销同步清理 handlerMap、pathPatternHandlerMap 与路由匹配")
    void shouldRegisterAndDeregisterPathPatternHandlers() throws Exception {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setPatternParser(new PathPatternParser());
        ResourceHttpRequestHandler keptHandler = mock(ResourceHttpRequestHandler.class);
        mapping.registerHandler("/kept/**", keptHandler);
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class);
            GenericWebApplicationContext context = buildResourceHandlerContext(mapping)) {
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(Map.of("files///", "/data/files"));

            assertThat(mapping.getHandlerMap()).containsKey("/files/**").containsKey("/kept/**");
            assertThat(mapping.getPathPatternHandlerMap().keySet())
                .extracting(PathPattern::getPatternString)
                .contains("/files/**", "/kept/**");
            assertThat(mapping.getHandler(buildParsedRequest("/files/demo.png"))).isNotNull();

            SpringUtils.deRegisterResourceHandler(Map.of("/files/", "/data/files"));

            assertThat(mapping.getHandlerMap()).doesNotContainKey("/files/**")
                .containsKey("/kept/**");
            assertThat(mapping.getPathPatternHandlerMap().keySet())
                .extracting(PathPattern::getPatternString)
                .doesNotContain("/files/**")
                .contains("/kept/**");
            assertThat(mapping.getHandler(buildParsedRequest("/files/demo.png"))).isNull();
            assertThat(mapping.getHandler(buildParsedRequest("/kept/demo.png"))).isNotNull();
        }
    }

    @Test
    @DisplayName("重复注册同一路径替换为新处理器且不残留旧处理器")
    void shouldReplaceHandlerOnDuplicateRegistration() throws Exception {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setPatternParser(new PathPatternParser());
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class);
            GenericWebApplicationContext context = buildResourceHandlerContext(mapping)) {
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(Map.of("static", "/data/v1"));
            Object firstHandler = mapping.getHandlerMap().get("/static/**");
            assertThat(firstHandler).isInstanceOf(ResourceHttpRequestHandler.class);

            SpringUtils.registerResourceHandler(Map.of("/static/", "/data/v2"));
            Object secondHandler = mapping.getHandlerMap().get("/static/**");
            assertThat(secondHandler).isInstanceOf(ResourceHttpRequestHandler.class)
                .isNotSameAs(firstHandler);
            assertThat(mapping.getPathPatternHandlerMap().keySet())
                .extracting(PathPattern::getPatternString)
                .containsExactly("/static/**");
            assertThat(mapping.getPathPatternHandlerMap().values())
                .containsExactly(secondHandler);
            HandlerExecutionChain chain = mapping.getHandler(buildParsedRequest("/static/a.txt"));
            assertThat(chain).isNotNull();
            assertThat(chain.getHandler()).isSameAs(secondHandler);
        }
    }

    @Test
    @DisplayName("空映射与空白路径键值被忽略，不修改既有映射也不注册根通配")
    void shouldIgnoreEmptyAndBlankResourceHandlerEntries() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setPatternParser(new PathPatternParser());
        ResourceHttpRequestHandler keptHandler = mock(ResourceHttpRequestHandler.class);
        mapping.registerHandler("/kept/**", keptHandler);
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class);
            GenericWebApplicationContext context = buildResourceHandlerContext(mapping)) {
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(null);
            SpringUtils.registerResourceHandler(Map.of());
            SpringUtils.registerResourceHandler(Map.of("  ", "/data/blank"));
            SpringUtils.registerResourceHandler(Map.of("files", "  "));
            SpringUtils.deRegisterResourceHandler(null);
            SpringUtils.deRegisterResourceHandler(Map.of());
            SpringUtils.deRegisterResourceHandler(Map.of(" ", "/data/blank"));

            assertThat(mapping.getHandlerMap()).containsOnlyKeys("/kept/**");
            assertThat(mapping.getPathPatternHandlerMap().keySet())
                .extracting(PathPattern::getPatternString)
                .containsExactly("/kept/**");
        }
    }

    @Test
    @DisplayName("路径规范化折叠重复斜杠并补齐首尾斜杠")
    void shouldNormalizeSlashesWhenRegisteringAndDeregistering() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setPatternParser(new PathPatternParser());
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class);
            GenericWebApplicationContext context = buildResourceHandlerContext(mapping)) {
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(new HashMap<>(Map.of("files///", "/data/files",
                "//nested//dir//", "/data/nested", "  spaced  ", "/data/spaced")));
            assertThat(mapping.getHandlerMap())
                .containsOnlyKeys("/files/**", "/nested/dir/**", "/spaced/**");

            SpringUtils.deRegisterResourceHandler(new HashMap<>(Map.of("//files", "/data/files",
                "nested//dir/", "/data/nested", "spaced///", "/data/spaced")));
            assertThat(mapping.getHandlerMap()).isEmpty();
            assertThat(mapping.getPathPatternHandlerMap()).isEmpty();
        }
    }

    @Test
    @DisplayName("仅斜杠根路径映射到根通配 /** 并可通过斜杠变体注销")
    void shouldMapRootPathToRootWildcardAndDeregister() throws Exception {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setPatternParser(new PathPatternParser());
        try (MockedStatic<SpringUtil> springUtil = mockStatic(SpringUtil.class);
            GenericWebApplicationContext context = buildResourceHandlerContext(mapping)) {
            springUtil.when(SpringUtil::getApplicationContext).thenReturn(context);

            SpringUtils.registerResourceHandler(Map.of("/", "/data/root"));
            assertThat(mapping.getHandlerMap()).containsOnlyKeys("/**").doesNotContainKey("/*");
            assertThat(mapping.getHandler(buildParsedRequest("/demo.png"))).isNotNull();

            SpringUtils.deRegisterResourceHandler(Map.of("///", "/data/root"));
            assertThat(mapping.getHandlerMap()).isEmpty();
            assertThat(mapping.getPathPatternHandlerMap()).isEmpty();
            assertThat(mapping.getHandler(buildParsedRequest("/demo.png"))).isNull();
        }
    }
}
