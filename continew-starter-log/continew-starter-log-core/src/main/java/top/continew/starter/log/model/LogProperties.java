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

package top.continew.starter.log.model;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.util.SpringUtils;
import top.continew.starter.core.wrapper.RepeatReadRequestWrapper;
import top.continew.starter.core.wrapper.RepeatReadResponseWrapper;
import top.continew.starter.log.enums.Include;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 日志配置属性
 *
 * @author Charles7c
 * @since 1.1.0
 */
@ConfigurationProperties(PropertiesConstants.LOG)
public class LogProperties {

    /**
     * 是否启用
     */
    private boolean enabled = true;

    /**
     * 访问日志配置
     */
    @NestedConfigurationProperty
    private AccessLogProperties accessLog = new AccessLogProperties();

    /**
     * 包含信息
     */
    private Set<Include> includes = Include.defaultIncludes();

    /**
     * 放行路由
     */
    private List<String> excludePatterns = new ArrayList<>();

    /**
     * 请求体最大缓存字节数（0 表示不缓存请求体）
     */
    private int maxRequestBodyCacheBytes = RepeatReadRequestWrapper.DEFAULT_MAX_CACHE_BYTES;

    /**
     * 响应体最大缓存字节数（0 表示不缓存响应体）
     */
    private int maxResponseBodyCacheBytes = RepeatReadResponseWrapper.DEFAULT_MAX_CACHE_BYTES;

    /**
     * 表单参数最大个数（查询参数与正文参数合计）
     */
    private int maxFormParameterCount = RepeatReadRequestWrapper.DEFAULT_MAX_FORM_PARAMETER_COUNT;

    /**
     * 是否启用日志记录
     *
     * @return 是否启用
     */
    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Set<Include> getIncludes() {
        return includes;
    }

    public void setIncludes(Set<Include> includes) {
        this.includes = includes;
    }

    public List<String> getExcludePatterns() {
        return excludePatterns;
    }

    public void setExcludePatterns(List<String> excludePatterns) {
        this.excludePatterns = excludePatterns;
    }

    /**
     * 获取请求体最大缓存字节数
     *
     * @return 请求体最大缓存字节数
     * @since 3.1.0
     */
    public int getMaxRequestBodyCacheBytes() {
        return maxRequestBodyCacheBytes;
    }

    /**
     * 设置请求体最大缓存字节数
     *
     * @param maxRequestBodyCacheBytes 请求体最大缓存字节数，不能为负
     * @throws IllegalArgumentException 上限为负
     * @since 3.1.0
     */
    public void setMaxRequestBodyCacheBytes(int maxRequestBodyCacheBytes) {
        if (maxRequestBodyCacheBytes < 0) {
            throw new IllegalArgumentException("maxRequestBodyCacheBytes must not be negative");
        }
        this.maxRequestBodyCacheBytes = maxRequestBodyCacheBytes;
    }

    /**
     * 获取响应体最大缓存字节数
     *
     * @return 响应体最大缓存字节数
     * @since 3.1.0
     */
    public int getMaxResponseBodyCacheBytes() {
        return maxResponseBodyCacheBytes;
    }

    /**
     * 设置响应体最大缓存字节数
     *
     * @param maxResponseBodyCacheBytes 响应体最大缓存字节数，不能为负
     * @throws IllegalArgumentException 上限为负
     * @since 3.1.0
     */
    public void setMaxResponseBodyCacheBytes(int maxResponseBodyCacheBytes) {
        if (maxResponseBodyCacheBytes < 0) {
            throw new IllegalArgumentException("maxResponseBodyCacheBytes must not be negative");
        }
        this.maxResponseBodyCacheBytes = maxResponseBodyCacheBytes;
    }

    /**
     * 获取表单参数最大个数
     *
     * @return 表单参数最大个数
     * @since 3.1.0
     */
    public int getMaxFormParameterCount() {
        return maxFormParameterCount;
    }

    /**
     * 设置表单参数最大个数
     *
     * @param maxFormParameterCount 表单参数最大个数，必须大于 0
     * @throws IllegalArgumentException 上限非正数
     * @since 3.1.0
     */
    public void setMaxFormParameterCount(int maxFormParameterCount) {
        if (maxFormParameterCount < 1) {
            throw new IllegalArgumentException("maxFormParameterCount must be positive");
        }
        this.maxFormParameterCount = maxFormParameterCount;
    }

    public AccessLogProperties getAccessLog() {
        return accessLog;
    }

    public void setAccessLog(AccessLogProperties accessLog) {
        this.accessLog = accessLog;
    }

    /**
     * 是否匹配放行路由
     *
     * @param uri 请求 URI
     * @return true: 匹配; false: 不匹配
     */
    public boolean isMatchExcludeUri(String uri) {
        return this.getExcludePatterns().stream()
            .anyMatch(pattern -> SpringUtils.isMatch(uri, pattern));
    }
}
