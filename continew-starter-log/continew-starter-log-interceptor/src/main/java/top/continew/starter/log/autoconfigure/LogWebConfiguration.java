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

package top.continew.starter.log.autoconfigure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import top.continew.starter.core.constant.OrderedConstants;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.log.interceptor.LogInterceptor;
import top.continew.starter.log.model.LogProperties;

/**
 * 日志 Web 层配置（拦截器等）
 *
 * @author Charles7c
 * @since 2.16.0
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class LogWebConfiguration implements WebMvcConfigurer {

    private final LogProperties properties;
    private final LogInterceptor logInterceptor;

    /**
     * 使用日志配置与日志拦截器创建 Web 配置
     *
     * @param properties     日志配置
     * @param logInterceptor 日志拦截器
     */
    protected LogWebConfiguration(LogProperties properties, LogInterceptor logInterceptor) {
        this.properties = properties;
        this.logInterceptor = logInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this.logInterceptor)
            .addPathPatterns(StringConstants.PATH_PATTERN)
            .excludePathPatterns(properties.getExcludePatterns())
            .order(OrderedConstants.Interceptor.LOG_INTERCEPTOR);
    }
}
