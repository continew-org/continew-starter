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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mybatisflex.core.FlexGlobalConfig;
import com.mybatisflex.core.datasource.FlexDataSource;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import com.mybatisflex.core.dialect.IDialect;
import com.mybatisflex.core.query.CPI;
import com.mybatisflex.core.query.QueryWrapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.data.datapermission.DataPermission;
import top.continew.starter.data.datapermission.DataPermissionAspect;
import top.continew.starter.data.datapermission.DataPermissionCurrentUser;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataPermissionFilter;
import top.continew.starter.data.datapermission.DataScope;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;

/**
 * MyBatis Flex 自动配置契约测试。
 *
 * <p>固化装配契约：开关默认关闭须显式开启；未配置数据权限段或空对象时存在过滤器即兼容
 * 启用，显式关闭时切面与方言均不装配且不要求过滤器，显式启用缺少过滤器时快速失败；由更晚
 * 配置类注册的过滤器同样触发切面与方言装配；方言数据库类型优先按配置指定，未配置时从
 * MyBatis Flex 会话工厂或数据源检测，配置值与检测值冲突、类型不支持或无法可靠检测时快速
 * 失败且不回退 MYSQL；受支持的数据库类型方言全部注册，多数据源按实际数据源类型选取对应
 * 方言；代表性配置属性绑定与条件注解前缀一致。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@Isolated
class MybatisFlexAutoConfigurationContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(MybatisFlexAutoConfiguration.class));

    /**
     * 方言注册表与 Flex 全局数据库类型为 JVM 级静态状态，用例前后清空以保证隔离
     */
    @BeforeEach
    @AfterEach
    void resetStaticDataPermissionState() throws Exception {
        // 测试隔离的临时手段：DialectFactory 未提供移除已注册方言的公开 API，只能清空内部表
        Field dialectMapField = DialectFactory.class.getDeclaredField("dialectMap");
        dialectMapField.setAccessible(true);
        try {
            ((Map<?, ?>) dialectMapField.get(null)).clear();
        } finally {
            DialectFactory.clearHintDbType();
            FlexGlobalConfig.getDefaultConfig().setDbType(null);
        }
    }

    /**
     * imports 注册完整性：包内全部自动配置类均已登记进 AutoConfiguration.imports。
     */
    @Test
    void shouldRegisterAllAutoConfigurationClasses() {
        assertThat(AutoConfigurationImportsAssert.findUnregistered("top.continew.starter.data"))
            .isEmpty();
    }

    /**
     * 开关默认关闭：未显式开启时静默跳过，不注册任何 Bean。
     */
    @Test
    void shouldSkipSilentlyByDefault() {
        this.contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(MybatisFlexAutoConfiguration.class);
            assertThat(context).doesNotHaveBean(MyBatisFlexExtensionProperties.class);
        });
    }

    /**
     * 缺省配置下数据权限段缺失且未提供过滤器：不强制要求过滤器，切面与方言均不装配。
     */
    @Test
    void shouldRegisterWithoutFilterWhenDataPermissionSegmentMissing() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(MybatisFlexAutoConfiguration.class);
                assertThat(context).doesNotHaveBean(DataPermissionAspect.class);
                assertThat(context).doesNotHaveBean(DataPermissionFilter.class);
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 未配置数据权限段但提供过滤器时兼容启用，并从数据源检测数据库类型。
     */
    @Test
    void shouldCompatEnableWhenDataPermissionSegmentMissingAndFilterPresent() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, MybatisFlexAutoConfigurationContractTest::mysqlDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(MybatisFlexAutoConfiguration.class);
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertThat(context).hasSingleBean(DataPermissionFilter.class);
                assertThat(context.getBean(MyBatisFlexExtensionProperties.class).isEnabled())
                    .isTrue();
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 数据权限段为空对象且提供过滤器时仍兼容启用。
     */
    @Test
    void shouldCompatEnableWhenDataPermissionEmptyObjectAndFilterPresent() {
        withEmptyDataPermissionYaml(this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, MybatisFlexAutoConfigurationContractTest::mysqlDataSource))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 用户配置提供的 DataPermissionFilter 也能被统一装配识别并触发切面注册。
     */
    @Test
    void shouldRegisterAspectWhenFilterProvidedByUserConfiguration() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withUserConfiguration(FilterConfiguration.class)
            .withBean(DataSource.class, MybatisFlexAutoConfigurationContractTest::mysqlDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionFilter.class);
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 更晚的自动配置注册的过滤器同样触发切面与方言，二者装配条件保持一致。
     */
    @Test
    void shouldRegisterAspectAndDialectWhenFilterProvidedByLaterAutoConfiguration() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MybatisFlexAutoConfiguration.class,
                LaterFilterAutoConfiguration.class))
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=MYSQL")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionFilter.class);
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 用户自定义 DataPermissionAspect 时保留用户实例，不再注册默认切面。
     */
    @Test
    void shouldKeepUserDataPermissionAspectWhenPresent() {
        DataPermissionAspect userAspect = new DataPermissionAspect();
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=MYSQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataPermissionAspect.class, () -> userAspect)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertThat(context.getBean(DataPermissionAspect.class)).isSameAs(userAspect);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 显式关闭数据权限时，即使存在过滤器也不注册切面与方言。
     */
    @Test
    void shouldSkipAspectAndDialectWhenDataPermissionDisabledEvenWithFilter() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true",
            "mybatis-flex.extension.data-permission.enabled=false")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DataPermissionAspect.class);
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 显式关闭数据权限且无过滤器时正常跳过，不要求提供过滤器。
     */
    @Test
    void shouldSkipWithoutFilterWhenDataPermissionExplicitlyDisabled() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true",
            "mybatis-flex.extension.data-permission.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DataPermissionAspect.class);
                assertThat(context).doesNotHaveBean(DataPermissionFilter.class);
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 显式启用数据权限且提供过滤器时装配切面并按配置的数据库类型注册方言。
     */
    @Test
    void shouldBindDataPermissionPropertiesWhenExplicitlyEnabled() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.data-permission.enabled=true",
                "mybatis-flex.extension.pagination.db-type=POSTGRE_SQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                MyBatisFlexExtensionProperties properties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(properties.getDataPermission()).isNotNull();
                assertThat(properties.getDataPermission().isEnabled()).isTrue();
                assertThat(properties.getDataPermission().isExplicitlyEnabled()).isTrue();
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * 显式启用数据权限但缺少过滤器时应快速失败并暴露缺失 Bean。
     */
    @Test
    void shouldFailFastWhenDataPermissionExplicitlyEnabledWithoutFilter() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true",
            "mybatis-flex.extension.data-permission.enabled=true")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(BeanCreationException.class)
                    .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class);
            });
    }

    /**
     * 显式配置数据库类型时按配置值注册，不强制依赖数据源检测。
     */
    @Test
    void shouldRegisterDialectByExplicitlyConfiguredDbType() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=POSTGRE_SQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * 未配置数据库类型时从 Flex 会话工厂包装的数据源检测实际类型。
     */
    @Test
    void shouldInferDbTypeFromFlexSqlSessionFactory() {
        new ApplicationContextRunner()
            .withPropertyValues("mybatis-flex.extension.enabled=true")
            .withConfiguration(AutoConfigurations.of(
                com.mybatisflex.spring.boot.v4.MybatisFlexAutoConfiguration.class,
                MybatisFlexAutoConfiguration.class))
            .withBean(DataSource.class,
                MybatisFlexAutoConfigurationContractTest::postgresDataSource)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(cn.hutool.extra.spring.SpringUtil.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * 未配置数据库类型且无 Flex 会话工厂时从数据源检测实际类型。
     */
    @Test
    void shouldInferDbTypeFromDataSourceWhenFlexSqlSessionFactoryAbsent() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class,
                MybatisFlexAutoConfigurationContractTest::postgresDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * 配置的数据库类型与检测结果冲突时快速失败。
     */
    @Test
    void shouldFailOnConfiguredAndDetectedDbTypeMismatch() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=MYSQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class,
                MybatisFlexAutoConfigurationContractTest::postgresDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("Data permission dialect db type mismatch");
            });
    }

    /**
     * 数据权限不支持配置的数据库类型时启动失败。
     */
    @Test
    void shouldFailFastWhenConfiguredDbTypeUnsupported() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=ORACLE")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(BeanCreationException.class)
                    .hasRootCauseMessage(
                        "Data permission dialect does not support db type: ORACLE");
            });
    }

    /**
     * 未配置数据库类型时检测到不支持的数据库类型应启动失败。
     */
    @Test
    void shouldFailFastWhenDetectedDbTypeUnsupported() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> new DriverManagerDataSource(
                "jdbc:oracle:thin:@localhost:1521:test", "user", "password"))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Data permission dialect does not support db type: ORACLE");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 无法唯一判定数据源时显式配置的数据库类型优先，不因多数据源阻断启动。
     */
    @Test
    void shouldUseConfiguredDbTypeWhenMultipleDataSourcesPresent() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=POSTGRE_SQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean("mysqlDataSource", DataSource.class,
                MybatisFlexAutoConfigurationContractTest::mysqlDataSource)
            .withBean("postgresDataSource", DataSource.class,
                MybatisFlexAutoConfigurationContractTest::postgresDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * FlexDataSource 含 MySQL 与 PostgreSQL 混合数据源时，两种受支持方言均注册，按 hint
     * 选取对应方言并追加各自数据库方言的数据权限条件。
     */
    @Test
    void shouldRegisterBothDialectsAndApplyConditionsWhenFlexDataSourceHasMixedDbTypes()
        throws Throwable {
        DataPermissionAspect aspect = new DataPermissionAspect();
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenAnswer(invocation -> {
            assertHintedDataPermissionSql(DbType.MYSQL, "`sys_user`.`dept_id` = ?", "`sys_user`");
            assertHintedDataPermissionSql(DbType.POSTGRE_SQL,
                "CAST(\"sys_user\".\"dept_id\" AS TEXT)", "\"sys_user\"");
            return null;
        });
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class,
                MybatisFlexAutoConfigurationContractTest::deptFilter)
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.MYSQL,
                DbType.POSTGRE_SQL))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertThat(FlexGlobalConfig.getDefaultConfig().getDbType())
                    .isEqualTo(DbType.MYSQL);
                aspect.aroundMethod(joinPoint, permissionAnnotation());
            });
    }

    /**
     * FlexDataSource 混合数据源且显式配置副数据源类型时，按显式配置指定默认类型，不视为与
     * 默认数据源类型冲突，两种受支持方言均注册。
     */
    @Test
    void shouldUseConfiguredDbTypeWhenFlexDataSourceHasMixedSupportedDbTypes() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=POSTGRE_SQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.MYSQL,
                DbType.POSTGRE_SQL))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * FlexDataSource 包含不受支持的数据库类型时启动失败，显式配置默认类型也不豁免。
     */
    @Test
    void shouldFailFastWhenFlexDataSourceContainsUnsupportedDbType() {
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.db-type=MYSQL")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.MYSQL,
                DbType.ORACLE))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ORACLE")
                    .hasMessageContaining("FlexDataSource");
                assertNoDataPermissionDialect();
            });
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.MYSQL,
                DbType.ORACLE))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ORACLE")
                    .hasMessageContaining("FlexDataSource");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 未配置数据库类型且上下文没有可检测的数据源时明确失败，不得静默回退 MYSQL。
     */
    @Test
    void shouldFailWhenDbTypeCannotBeDetectedWithoutDataSource() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("Unable to detect database type");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 数据源无法提供数据库类型时明确失败，不得静默回退 MYSQL。
     */
    @Test
    void shouldFailWhenDataSourceCannotProvideDbType() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> mock(DataSource.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("Unable to detect database type");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 属性绑定：分页配置默认未设置（null），覆盖值生效；数据权限 enabled 三态语义正确。
     */
    @Test
    void shouldBindPaginationAndTriStateDataPermissionProperties() {
        MyBatisFlexExtensionProperties.DataPermissionProperties properties =
            new MyBatisFlexExtensionProperties.DataPermissionProperties();
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.isExplicitlyEnabled()).isFalse();
        properties.setEnabled(false);
        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.isExplicitlyEnabled()).isFalse();
        properties.setEnabled(true);
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.isExplicitlyEnabled()).isTrue();

        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .run(context -> {
                MyBatisFlexExtensionProperties boundProperties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(boundProperties.getPagination()).isNull();
                assertThat(boundProperties.getDataPermission()).isNull();
            });
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.max-limit=100")
            .run(context -> {
                MyBatisFlexExtensionProperties boundProperties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(boundProperties.getPagination()).isNotNull();
                assertThat(boundProperties.getPagination().getMaxLimit()).isEqualTo(100L);
            });
    }

    /**
     * 配置前缀常量与绑定/条件注解保持一致，避免常量与注解各自维护出现漂移。
     */
    @Test
    void shouldUseConsistentPropertyPrefixConstants() {
        assertThat(PropertiesConstants.MYBATIS_FLEX_EXTENSION).isEqualTo("mybatis-flex.extension");
        assertThat(PropertiesConstants.MYBATIS_FLEX_EXTENSION_DATA_PERMISSION)
            .isEqualTo("mybatis-flex.extension.data-permission");
        assertThat(MyBatisFlexExtensionProperties.class
            .getAnnotation(ConfigurationProperties.class).value())
            .isEqualTo(PropertiesConstants.MYBATIS_FLEX_EXTENSION);
        assertThat(MybatisFlexAutoConfiguration.class.getAnnotation(ConditionalOnProperty.class)
            .prefix()).isEqualTo(PropertiesConstants.MYBATIS_FLEX_EXTENSION);
        ConditionalOnProperty conditionalOnProperty = ConditionalOnEnabledDataPermission.class
            .getAnnotation(ConditionalOnProperty.class);
        assertThat(conditionalOnProperty.prefix())
            .isEqualTo(PropertiesConstants.MYBATIS_FLEX_EXTENSION_DATA_PERMISSION);
        assertThat(conditionalOnProperty.name()).containsExactly(PropertiesConstants.ENABLED);
        assertThat(conditionalOnProperty.havingValue()).isEqualTo("true");
        assertThat(conditionalOnProperty.matchIfMissing()).isTrue();
    }

    private static ApplicationContextRunner withEmptyDataPermissionYaml(
        ApplicationContextRunner runner) {
        return runner.withInitializer(context -> {
            YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
            ByteArrayResource resource = new ByteArrayResource(
                "mybatis-flex:\n  extension:\n    data-permission: {}\n"
                    .getBytes(StandardCharsets.UTF_8));
            try {
                for (PropertySource<?> propertySource : loader.load("empty-data-permission",
                    resource)) {
                    context.getEnvironment().getPropertySources().addFirst(propertySource);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static DataSource mysqlDataSource() {
        return new DriverManagerDataSource("jdbc:mysql://localhost:3306/test", "user", "password");
    }

    private static DataSource postgresDataSource() {
        return new DriverManagerDataSource("jdbc:postgresql://localhost:5432/test", "user",
            "password");
    }

    private static DataSource mixedFlexDataSource(DbType defaultDbType, DbType... otherDbTypes) {
        FlexDataSource flexDataSource = new FlexDataSource("default",
            mysqlDataSource(), defaultDbType, false);
        for (int i = 0; i < otherDbTypes.length; i++) {
            flexDataSource.addDataSource("follower-" + i, postgresDataSource(),
                otherDbTypes[i], false);
        }
        return flexDataSource;
    }

    private static DataPermissionFilter deptFilter() {
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId("1");
        user.setDeptId("10");
        user.setRoles(Set.of(new DataPermissionCurrentUser.CurrentUserRole("R1",
            DataScope.DEPT)));
        return new DataPermissionFilter() {

            @Override
            public boolean isFilter() {
                return true;
            }

            @Override
            public DataPermissionCurrentUser getCurrentUser() {
                return user;
            }
        };
    }

    private static void assertHintedDataPermissionSql(DbType hintDbType, String whereCondition,
        String tableFragment) {
        DialectFactory.setHintDbType(hintDbType);
        try {
            IDialect dialect = DialectFactory.getDialect();
            assertThat(dialect).isInstanceOf(DataPermissionDialect.class);
            QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
            String sql = dialect.forSelectByQuery(queryWrapper);
            assertThat(sql).contains(tableFragment).contains(whereCondition);
            assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    private static DataPermission permissionAnnotation() throws NoSuchMethodException {
        return MybatisFlexAutoConfigurationContractTest.class
            .getDeclaredMethod("deptPermission")
            .getAnnotation(DataPermission.class);
    }

    @DataPermission
    private void deptPermission() {
    }

    private static void assertRegisteredDialect(DbType dbType) {
        assertThat(FlexGlobalConfig.getDefaultConfig().getDbType()).isEqualTo(dbType);
        assertThat(DialectFactory.getDialect()).isInstanceOf(DataPermissionDialect.class);
        assertHintedDialectRegistered(DbType.MYSQL);
        assertHintedDialectRegistered(DbType.POSTGRE_SQL);
    }

    private static void assertHintedDialectRegistered(DbType dbType) {
        DialectFactory.setHintDbType(dbType);
        try {
            IDialect dialect = DialectFactory.getDialect();
            assertThat(dialect).isInstanceOf(DataPermissionDialect.class);
            QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
            String sql = dialect.forSelectByQuery(queryWrapper);
            if (dbType == DbType.POSTGRE_SQL) {
                assertThat(sql).contains("\"sys_user\"").doesNotContain("`");
            } else {
                assertThat(sql).contains("`sys_user`");
            }
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    private static void assertNoDataPermissionDialect() {
        assertHintedNoDataPermissionDialect(DbType.MYSQL);
        assertHintedNoDataPermissionDialect(DbType.POSTGRE_SQL);
    }

    private static void assertHintedNoDataPermissionDialect(DbType dbType) {
        DialectFactory.setHintDbType(dbType);
        try {
            assertThat(DialectFactory.getDialect())
                .isNotInstanceOf(DataPermissionDialect.class);
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    /**
     * 用户侧装配配置：只提供数据权限过滤器
     */
    @Configuration(proxyBeanMethods = false)
    static class FilterConfiguration {

        @Bean
        DataPermissionFilter dataPermissionFilter() {
            return mock(DataPermissionFilter.class);
        }
    }

    /**
     * 更晚装配的自动配置：只提供数据权限过滤器
     */
    @AutoConfiguration(after = MybatisFlexAutoConfiguration.class)
    static class LaterFilterAutoConfiguration {

        @Bean
        DataPermissionFilter dataPermissionFilter() {
            return mock(DataPermissionFilter.class);
        }
    }
}
