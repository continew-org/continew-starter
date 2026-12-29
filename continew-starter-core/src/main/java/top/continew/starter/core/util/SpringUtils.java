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

import cn.hutool.core.text.CharSequenceUtil;
import cn.hutool.core.util.ReflectUtil;
import cn.hutool.extra.spring.SpringUtil;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.http.server.PathContainer;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.accept.ContentNegotiationManager;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import top.continew.starter.core.constant.StringConstants;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Spring 工具类
 *
 * @author Charles7c
 * @since 2.8.2
 */
public class SpringUtils {

    private static final AntPathMatcher ANT_PATH_MATCHER = new AntPathMatcher();
    private static final PathPatternParser PATH_PATTERN_PARSER = PathPatternParser.defaultInstance;
    private static final Object RESOURCE_HANDLER_LOCK = new Object();

    /**
     * 禁止实例化（工具类）
     */
    private SpringUtils() {
    }

    /**
     * 获取代理对象
     *
     * @param target 目标对象
     * @param <T>    目标对象类型
     * @return 代理对象
     * @since 2.8.2
     */
    public static <T> T getProxy(T target) {
        return (T) SpringUtil.getBean(target.getClass());
    }

    /**
     * 通过 class 获取 Bean
     *
     * @param <T>                Bean类型
     * @param clazz              Bean类
     * @param ignoreNoSuchBeanEx 是否忽略 {@link NoSuchBeanDefinitionException}
     * @return Bean对象
     * @see SpringUtil#getBean(Class)
     * @since 2.13.1
     */
    public static <T> T getBean(Class<T> clazz, boolean ignoreNoSuchBeanEx) {
        try {
            return SpringUtil.getBean(clazz);
        } catch (NoSuchBeanDefinitionException e) {
            if (ignoreNoSuchBeanEx) {
                return null;
            }
            throw e;
        }
    }

    /**
     * 路径是否匹配
     *
     * @param path     路径
     * @param patterns 匹配模式列表
     * @return 是否匹配
     * @since 2.6.0
     */
    public static boolean isMatch(String path, List<String> patterns) {
        return patterns.stream().anyMatch(pattern -> isMatch(path, pattern));
    }

    /**
     * 路径是否匹配
     *
     * @param path     路径
     * @param patterns 匹配模式列表
     * @return 是否匹配
     * @since 2.6.0
     */
    public static boolean isMatch(String path, String... patterns) {
        return Arrays.stream(patterns).anyMatch(pattern -> isMatch(path, pattern));
    }

    /**
     * 路径是否匹配
     *
     * @param path    路径
     * @param pattern 匹配模式
     * @return 是否匹配
     * @since 2.4.0
     */
    public static boolean isMatch(String path, String pattern) {
        PathPattern pathPattern = PATH_PATTERN_PARSER.parse(pattern);
        PathContainer pathContainer = PathContainer.parsePath(path);
        return pathPattern.matches(pathContainer);
    }

    /**
     * 路径是否匹配 - Ant 风格
     *
     * @param path    路径
     * @param pattern 匹配模式
     * @return 是否匹配
     * @author echo
     * @since 2.15.0
     */
    public static boolean isMatchAnt(String path, String pattern) {
        return ANT_PATH_MATCHER.match(pattern, path);
    }

    /**
     * 路径是否匹配 - Ant 风格
     *
     * @param path     路径
     * @param patterns 匹配模式列表
     * @return 是否匹配
     * @author echo
     * @since 2.15.0
     */
    public static boolean isMatchAnt(String path, List<String> patterns) {
        return patterns.stream().anyMatch(pattern -> isMatchAnt(path, pattern));
    }

    /**
     * 取消注册静态资源映射
     *
     * <p>
     * 路径按键值规范化为以 {@code /} 开头、以 {@code /**} 结尾的模式；仅由斜杠组成的根路径对应
     * {@code /**}。映射为空或键为空白时忽略。
     * </p>
     *
     * @param handlerMap 静态资源映射
     */
    public static void deRegisterResourceHandler(Map<String, String> handlerMap) {
        if (handlerMap == null || handlerMap.isEmpty()) {
            return;
        }
        List<String> pathPatterns = handlerMap.keySet().stream()
            .filter(CharSequenceUtil::isNotBlank)
            .map(SpringUtils::normalizeResourcePattern)
            .toList();
        if (pathPatterns.isEmpty()) {
            return;
        }
        synchronized (RESOURCE_HANDLER_LOCK) {
            ApplicationContext applicationContext = SpringUtil.getApplicationContext();
            final HandlerMapping resourceHandlerMapping = applicationContext
                .getBean("resourceHandlerMapping", HandlerMapping.class);
            for (String pathPattern : pathPatterns) {
                removeRegisteredHandler(resourceHandlerMapping, pathPattern);
            }
        }
    }

