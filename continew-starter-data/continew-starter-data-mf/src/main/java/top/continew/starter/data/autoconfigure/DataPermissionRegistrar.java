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

import java.util.LinkedHashSet;
import java.util.Set;
import javax.sql.DataSource;

/**
 * 数据权限装配注册器：统一切面与方言的装配条件，并在全部单例创建后确定方言数据库类型。
 *
 * <p>过滤器 Bean 的存在性判断在所有自动配置解析完成后执行，切面与方言共用同一过滤器判定。
 * 方言数据库类型在全部单例初始化完成后从当前上下文的 MyBatis Flex 会话工厂或数据源检测，
 * 并写入 Flex 全局配置；受支持的数据库类型方言全部注册，多数据源按实际数据源类型选取对应
 * 方言。</p>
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
        DialectFactory.registerDialect(DbType.MYSQL, new DataPermissionDialect(filter,
            DbType.MYSQL));
        DialectFactory.registerDialect(DbType.POSTGRE_SQL, new DataPermissionDialect(filter,
            DbType.POSTGRE_SQL));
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
        DetectedDbType detected = detectDbType();
        DbType detectedDbType = detected == null ? null : detected.defaultDbType();
        boolean multipleDbTypes = detected != null && detected.multiple();
        if (configuredDbType != null) {
            if (!multipleDbTypes && detectedDbType != null
                && detectedDbType != configuredDbType) {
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

    private DetectedDbType detectDbType() {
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

    private DetectedDbType resolveDataSourceDbType(DataSource dataSource) {
        if (dataSource instanceof FlexDataSource flexDataSource) {
            Set<DbType> dbTypes = validateFlexDataSourceDbTypes(flexDataSource);
            try {
                DbType defaultDbType = flexDataSource.getDefaultDbType();
                if (defaultDbType == null) {
                    DataSource defaultDataSource = flexDataSource.getDefaultDataSource();
                    defaultDbType = defaultDataSource == null
                        ? null
                        : DbTypeUtil.getDbType(defaultDataSource);
                }
                return new DetectedDbType(defaultDbType, dbTypes.size() > 1);
            } catch (RuntimeException e) {
                return handleDetectionFailure(e);
            }
        }
        try {
            return new DetectedDbType(DbTypeUtil.getDbType(dataSource), false);
        } catch (RuntimeException e) {
            return handleDetectionFailure(e);
        }
    }

    private DetectedDbType handleDetectionFailure(RuntimeException e) {
        if (configuredDbType != null) {
            return null;
        }
        throw new IllegalStateException(
            "Unable to detect database type for data permission dialect; configure "
                + "'mybatis-flex.extension.pagination.db-type' explicitly.",
            e);
    }

    private Set<DbType> validateFlexDataSourceDbTypes(FlexDataSource flexDataSource) {
        Set<DbType> dbTypes = new LinkedHashSet<>();
        for (DbType dbType : flexDataSource.getDbTypeHashMap().values()) {
            if (dbType == null) {
                continue;
            }
            try {
                DataPermissionDialect.checkDbType(dbType);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                    "Data permission dialect does not support db type in FlexDataSource: "
                        + dbType,
                    e);
            }
            dbTypes.add(dbType);
        }
        return dbTypes;
    }

    private boolean hasBeanDefinition(Class<?> beanType) {
        return beanFactory.getBeanNamesForType(beanType, true, false).length > 0;
    }

    /**
     * 检测到的数据库类型：默认数据源类型与是否存在多种类型
     *
     * @param defaultDbType 默认数据源的数据库类型
     * @param multiple      是否存在多种数据库类型
     */
    private record DetectedDbType(DbType defaultDbType, boolean multiple) {
    }
}
