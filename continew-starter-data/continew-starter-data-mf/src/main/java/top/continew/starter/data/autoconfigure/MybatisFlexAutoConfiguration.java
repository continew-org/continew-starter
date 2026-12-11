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

package top.continew.starter.data.autoconfigure;

import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.PropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.util.GeneralPropertySourceFactory;
import top.continew.starter.data.datapermission.DataPermissionAspect;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataPermissionFilter;

import jakarta.annotation.PostConstruct;

/**
 * MyBatis Flex 自动配置
 *
 * @author hellokaton
 * @since 2.0.2
 */
@AutoConfiguration
@EnableTransactionManagement(proxyTargetClass = true)
@EnableConfigurationProperties(MyBatisFlexExtensionProperties.class)
@ConditionalOnProperty(prefix = PropertiesConstants.MYBATIS_FLEX_EXTENSION,
    name = PropertiesConstants.ENABLED, havingValue = "true")
@PropertySource(value = "classpath:default-data-mybatis-flex.yml",
    factory = GeneralPropertySourceFactory.class)
public class MybatisFlexAutoConfiguration {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(MybatisFlexAutoConfiguration.class);

    private final MyBatisFlexExtensionProperties properties;
    private final ObjectProvider<DataPermissionFilter> dataPermissionFilterProvider;

    public MybatisFlexAutoConfiguration(MyBatisFlexExtensionProperties properties,
        ObjectProvider<DataPermissionFilter> dataPermissionFilterProvider) {
        this.properties = properties;
        this.dataPermissionFilterProvider = dataPermissionFilterProvider;
    }

    /**
     * 数据权限切面
     *
     * @return 数据权限切面
     * @since 3.1.0
     */
    @Bean
    @ConditionalOnBean(DataPermissionFilter.class)
    @ConditionalOnProperty(prefix = PropertiesConstants.MYBATIS_FLEX_EXTENSION_DATA_PERMISSION,
        name = PropertiesConstants.ENABLED, havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean
    public DataPermissionAspect dataPermissionAspect() {
        return new DataPermissionAspect();
    }

    @PostConstruct
    public void postConstruct() {
        LOGGER.debug(
            "[ContiNew Starter] - Auto Configuration 'MyBatis Flex' completed initialization.");
        MyBatisFlexExtensionProperties.DataPermissionProperties dpProps = properties
            .getDataPermission();
        DataPermissionFilter filter = dataPermissionFilterProvider.getIfAvailable();
        if (dpProps != null && dpProps.isEnabled()) {
            if (filter == null) {
                throw new NoSuchBeanDefinitionException(DataPermissionFilter.class,
                    "When 'mybatis-flex.extension.data-permission.enabled' is true, a DataPermissionFilter bean must be provided.");
            }
            registerDataPermissionDialect(filter);
            return;
        }
        // 未显式关闭数据权限且容器已提供 DataPermissionFilter 时自动注册方言，保持兼容
        if (dpProps == null && filter != null) {
            registerDataPermissionDialect(filter);
        }
    }

    private void registerDataPermissionDialect(DataPermissionFilter filter) {
        MyBatisFlexExtensionProperties.PaginationProperties pagination = properties.getPagination();
        DbType dbType = (pagination != null && pagination.getDbType() != null)
            ? pagination.getDbType()
            : DbType.MYSQL;
        DialectFactory.registerDialect(dbType, new DataPermissionDialect(filter, dbType));
    }

}
