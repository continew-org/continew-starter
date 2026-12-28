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

import com.mybatisflex.core.FlexGlobalConfig;
import com.mybatisflex.core.datasource.FlexDataSource;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DbTypeUtil;
import com.mybatisflex.core.dialect.DialectFactory;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.data.datapermission.DataPermissionAspect;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataPermissionFilter;

import javax.sql.DataSource;

/**
 * 数据权限装配注册器：统一切面与方言的装配条件，并在全部单例创建后确定方言数据库类型。
 *
 * <p>过滤器 Bean 的存在性判断放在所有自动配置解析完成后执行，避免更晚注册的过滤器只触发
 * 方言而缺失切面；方言数据库类型在全部单例初始化完成后从当前上下文的 MyBatis Flex 会话
 * 工厂或数据源检测，并将结果同步到 Flex 全局配置，避免多上下文复用时读取到陈旧的数据库
 * 类型。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class DataPermissionRegistrar implements BeanDefinitionRegistryPostProcessor, EnvironmentAware,
    BeanFactoryAware, InitializingBean, SmartInitializingSingleton {

    private static final String ASPECT_BEAN_NAME = "dataPermissionAspect";

    private Environment environment;
    private ConfigurableListableBeanFactory beanFactory;
    private DbType configuredDbType;
    private boolean dataPermissionAssembled;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory listableBeanFactory)) {
            throw new IllegalStateException(
                "DataPermissionRegistrar requires a ConfigurableListableBeanFactory");
        }
        this.beanFactory = listableBeanFactory;
    }

    @Override
    public void afterPropertiesSet() {
        MyBatisFlexExtensionProperties properties = Binder.get(environment)
            .bind(PropertiesConstants.MYBATIS_FLEX_EXTENSION,
                Bindable.of(MyBatisFlexExtensionProperties.class))
            .orElseGet(MyBatisFlexExtensionProperties::new);
        MyBatisFlexExtensionProperties.DataPermissionProperties dataPermissionProperties =
            properties.getDataPermission();
        if (dataPermissionProperties != null && !dataPermissionProperties.isEnabled()) {
            return;
        }
        if (!hasBeanDefinition(DataPermissionFilter.class)) {
            if (dataPermissionProperties != null && dataPermissionProperties
                .isExplicitlyEnabled()) {
                throw new NoSuchBeanDefinitionException(DataPermissionFilter.class,
                    "When 'mybatis-flex.extension.data-permission.enabled' is true, "
                        + "a DataPermissionFilter bean must be provided.");
            }
            return;
        }
        configuredDbType = properties.getPagination() == null
            ? null
            : properties.getPagination().getDbType();
        if (configuredDbType != null) {
            DataPermissionDialect.checkDbType(configuredDbType);
        }
        dataPermissionAssembled = true;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        if (!dataPermissionAssembled || hasBeanDefinition(DataPermissionAspect.class)) {
            return;
        }
        registry.registerBeanDefinition(ASPECT_BEAN_NAME,
            new RootBeanDefinition(DataPermissionAspect.class));
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        // 装配条件已在 afterPropertiesSet 统一确定，无需再调整 Bean 定义
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!dataPermissionAssembled) {
            return;
        }
        DataPermissionFilter filter = resolveFilter();
        DbType dbType = resolveDbType();
        DialectFactory.registerDialect(dbType, new DataPermissionDialect(filter, dbType));
        FlexGlobalConfig.getDefaultConfig().setDbType(dbType);
    }

    private DataPermissionFilter resolveFilter() {
        DataPermissionFilter filter = beanFactory.getBeanProvider(DataPermissionFilter.class)
            .getIfAvailable();
        if (filter == null) {
            throw new NoSuchBeanDefinitionException(DataPermissionFilter.class,
                "DataPermissionFilter bean could not be resolved for data permission assembly.");
        }
        return filter;
    }

    private DbType resolveDbType() {
        DbType detectedDbType = detectDbType();
        if (configuredDbType != null) {
            if (detectedDbType != null && detectedDbType != configuredDbType) {
                throw new IllegalStateException(
                    "Data permission dialect db type mismatch: configured '%s' but detected '%s'"
                        .formatted(configuredDbType, detectedDbType));
            }
            return configuredDbType;
        }
        if (detectedDbType == null) {
            throw new IllegalStateException(
                "Unable to detect database type for data permission dialect; configure "
                    + "'mybatis-flex.extension.pagination.db-type' explicitly or provide a "
                    + "detectable DataSource.");
        }
        DataPermissionDialect.checkDbType(detectedDbType);
        return detectedDbType;
    }

    private DbType detectDbType() {
        DataSource dataSource;
        try {
            dataSource = resolveDataSource();
        } catch (IllegalStateException e) {
            if (configuredDbType != null) {
                return null;
            }
            throw e;
        }
        if (dataSource == null) {
            return null;
        }
        return resolveDataSourceDbType(dataSource);
    }

    private DataSource resolveDataSource() {
        SqlSessionFactory sqlSessionFactory = findSingleBean(SqlSessionFactory.class);
        if (sqlSessionFactory != null && sqlSessionFactory.getConfiguration() != null
            && sqlSessionFactory.getConfiguration().getEnvironment() != null) {
            DataSource environmentDataSource = sqlSessionFactory.getConfiguration()
                .getEnvironment()
                .getDataSource();
            if (environmentDataSource != null) {
                return environmentDataSource;
            }
        }
        return findSingleBean(DataSource.class);
    }

    private <T> T findSingleBean(Class<T> beanType) {
        try {
            return beanFactory.getBeanProvider(beanType).getIfAvailable();
        } catch (NoUniqueBeanDefinitionException e) {
            throw new IllegalStateException(
                "Multiple %s beans found while resolving data permission dialect db type; "
                    + "configure 'mybatis-flex.extension.pagination.db-type' explicitly."
                        .formatted(beanType.getSimpleName()),
                e);
        }
    }

    private DbType resolveDataSourceDbType(DataSource dataSource) {
        try {
            if (dataSource instanceof FlexDataSource flexDataSource) {
                DbType dbType = flexDataSource.getDefaultDbType();
                if (dbType != null) {
                    return dbType;
                }
                DataSource defaultDataSource = flexDataSource.getDefaultDataSource();
                return defaultDataSource == null
                    ? null
                    : DbTypeUtil.getDbType(defaultDataSource);
            }
            return DbTypeUtil.getDbType(dataSource);
        } catch (RuntimeException e) {
            if (configuredDbType != null) {
                return null;
            }
            throw new IllegalStateException(
                "Unable to detect database type for data permission dialect; configure "
                    + "'mybatis-flex.extension.pagination.db-type' explicitly.",
                e);
        }
    }

    private boolean hasBeanDefinition(Class<?> beanType) {
        return beanFactory.getBeanNamesForType(beanType, true, false).length > 0;
    }

}
