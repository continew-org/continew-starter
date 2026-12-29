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

package top.continew.starter.extension.datapermission.autoconfigure;

import com.baomidou.mybatisplus.extension.plugins.handler.DataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.ResolvableType;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.extension.datapermission.handler.DefaultDataPermissionHandler;
import top.continew.starter.extension.datapermission.handler.DefaultDataPermissionInterceptor;
import top.continew.starter.extension.datapermission.provider.DataPermissionUserDataProvider;

/**
 * 数据权限自动配置
 *
 * @author Charles7c
 * @since 2.7.0
 */
@AutoConfiguration
@EnableConfigurationProperties(DataPermissionProperties.class)
@ConditionalOnProperty(prefix = PropertiesConstants.DATA_PERMISSION,
    name = PropertiesConstants.ENABLED, havingValue = "true", matchIfMissing = true)
public class DataPermissionAutoConfiguration {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(DataPermissionAutoConfiguration.class);

    /**
     * 构造方法，仅由 Spring 容器创建实例
     */
    private DataPermissionAutoConfiguration() {
    }

    /**
     * 数据权限拦截器
     */
    @Bean
    @ConditionalOnMissingBean
    public DataPermissionInterceptor dataPermissionInterceptor(
        DataPermissionHandler dataPermissionHandler) {
        return new DefaultDataPermissionInterceptor(dataPermissionHandler);
    }

    /**
     * 数据权限处理器
     */
    @Bean
    @ConditionalOnMissingBean
    public DataPermissionHandler dataPermissionHandler(
        DataPermissionUserDataProvider dataPermissionUserDataProvider) {
        return new DefaultDataPermissionHandler(dataPermissionUserDataProvider);
    }

    /**
     * 数据权限用户数据提供者
     */
    @Bean
    @ConditionalOnMissingBean
    public DataPermissionUserDataProvider dataPermissionUserDataProvider() {
        if (LOGGER.isErrorEnabled()) {
            LOGGER.error(
                "[ContiNew Starter] - Consider defining a bean of type '{}' in your configuration.",
                ResolvableType
                    .forClass(DataPermissionUserDataProvider.class));
        }
        throw new NoSuchBeanDefinitionException(DataPermissionUserDataProvider.class);
    }

    static {
        LOGGER.debug(
            "[ContiNew Starter] - Auto Configuration 'DataPermission' completed initialization.");
    }
}