    /**
     * 注册静态资源映射
     *
     * <p>
     * 路径按键值规范化为以 {@code /} 开头、以 {@code /**} 结尾的模式；仅由斜杠组成的根路径对应
     * {@code /**}。映射为空或键值为空白时忽略。
     * </p>
     *
     * @param handlerMap 静态资源映射
     */
    public static void registerResourceHandler(Map<String, String> handlerMap) {
        if (handlerMap == null || handlerMap.isEmpty()) {
            return;
        }
        List<Map.Entry<String, String>> entries = handlerMap.entrySet().stream()
            .filter(entry -> !CharSequenceUtil.hasBlank(entry.getKey(), entry.getValue()))
            .toList();
        if (entries.isEmpty()) {
            return;
        }
        synchronized (RESOURCE_HANDLER_LOCK) {
            ApplicationContext applicationContext = SpringUtil.getApplicationContext();
            final HandlerMapping resourceHandlerMapping = applicationContext
                .getBean("resourceHandlerMapping", HandlerMapping.class);
            final ServletContext servletContext = applicationContext.getBean(ServletContext.class);
            final ContentNegotiationManager contentNegotiationManager = applicationContext
                .getBean("mvcContentNegotiationManager", ContentNegotiationManager.class);
            // mvcUrlPathHelper 在 Spring 7.0 标记 forRemoval，显式传递以保持相对路径编码语义，
            // 随 Spring 移除该构造器时一并迁移
            final UrlPathHelper urlPathHelper =
                applicationContext.getBean("mvcUrlPathHelper", UrlPathHelper.class);
            final ResourceHandlerRegistry resourceHandlerRegistry = new ResourceHandlerRegistry(
                applicationContext, servletContext, contentNegotiationManager, urlPathHelper);
            for (Map.Entry<String, String> entry : entries) {
                String pathPattern = normalizeResourcePattern(entry.getKey());
                String resourceLocations = CharSequenceUtil
                    .appendIfMissing(entry.getValue().trim(), StringConstants.SLASH);
                resourceHandlerRegistry.addResourceHandler(pathPattern)
                    .addResourceLocations("file:" + resourceLocations);
            }
            final SimpleUrlHandlerMapping additionalMapping = ReflectUtil
                .<SimpleUrlHandlerMapping>invoke(resourceHandlerRegistry, "getHandlerMapping");
            if (additionalMapping == null) {
                return;
            }
            final Map<String, ?> additionalUrlsByPattern = additionalMapping.getUrlMap();
            for (String pathPattern : additionalUrlsByPattern.keySet()) {
                removeRegisteredHandler(resourceHandlerMapping, pathPattern);
            }
            registerHandlers(resourceHandlerMapping, additionalUrlsByPattern);
        }
    }

    /**
     * 将资源路径规范化为以斜杠开头、以路径通配符结尾且无重复斜杠的模式
     *
     * @param rawPath 原始资源路径
     * @return 规范化后的路径模式
     */
    private static String normalizeResourcePattern(String rawPath) {
        String normalized = collapseSlashes(rawPath.trim());
        while (normalized.endsWith(StringConstants.SLASH)) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        normalized = CharSequenceUtil.prependIfMissing(normalized, StringConstants.SLASH);
        if (StringConstants.SLASH.equals(normalized)) {
            return StringConstants.PATH_PATTERN;
        }
        return CharSequenceUtil.appendIfMissing(normalized, StringConstants.PATH_PATTERN);
    }

    /**
     * 合并路径中连续的斜杠
     *
     * @param path 原始路径
     * @return 合并后的路径
     */
    private static String collapseSlashes(String path) {
        StringBuilder builder = new StringBuilder(path.length());
        for (int i = 0; i < path.length(); i++) {
            char current = path.charAt(i);
            if (current == StringConstants.SLASH.charAt(0) && !builder.isEmpty()
                && builder.charAt(builder.length() - 1) == StringConstants.SLASH.charAt(0)) {
                continue;
            }
            builder.append(current);
        }
        return builder.toString();
    }

    /**
     * 注销资源处理器映射中已注册的路径处理器
     *
     * @param resourceHandlerMapping 资源处理器映射
     * @param pathPattern            待注销的路径模式
     */
    private static void removeRegisteredHandler(HandlerMapping resourceHandlerMapping,
        String pathPattern) {
        if (resourceHandlerMapping instanceof AbstractUrlHandlerMapping urlHandlerMapping) {
            urlHandlerMapping.unregisterHandler(pathPattern);
            return;
        }
        Map<?, ?> oldHandlersByPath = (Map<?, ?>) ReflectUtil
            .getFieldValue(resourceHandlerMapping, "handlerMap");
        if (oldHandlersByPath != null) {
            oldHandlersByPath.remove(pathPattern);
        }
    }

    /**
     * 将额外路径处理器注册到资源处理器映射
     *
     * @param resourceHandlerMapping    资源处理器映射
     * @param additionalUrlsByPattern   路径模式与处理器映射
     */
    private static void registerHandlers(HandlerMapping resourceHandlerMapping,
        Map<String, ?> additionalUrlsByPattern) {
        if (resourceHandlerMapping instanceof AbstractUrlHandlerMapping urlHandlerMapping) {
            additionalUrlsByPattern.forEach(urlHandlerMapping::registerHandler);
            return;
        }
        ReflectUtil.<Void>invoke(resourceHandlerMapping, "registerHandlers",
            additionalUrlsByPattern);
    }

    /**
     * 获取处理器方法
     *
     * @param request 请求
     * @return 处理器方法
     * @since 2.14.0
     */
    public static HandlerMethod getHandlerMethod(HttpServletRequest request) {
        try {
            RequestMappingHandlerMapping handlerMapping = SpringUtil
                .getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            HandlerExecutionChain handlerExecutionChain = handlerMapping.getHandler(request);
            // 检查是否存在处理链
            if (handlerExecutionChain == null) {
                return null;
            }
            // 获取处理器
            Object handler = handlerExecutionChain.getHandler();
            if (handler instanceof HandlerMethod handlerMethod) {
                return handlerMethod;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
