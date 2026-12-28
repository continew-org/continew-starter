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
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.assertDefaultDataPermissionSql;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.assertHintedDataPermissionSql;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.assertNoDataPermissionDialect;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.assertRegisteredDialect;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.mixedFlexDataSource;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.mysqlDataSource;
import static top.continew.starter.data.autoconfigure.DataPermissionContractFixtures.postgresDataSource;

import com.mybatisflex.core.FlexGlobalConfig;
import com.mybatisflex.core.datasource.FlexDataSource;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import com.mybatisflex.core.dialect.IDialect;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import top.continew.starter.data.datapermission.DataPermissionFilter;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

/**
 * MyBatis Flex 自动配置契约测试。
 *
 * <p>固化装配契约：开关默认关闭须显式开启；未配置数据权限段或空对象时存在过滤器即兼容
 * 启用，显式关闭时切面与方言均不装配且不要求过滤器，显式启用缺少过滤器时快速失败；由更晚
 * 配置类注册的过滤器同样触发切面与方言装配；方言数据库类型在 {@code FlexDataSource} 场景
 * 优先取默认键在类型表中的声明类型，缺失时依次回退 {@code getDefaultDbType()} 与默认数据源
 * 实际检测，显式配置须与之一致，其余场景优先按配置指定、未配置时从
 * MyBatis Flex 会话工厂或数据源检测；配置值与检测值冲突、类型不支持、{@code FlexDataSource}
 * 条目类型缺失时按实际数据源推断回填，无法推断或无法可靠检测时快速失败且不回退 MYSQL；
 * 受支持的数据库类型方言全部注册，多数据源按实际数据源 hint 选取对应方言；代表性配置属性
 * 绑定与条件注解前缀一致。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class MybatisFlexAutoConfigurationContractTest {

    private static final String EXTENSION_ENABLED = "mybatis-flex.extension.enabled=true";
    private static final String DB_TYPE_MYSQL = "mybatis-flex.extension.pagination.db-type=MYSQL";
    private static final String DB_TYPE_POSTGRE_SQL =
        "mybatis-flex.extension.pagination.db-type=POSTGRE_SQL";
    private static final String DB_TYPE_ORACLE = "mybatis-flex.extension.pagination.db-type=ORACLE";
    private static final String DATA_PERMISSION_ENABLED =
        "mybatis-flex.extension.data-permission.enabled=true";
    private static final String DATA_PERMISSION_DISABLED =
        "mybatis-flex.extension.data-permission.enabled=false";
    private static final String DB_USER = "user";
    private static final String DB_PASSWORD = "password";
    private static final String DEFAULT_DATA_SOURCE_KEY = "default";
    private static final String FOLLOWER_DATA_SOURCE_KEY = "follower-0";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(MybatisFlexAutoConfiguration.class));

    private Map<DbType, IDialect> dialectMapSnapshot;
    private DbType dbTypeSnapshot;

    /**
     * 方言注册表与 Flex 全局数据库类型为 JVM 级静态状态，用例前快照、用例后恢复进入前状态
     */
    @BeforeEach
    void snapshotStaticDataPermissionState() throws Exception {
        dialectMapSnapshot = new LinkedHashMap<>(dialectMap());
        dbTypeSnapshot = FlexGlobalConfig.getDefaultConfig().getDbType();
        DialectFactory.clearHintDbType();
    }

    @AfterEach
    void restoreStaticDataPermissionState() throws Exception {
        DialectFactory.clearHintDbType();
        Map<DbType, IDialect> dialectMap = dialectMap();
        dialectMap.clear();
        dialectMap.putAll(dialectMapSnapshot);
        FlexGlobalConfig.getDefaultConfig().setDbType(dbTypeSnapshot);
    }

    @SuppressWarnings("unchecked")
    private static Map<DbType, IDialect> dialectMap() throws ReflectiveOperationException {
        Field field = DialectFactory.class.getDeclaredField("dialectMap");
        field.setAccessible(true);
        return (Map<DbType, IDialect>) field.get(null);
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
        enabledRunner()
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
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, DataPermissionContractFixtures::mysqlDataSource)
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
        withEmptyDataPermissionYaml(enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, DataPermissionContractFixtures::mysqlDataSource))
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
        enabledRunner()
            .withUserConfiguration(FilterConfiguration.class)
            .withBean(DataSource.class, DataPermissionContractFixtures::mysqlDataSource)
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
            .withPropertyValues(EXTENSION_ENABLED,
                DB_TYPE_MYSQL)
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
        enabledRunner(DB_TYPE_MYSQL)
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
        enabledRunner(DATA_PERMISSION_DISABLED)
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
        enabledRunner(DATA_PERMISSION_DISABLED)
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
        enabledRunner(DATA_PERMISSION_ENABLED,
            DB_TYPE_POSTGRE_SQL)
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
        enabledRunner(DATA_PERMISSION_ENABLED)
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
        enabledRunner(DB_TYPE_POSTGRE_SQL)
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
            .withPropertyValues(EXTENSION_ENABLED)
            .withConfiguration(AutoConfigurations.of(
                com.mybatisflex.spring.boot.v4.MybatisFlexAutoConfiguration.class,
                MybatisFlexAutoConfiguration.class))
            .withBean(DataSource.class,
                DataPermissionContractFixtures::postgresDataSource)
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
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class,
                DataPermissionContractFixtures::postgresDataSource)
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
        enabledRunner(DB_TYPE_MYSQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class,
                DataPermissionContractFixtures::postgresDataSource)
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
        enabledRunner(DB_TYPE_ORACLE)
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
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> new DriverManagerDataSource(
                "jdbc:oracle:thin:@localhost:1521:test", DB_USER, DB_PASSWORD))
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
        enabledRunner(DB_TYPE_POSTGRE_SQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean("mysqlDataSource", DataSource.class,
                DataPermissionContractFixtures::mysqlDataSource)
            .withBean("postgresDataSource", DataSource.class,
                DataPermissionContractFixtures::postgresDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.POSTGRE_SQL);
            });
    }

    /**
     * 存在多个 DataSource 且未显式配置数据库类型时无法唯一确定，启动失败而非回退默认类型。
     */
    @Test
    void shouldFailWhenMultipleDataSourcesPresentWithoutConfiguredDbType() {
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean("mysqlDataSource", DataSource.class,
                DataPermissionContractFixtures::mysqlDataSource)
            .withBean("postgresDataSource", DataSource.class,
                DataPermissionContractFixtures::postgresDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("Multiple DataSource beans found");
                assertNoDataPermissionDialect();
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
            assertDefaultDataPermissionSql("`sys_user`.`dept_id` = ?", "`sys_user`");
            assertHintedDataPermissionSql(DbType.MYSQL, "`sys_user`.`dept_id` = ?", "`sys_user`");
            assertHintedDataPermissionSql(DbType.POSTGRE_SQL,
                "CAST(\"sys_user\".\"dept_id\" AS TEXT)", "\"sys_user\"");
            return null;
        });
        enabledRunner()
            .withBean(DataPermissionFilter.class,
                DataPermissionContractFixtures::deptFilter)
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
     * FlexDataSource 混合数据源且显式配置等于默认数据源类型时，默认路径与各数据源 hint
     * 均渲染对应方言的数据权限条件。
     */
    @Test
    void shouldUseExplicitDbTypeWhenItMatchesFlexDataSourceDefaultDbType() throws Throwable {
        DataPermissionAspect aspect = new DataPermissionAspect();
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenAnswer(invocation -> {
            assertDefaultDataPermissionSql("CAST(\"sys_user\".\"dept_id\" AS TEXT)",
                "\"sys_user\"");
            assertHintedDataPermissionSql(DbType.MYSQL, "`sys_user`.`dept_id` = ?", "`sys_user`");
            assertHintedDataPermissionSql(DbType.POSTGRE_SQL,
                "CAST(\"sys_user\".\"dept_id\" AS TEXT)", "\"sys_user\"");
            return null;
        });
        enabledRunner(DB_TYPE_POSTGRE_SQL)
            .withBean(DataPermissionFilter.class,
                DataPermissionContractFixtures::deptFilter)
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.POSTGRE_SQL,
                DbType.MYSQL))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertThat(FlexGlobalConfig.getDefaultConfig().getDbType())
                    .isEqualTo(DbType.POSTGRE_SQL);
                aspect.aroundMethod(joinPoint, permissionAnnotation());
            });
    }

    /**
     * FlexDataSource 混合数据源且显式配置与默认数据源类型不一致时启动失败：默认数据源路径
     * 不带 hint，会回落全局默认类型，不能按显式配置切换到其他方言。
     */
    @Test
    void shouldFailWhenExplicitDbTypeDiffersFromFlexDataSourceDefaultDbType() {
        enabledRunner(DB_TYPE_POSTGRE_SQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> mixedFlexDataSource(DbType.MYSQL,
                DbType.POSTGRE_SQL))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(
                        "Data permission dialect db type mismatch: configured 'POSTGRE_SQL' but detected 'MYSQL'");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 包含不受支持的数据库类型时启动失败，显式配置默认类型也不豁免。
     */
    @Test
    void shouldFailFastWhenFlexDataSourceContainsUnsupportedDbType() {
        enabledRunner(DB_TYPE_MYSQL)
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
        enabledRunner()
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
     * FlexDataSource 条目未声明数据库类型时按实际数据源推断回填类型表并校验，受支持类型正常装配。
     */
    @Test
    void shouldInferNullDbTypeEntryInFlexDataSource() {
        FlexDataSource flexDataSource = mixedFlexDataSource(DbType.MYSQL, DbType.POSTGRE_SQL);
        flexDataSource.getDbTypeHashMap().put(FOLLOWER_DATA_SOURCE_KEY, null);
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
                assertThat(flexDataSource.getDbTypeHashMap())
                    .containsEntry(FOLLOWER_DATA_SOURCE_KEY, DbType.POSTGRE_SQL);
            });
    }

    /**
     * FlexDataSource 默认数据源类型条目为空时按默认数据源推断并回填。
     */
    @Test
    void shouldInferNullDefaultDbTypeEntryInFlexDataSource() {
        FlexDataSource flexDataSource =
            new FlexDataSource(DEFAULT_DATA_SOURCE_KEY, mysqlDataSource(),
                DbType.MYSQL, false);
        flexDataSource.getDbTypeHashMap().put(DEFAULT_DATA_SOURCE_KEY, null);
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
                assertThat(flexDataSource.getDbTypeHashMap())
                    .containsEntry(DEFAULT_DATA_SOURCE_KEY, DbType.MYSQL);
            });
    }

    /**
     * FlexDataSource 默认数据源键与默认类型均缺失时回落到默认数据源实际类型检测。
     */
    @Test
    void shouldInferDefaultDbTypeWhenFlexDataSourceDefaultKeyAndTypeMissing() {
        FlexDataSource flexDataSource =
            new FlexDataSource(DEFAULT_DATA_SOURCE_KEY, mysqlDataSource(),
                DbType.MYSQL, false) {

                @Override
                public String getDefaultDataSourceKey() {
                    return null;
                }

                @Override
                public DbType getDefaultDbType() {
                    return null;
                }
            };
        flexDataSource.getDbTypeHashMap().clear();
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * FlexDataSource 默认数据源键不在类型表中时回落到 FlexDataSource 默认类型。
     */
    @Test
    void shouldUseDefaultDbTypeWhenFlexDataSourceDefaultKeyAbsentFromDbTypeMap() {
        FlexDataSource flexDataSource =
            new FlexDataSource(DEFAULT_DATA_SOURCE_KEY, mysqlDataSource(),
                DbType.MYSQL, false) {

                @Override
                public String getDefaultDataSourceKey() {
                    return "missing";
                }
            };
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * FlexDataSource 条目未声明数据库类型且数据源映射缺失时启动失败，显式配置也不豁免。
     */
    @Test
    void shouldFailFastWhenFlexDataSourceNullDbTypeEntryHasNoDataSourceMap() {
        FlexDataSource flexDataSource =
            new FlexDataSource(DEFAULT_DATA_SOURCE_KEY, mysqlDataSource(),
                DbType.MYSQL, false) {

                @Override
                public Map<String, DataSource> getDataSourceMap() {
                    return null;
                }
            };
        flexDataSource.addDataSource(FOLLOWER_DATA_SOURCE_KEY, postgresDataSource(),
            DbType.POSTGRE_SQL,
            false);
        flexDataSource.getDbTypeHashMap().put(FOLLOWER_DATA_SOURCE_KEY, null);
        enabledRunner(DB_TYPE_MYSQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(
                        "Unable to determine db type for FlexDataSource entry 'follower-0'")
                    .hasMessageContaining("data source not found");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 条目未声明数据库类型且数据源映射不含对应键时启动失败，不得静默跳过。
     */
    @Test
    void shouldFailFastWhenFlexDataSourceNullDbTypeEntryDataSourceMissing() {
        FlexDataSource flexDataSource = mixedFlexDataSource(DbType.MYSQL, DbType.POSTGRE_SQL);
        flexDataSource.getDbTypeHashMap().put(FOLLOWER_DATA_SOURCE_KEY, null);
        flexDataSource.getDataSourceMap().remove(FOLLOWER_DATA_SOURCE_KEY);
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(
                        "Unable to determine db type for FlexDataSource entry 'follower-0'")
                    .hasMessageContaining("data source not found");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 条目未声明数据库类型且推断为不支持类型时启动失败，不得静默跳过。
     */
    @Test
    void shouldFailFastWhenInferredNullDbTypeEntryIsUnsupported() {
        enabledRunner(DB_TYPE_MYSQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> {
                FlexDataSource flexDataSource = mixedFlexDataSource(DbType.MYSQL,
                    DbType.ORACLE);
                flexDataSource.getDbTypeHashMap().put(FOLLOWER_DATA_SOURCE_KEY, null);
                return flexDataSource;
            })
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ORACLE")
                    .hasMessageContaining(FOLLOWER_DATA_SOURCE_KEY);
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 条目未声明数据库类型且无法按数据源推断时启动失败，显式配置也不豁免。
     */
    @Test
    void shouldFailFastWhenNullDbTypeEntryCannotBeInferred() {
        enabledRunner(DB_TYPE_MYSQL)
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> new FlexDataSource(DEFAULT_DATA_SOURCE_KEY,
                new DriverManagerDataSource("jdbc:unknown://localhost:1234/test", DB_USER,
                    DB_PASSWORD)))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Unable to determine db type for FlexDataSource")
                    .hasMessageContaining(DEFAULT_DATA_SOURCE_KEY);
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 类型表不可写时空类型条目无法回填，启动失败而非抛出未包装异常。
     */
    @Test
    void shouldFailFastWhenFlexDataSourceDbTypeMapIsReadOnly() {
        Map<String, DbType> readOnlyDbTypes = new LinkedHashMap<>();
        readOnlyDbTypes.put(DEFAULT_DATA_SOURCE_KEY, null);
        FlexDataSource flexDataSource = new FlexDataSource(DEFAULT_DATA_SOURCE_KEY,
            mysqlDataSource(), DbType.MYSQL, false) {

            @Override
            public Map<String, DbType> getDbTypeHashMap() {
                return Collections.unmodifiableMap(readOnlyDbTypes);
            }
        };
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("FlexDataSource entry 'default'")
                    .hasMessageContaining("read-only");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * FlexDataSource 类型表、默认键、默认类型与默认数据源均缺失时启动失败，不抛出空指针。
     */
    @Test
    void shouldFailClosedWhenFlexDataSourceDefaultDataSourceMissing() {
        FlexDataSource flexDataSource = new FlexDataSource(DEFAULT_DATA_SOURCE_KEY,
            mysqlDataSource(), DbType.MYSQL, false) {

            @Override
            public Map<String, DbType> getDbTypeHashMap() {
                return null;
            }

            @Override
            public String getDefaultDataSourceKey() {
                return null;
            }

            @Override
            public DbType getDefaultDbType() {
                return null;
            }

            @Override
            public DataSource getDefaultDataSource() {
                return null;
            }
        };
        enabledRunner()
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataSource.class, () -> flexDataSource)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .isInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("FlexDataSource default data source is missing");
                assertNoDataPermissionDialect();
            });
    }

    /**
     * 未配置数据库类型且上下文没有可检测的数据源时明确失败，不得静默回退 MYSQL。
     */
    @Test
    void shouldFailWhenDbTypeCannotBeDetectedWithoutDataSource() {
        enabledRunner()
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
        enabledRunner()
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

        enabledRunner()
            .run(context -> {
                MyBatisFlexExtensionProperties boundProperties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(boundProperties.getPagination()).isNull();
                assertThat(boundProperties.getDataPermission()).isNull();
            });
        enabledRunner("mybatis-flex.extension.pagination.max-limit=100")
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

    private ApplicationContextRunner enabledRunner(String... properties) {
        String[] values = new String[properties.length + 1];
        values[0] = EXTENSION_ENABLED;
        System.arraycopy(properties, 0, values, 1, properties.length);
        return contextRunner.withPropertyValues(values);
    }

    private static DataPermission permissionAnnotation() throws NoSuchMethodException {
        return MybatisFlexAutoConfigurationContractTest.class
            .getDeclaredMethod("deptPermission")
            .getAnnotation(DataPermission.class);
    }

    @DataPermission
    private void deptPermission() {
        // 仅承载 @DataPermission 注解元数据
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
