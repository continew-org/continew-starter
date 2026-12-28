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

import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.data.datapermission.DataPermissionAspect;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataPermissionFilter;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * MyBatis Flex 自动配置契约测试。
 *
 * <p>固化装配契约：开关（mybatis-flex.extension.enabled）默认关闭须显式开启、未启用数据权限
 * 时无需提供 DataPermissionFilter 即可正常装配、显式启用数据权限且缺少过滤器时快速失败、提供
 * 过滤器时自动装配 DataPermissionAspect 并按配置的数据库类型注册方言、显式关闭数据权限时
 * 切面与方言均不装配、代表性配置属性绑定。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class MybatisFlexAutoConfigurationContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(MybatisFlexAutoConfiguration.class));

    /**
     * 方言注册表为 JVM 级静态状态，用例前后清空以保证断言与用例间隔离
     */
    @BeforeEach
    @AfterEach
    void resetDialectFactory() throws Exception {
        Field dialectMapField = DialectFactory.class.getDeclaredField("dialectMap");
        dialectMapField.setAccessible(true);
        ((Map<?, ?>) dialectMapField.get(null)).clear();
        DialectFactory.clearHintDbType();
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
     * 开关默认关闭（havingValue 无 matchIfMissing）：未显式开启时静默跳过，不注册任何 Bean。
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
     * 显式开启但未启用数据权限且未提供过滤器时应正常装配，不强制要求 DataPermissionFilter。
     */
    @Test
    void shouldRegisterWithoutFilterWhenDataPermissionNotEnabled() {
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
     * 显式开启且提供过滤器后自动装配配置类与数据权限切面，并按默认 MYSQL 注册方言。
     */
    @Test
    void shouldRegisterAspectAndDefaultMysqlDialectWhenFilterPresent() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasSingleBean(MybatisFlexAutoConfiguration.class);
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                assertThat(context.getBean(MyBatisFlexExtensionProperties.class).isEnabled())
                    .isTrue();
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 用户配置提供的 DataPermissionFilter 也能被条件装配识别并触发切面注册。
     */
    @Test
    void shouldRegisterAspectWhenFilterProvidedByUserConfiguration() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withUserConfiguration(FilterConfiguration.class)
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
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .withBean(DataPermissionAspect.class, () -> userAspect)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DataPermissionAspect.class)).isSameAs(userAspect);
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 显式关闭数据权限时，即使存在 DataPermissionFilter 也不注册切面与方言。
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
     * 显式启用数据权限且提供过滤器时装配切面并绑定数据权限配置。
     */
    @Test
    void shouldBindDataPermissionPropertiesWhenEnabled() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true",
            "mybatis-flex.extension.data-permission.enabled=true")
            .withBean(DataPermissionFilter.class, () -> mock(DataPermissionFilter.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DataPermissionAspect.class);
                MyBatisFlexExtensionProperties properties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(properties.getDataPermission()).isNotNull();
                assertThat(properties.getDataPermission().isEnabled()).isTrue();
                assertRegisteredDialect(DbType.MYSQL);
            });
    }

    /**
     * 显式启用数据权限但缺少过滤器时应快速失败并暴露缺失 Bean。
     */
    @Test
    void shouldFailFastWhenDataPermissionEnabledWithoutFilter() {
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
     * 方言数据库类型按分页配置指定值注册。
     */
    @Test
    void shouldRegisterDialectByConfiguredDbType() {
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
     * 数据权限不支持配置的数据库类型时启动失败。
     */
    @Test
    void shouldFailFastWhenDialectDbTypeUnsupported() {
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
     * 属性绑定：分页配置默认未设置（null），覆盖值生效。
     */
    @Test
    void shouldBindPaginationProperties() {
        this.contextRunner.withPropertyValues("mybatis-flex.extension.enabled=true")
            .run(context -> assertThat(context.getBean(MyBatisFlexExtensionProperties.class)
                .getPagination()).isNull());
        this.contextRunner
            .withPropertyValues("mybatis-flex.extension.enabled=true",
                "mybatis-flex.extension.pagination.max-limit=100")
            .run(context -> {
                MyBatisFlexExtensionProperties properties = context
                    .getBean(MyBatisFlexExtensionProperties.class);
                assertThat(properties.getPagination()).isNotNull();
                assertThat(properties.getPagination().getMaxLimit()).isEqualTo(100L);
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
        assertThat(ConditionalOnEnabledDataPermission.class
            .getAnnotation(ConditionalOnProperty.class).prefix())
            .isEqualTo(PropertiesConstants.MYBATIS_FLEX_EXTENSION_DATA_PERMISSION);
    }

    private static void assertRegisteredDialect(DbType dbType) {
        DialectFactory.setHintDbType(dbType);
        try {
            assertThat(DialectFactory.getDialect()).isInstanceOf(DataPermissionDialect.class);
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    private static void assertNoDataPermissionDialect() {
        DialectFactory.setHintDbType(DbType.MYSQL);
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
}
