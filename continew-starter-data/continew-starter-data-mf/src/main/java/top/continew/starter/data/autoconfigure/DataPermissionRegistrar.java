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

import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

/**
 * 数据权限装配注册器：统一切面与方言的装配条件，并在全部单例创建后确定方言数据库类型。
 *
 * <p>过滤器 Bean 的存在性判断在所有自动配置解析完成后执行，切面与方言共用同一过滤器判定。
 * 方言数据库类型在全部单例初始化完成后从当前上下文的 MyBatis Flex 会话工厂或数据源检测，
 * 并写入 Flex 全局配置；受支持的数据库类型方言全部注册。{@code FlexDataSource} 的默认数据源
 * 路径不带 hint，全局默认类型优先取默认键在类型表中的声明类型，缺失时依次回退
 * {@code getDefaultDbType()} 与默认数据源实际检测，显式配置须与之一致；其余数据源按
 * 数据源 hint 命中对应方言，缺失的类型按实际数据源推断并回填到类型表，无法推断、无法回填或
 * 不受支持时启动失败。</p>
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

    /**
     * 从容器中获取唯一的数据权限过滤器
     *
     * @return 数据权限过滤器
     * @throws NoSuchBeanDefinitionException 未找到数据权限过滤器时抛出
     */
    private DataPermissionFilter resolveFilter() {
        DataPermissionFilter filter = beanFactory.getBeanProvider(DataPermissionFilter.class)
            .getIfAvailable();
        if (filter == null) {
            throw new NoSuchBeanDefinitionException(DataPermissionFilter.class,
                "DataPermissionFilter bean could not be resolved for data permission assembly.");
        }
        return filter;
    }

    /**
     * 解析最终使用的数据库类型，显式配置优先并与检测结果校验
     *
     * @return 数据库类型
     * @throws IllegalStateException 配置与检测结果不一致或无法检测数据库类型时抛出
     */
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

    /**
     * 检测当前上下文的数据库类型
     *
     * @return 检测到的数据库类型；配置了数据库类型但无法检测时返回 null
     */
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
        if (dataSource instanceof FlexDataSource flexDataSource) {
            return resolveFlexDataSourceDefaultDbType(flexDataSource);
        }
        try {
            return DbTypeUtil.getDbType(dataSource);
        } catch (RuntimeException e) {
            return handleDetectionFailure(e);
        }
    }

    /**
     * 优先从 MyBatis Flex 会话工厂获取数据源，否则查找唯一的数据源 Bean
     *
     * @return 数据源，未找到时返回 null
     */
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

    /**
     * 获取指定类型的唯一 Bean，存在多个时抛出异常
     *
     * @param <T>                   Bean 类型
     * @param beanType              Bean 类型
     * @return Bean 实例，不存在时返回 null
     * @throws IllegalStateException 存在多个同类型 Bean 时抛出
     */
    private <T> T findSingleBean(Class<T> beanType) {
        try {
            return beanFactory.getBeanProvider(beanType).getIfAvailable();
        } catch (NoUniqueBeanDefinitionException e) {
            throw new IllegalStateException(
                ("Multiple %s beans found while resolving data permission dialect db type; "
                    + "configure 'mybatis-flex.extension.pagination.db-type' explicitly.")
                    .formatted(beanType.getSimpleName()),
                e);
        }
    }

    /**
     * 解析 FlexDataSource 默认数据源的数据库类型
     *
     * @param flexDataSource MyBatis Flex 数据源
     * @return 默认数据源的数据库类型
     */
    private DbType resolveFlexDataSourceDefaultDbType(FlexDataSource flexDataSource) {
        Map<String, DbType> resolvedDbTypes = resolveFlexDataSourceDbTypes(flexDataSource);
        String defaultDataSourceKey = flexDataSource.getDefaultDataSourceKey();
        DbType defaultDbType = defaultDataSourceKey == null
            ? null
            : resolvedDbTypes.get(defaultDataSourceKey);
        if (defaultDbType == null) {
            defaultDbType = flexDataSource.getDefaultDbType();
        }
        if (defaultDbType == null) {
            return detectFlexDefaultDataSourceDbType(flexDataSource);
        }
        checkFlexDataSourceDbType("default", defaultDbType);
        return defaultDbType;
    }

    /**
     * 检测 FlexDataSource 默认数据源的数据库类型
     *
     * @param flexDataSource MyBatis Flex 数据源
     * @return 默认数据源的数据库类型
     */
    private DbType detectFlexDefaultDataSourceDbType(FlexDataSource flexDataSource) {
        DataSource defaultDataSource = flexDataSource.getDefaultDataSource();
        if (defaultDataSource == null) {
            return handleDetectionFailure(new IllegalStateException(
                "FlexDataSource default data source is missing"));
        }
        DbType defaultDbType;
        try {
            defaultDbType = DbTypeUtil.getDbType(defaultDataSource);
        } catch (RuntimeException e) {
            return handleDetectionFailure(e);
        }
        if (defaultDbType == null) {
            return handleDetectionFailure(new IllegalStateException(
                "Unable to determine db type for FlexDataSource default data source"));
        }
        checkFlexDataSourceDbType("default", defaultDbType);
        return defaultDbType;
    }

    /**
     * 解析 FlexDataSource 各数据源的数据库类型，缺失的类型按数据源推断并回填
     *
     * @param flexDataSource MyBatis Flex 数据源
     * @return 数据源键到数据库类型的映射
     */
    private Map<String, DbType> resolveFlexDataSourceDbTypes(FlexDataSource flexDataSource) {
        Map<String, DbType> resolvedDbTypes = new LinkedHashMap<>();
        Map<String, DbType> declaredDbTypes = flexDataSource.getDbTypeHashMap();
        if (declaredDbTypes == null) {
            return resolvedDbTypes;
        }
        Map<String, DataSource> dataSourceMap = flexDataSource.getDataSourceMap();
        for (Map.Entry<String, DbType> entry : declaredDbTypes.entrySet()) {
            String key = entry.getKey();
            DbType dbType = entry.getValue();
            if (dbType == null) {
                DataSource dataSource = dataSourceMap == null ? null : dataSourceMap.get(key);
                dbType = inferFlexDataSourceDbType(key, dataSource);
                backfillFlexDataSourceDbType(declaredDbTypes, key, dbType);
            }
            checkFlexDataSourceDbType(key, dbType);
            resolvedDbTypes.put(key, dbType);
        }
        return resolvedDbTypes;
    }

    /**
     * 将推断出的数据库类型回填到 FlexDataSource 的类型表
     *
     * @param declaredDbTypes       类型表
     * @param key                   数据源键
     * @param dbType                数据库类型
     * @throws IllegalStateException 类型表只读无法回填时抛出
     */
    private void backfillFlexDataSourceDbType(Map<String, DbType> declaredDbTypes, String key,
        DbType dbType) {
        try {
            declaredDbTypes.put(key, dbType);
        } catch (UnsupportedOperationException e) {
            throw new IllegalStateException(
                ("Unable to write inferred db type back into FlexDataSource entry '%s': "
                    + "db type map is read-only").formatted(key),
                e);
        }
    }

    /**
     * 根据数据源推断其数据库类型
     *
     * @param key                   数据源键
     * @param dataSource            数据源
     * @return 数据库类型
     * @throws IllegalStateException 无法推断数据库类型时抛出
     */
    private DbType inferFlexDataSourceDbType(String key, DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalStateException(
                "Unable to determine db type for FlexDataSource entry '%s': data source not found"
                    .formatted(key));
        }
        String failureMessage = ("Unable to determine db type for FlexDataSource entry '%s'; "
            + "bind an explicit db type to the data source or disable data permission")
            .formatted(key);
        DbType dbType;
        try {
            dbType = DbTypeUtil.getDbType(dataSource);
        } catch (RuntimeException e) {
            throw new IllegalStateException(failureMessage, e);
        }
        if (dbType == null) {
            throw new IllegalStateException(failureMessage);
        }
        return dbType;
    }

    /**
     * 校验数据权限方言是否支持指定数据源的数据库类型
     *
     * @param key                   数据源键
     * @param dbType                数据库类型
     * @throws IllegalStateException 数据库类型不受支持时抛出
     */
    private void checkFlexDataSourceDbType(String key, DbType dbType) {
        try {
            DataPermissionDialect.checkDbType(dbType);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                "Data permission dialect does not support db type in FlexDataSource: " + dbType
                    + " (data source '" + key + "')",
                e);
        }
    }

    /**
     * 处理数据库类型检测失败，显式配置了数据库类型时返回 null，否则抛出异常
     *
     * @param e 检测失败原因
     * @return 显式配置了数据库类型时返回 null
     * @throws IllegalStateException 未显式配置数据库类型时抛出
     */
    private DbType handleDetectionFailure(RuntimeException e) {
        if (configuredDbType != null) {
            return null;
        }
        throw new IllegalStateException(
            "Unable to detect database type for data permission dialect; configure "
                + "'mybatis-flex.extension.pagination.db-type' explicitly.",
            e);
    }

    /**
     * 判断容器中是否存在指定类型的 Bean 定义
     *
     * @param beanType Bean 类型
     * @return 是否存在
     */
    private boolean hasBeanDefinition(Class<?> beanType) {
        return beanFactory.getBeanNamesForType(beanType, true, false).length > 0;
    }

}
