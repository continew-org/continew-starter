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

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusPropertiesCustomizer;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import top.continew.starter.data.idgenerator.MyBatisPlusCosIdIdentifierGenerator;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.util.List;

/**
 * MyBatis Plus 自动配置契约测试。
 *
 * <p>固化装配契约：开关（mybatis-plus.extension.enabled）默认关闭须显式开启、分页插件默认
 * 启用且可显式关闭、外部 {@link InnerInterceptor} 按 {@code @Order} 顺序装配且不与内置插件
 * 重复注册、用户拦截器 fallback、代表性配置属性绑定与 ID 生成器类型切换。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class MybatisPlusAutoConfigurationContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(MybatisPlusAutoConfiguration.class));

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
            assertThat(context).doesNotHaveBean(MybatisPlusPropertiesCustomizer.class);
            assertThat(context).doesNotHaveBean(MybatisPlusInterceptor.class);
        });
    }

    /**
     * 显式开启后完整装配：默认注册分页插件与防全表更新与删除插件。
     */
    @Test
    void shouldRegisterBeansWhenEnabled() {
        this.contextRunner.withPropertyValues("mybatis-plus.extension.enabled=true")
            .run(context -> {
                assertThat(context).hasSingleBean(MybatisPlusPropertiesCustomizer.class);
                assertThat(context).hasSingleBean(MybatisPlusInterceptor.class);
                List<InnerInterceptor> interceptors = context
                    .getBean(MybatisPlusInterceptor.class)
                    .getInterceptors();
                assertThat(interceptors).hasSize(2);
                assertThat(interceptors.get(0)).isInstanceOf(PaginationInnerInterceptor.class);
                assertThat(interceptors.get(1)).isInstanceOf(BlockAttackInnerInterceptor.class);
            });
    }

    /**
     * 分页插件可显式关闭，关闭后仅保留防全表更新与删除插件。
     */
    @Test
    void shouldDisablePaginationInterceptorWhenConfiguredFalse() {
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.pagination.enabled=false")
            .run(context -> {
                assertThat(context.getBean(MyBatisPlusExtensionProperties.class)
                    .getPagination()
                    .isEnabled()).isFalse();
                assertThat(context.getBean(MybatisPlusInterceptor.class).getInterceptors())
                    .hasSize(1)
                    .first()
                    .isInstanceOf(BlockAttackInnerInterceptor.class);
            });
    }

    /**
     * 分页属性传播：db-type、overflow、max-limit 配置应用到内置分页拦截器。
     */
    @Test
    void shouldPropagatePaginationPropertiesToInterceptor() {
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.pagination.db-type=mysql",
                "mybatis-plus.extension.pagination.overflow=true",
                "mybatis-plus.extension.pagination.max-limit=500")
            .run(context -> {
                List<InnerInterceptor> interceptors = context
                    .getBean(MybatisPlusInterceptor.class)
                    .getInterceptors();
                assertThat(interceptors).hasSize(2);
                assertThat(interceptors.get(0))
                    .isInstanceOfSatisfying(PaginationInnerInterceptor.class, pagination -> {
                        assertThat(pagination.getDbType()).isEqualTo(DbType.MYSQL);
                        assertThat(pagination.isOverflow()).isTrue();
                        assertThat(pagination.getMaxLimit()).isEqualTo(500L);
                    });
            });
    }

    /**
     * 外部拦截器按 {@code @Order} / {@link Ordered} 顺序位于内置插件之前；外部已注册分页（含子类）、
     * 乐观锁、防全表插件时不重复挂载对应内置插件。
     */
    @Test
    void shouldOrderExternalInterceptorsAndAvoidDuplicateBuiltIns() {
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.optimistic-locker-enabled=true")
            .withUserConfiguration(OrderedInterceptorsConfig.class)
            .run(context -> {
                List<InnerInterceptor> interceptors = context
                    .getBean(MybatisPlusInterceptor.class)
                    .getInterceptors();
                assertThat(interceptors).hasSize(5);
                assertThat(interceptors.get(0)).isInstanceOf(FirstCustomInterceptor.class);
                assertThat(interceptors.get(1)).isInstanceOf(OrderedCustomInterceptor.class);
                assertThat(interceptors.get(2)).isInstanceOf(CustomPaginationInterceptor.class);
                assertThat(interceptors.get(3))
                    .isInstanceOf(OptimisticLockerInnerInterceptor.class);
                assertThat(interceptors.get(4)).isInstanceOf(BlockAttackInnerInterceptor.class);
            });
    }

    /**
     * 外部显式注册的同类型多个拦截器按顺序全部保留（由使用方自行声明 Bean 数量）；
     * 内置插件只在该类型外部实例缺失时追加，避免重复挂载。
     */
    @Test
    void shouldPreserveMultipleExternalInterceptorsOfSameType() {
        this.contextRunner.withPropertyValues("mybatis-plus.extension.enabled=true")
            .withUserConfiguration(DuplicatePaginationConfig.class)
            .run(context -> {
                List<InnerInterceptor> interceptors = context
                    .getBean(MybatisPlusInterceptor.class)
                    .getInterceptors();
                assertThat(interceptors).hasSize(3);
                assertThat(interceptors.get(0)).isSameAs(context
                    .getBean("firstPaginationInterceptor", PaginationInnerInterceptor.class));
                assertThat(interceptors.get(1)).isSameAs(context
                    .getBean("secondPaginationInterceptor", PaginationInnerInterceptor.class));
                assertThat(interceptors.get(2)).isInstanceOf(BlockAttackInnerInterceptor.class);
            });
    }

    /**
     * 用户已提供拦截器时不再装配内置插件链，容器保留用户实例（同一性）。
     */
    @Test
    void shouldKeepUserInterceptorWhenPresent() {
        MybatisPlusInterceptor userInterceptor = new MybatisPlusInterceptor();
        this.contextRunner.withPropertyValues("mybatis-plus.extension.enabled=true")
            .withBean(MybatisPlusInterceptor.class, () -> userInterceptor)
            .run(context -> assertThat(context.getBean(MybatisPlusInterceptor.class))
                .isSameAs(userInterceptor));
    }

    /**
     * 属性绑定：分页默认启用、防全表更新与删除默认开启、乐观锁默认关闭，覆盖值生效。
     */
    @Test
    void shouldBindExtensionProperties() {
        this.contextRunner.withPropertyValues("mybatis-plus.extension.enabled=true")
            .run(context -> {
                MyBatisPlusExtensionProperties properties = context
                    .getBean(MyBatisPlusExtensionProperties.class);
                assertThat(properties.getPagination()).isNotNull();
                assertThat(properties.getPagination().isEnabled()).isTrue();
                assertThat(properties.isBlockAttackPluginEnabled()).isTrue();
                assertThat(properties.isOptimisticLockerEnabled()).isFalse();
            });
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.optimistic-locker-enabled=true")
            .run(context -> assertThat(context.getBean(MyBatisPlusExtensionProperties.class)
                .isOptimisticLockerEnabled()).isTrue());
    }

    /**
     * ID 生成器属性回归：默认使用雪花生成器，配置 type=cosid 时切换为 CosId 生成器，
     * 配置 type=custom 且存在自定义 Bean 时保留自定义实例。
     */
    @Test
    void shouldRespectIdGeneratorTypeProperty() {
        this.contextRunner.withPropertyValues("mybatis-plus.extension.enabled=true")
            .run(context -> assertThat(context.getBean(IdentifierGenerator.class))
                .isInstanceOf(DefaultIdentifierGenerator.class));
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.id-generator.type=cosid")
            .run(context -> assertThat(context.getBean(IdentifierGenerator.class))
                .isInstanceOf(MyBatisPlusCosIdIdentifierGenerator.class));
        IdentifierGenerator customGenerator = new DefaultIdentifierGenerator();
        this.contextRunner
            .withPropertyValues("mybatis-plus.extension.enabled=true",
                "mybatis-plus.extension.id-generator.type=custom")
            .withBean(IdentifierGenerator.class, () -> customGenerator)
            .run(context -> assertThat(context.getBean(IdentifierGenerator.class))
                .isSameAs(customGenerator));
    }

    @Configuration(proxyBeanMethods = false)
    static class OrderedInterceptorsConfig {

        @Bean
        InnerInterceptor orderedCustomInterceptor() {
            return new OrderedCustomInterceptor();
        }

        @Bean
        @Order(10)
        InnerInterceptor firstCustomInterceptor() {
            return new FirstCustomInterceptor();
        }

        @Bean
        @Order(30)
        PaginationInnerInterceptor customPaginationInterceptor() {
            return new CustomPaginationInterceptor();
        }

        @Bean
        @Order(40)
        OptimisticLockerInnerInterceptor customOptimisticLockerInterceptor() {
            return new OptimisticLockerInnerInterceptor();
        }

        @Bean
        @Order(50)
        BlockAttackInnerInterceptor customBlockAttackInterceptor() {
            return new BlockAttackInnerInterceptor();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DuplicatePaginationConfig {

        @Bean
        @Order(10)
        PaginationInnerInterceptor firstPaginationInterceptor() {
            return new PaginationInnerInterceptor();
        }

        @Bean
        @Order(20)
        PaginationInnerInterceptor secondPaginationInterceptor() {
            return new PaginationInnerInterceptor();
        }
    }

    private static final class FirstCustomInterceptor implements InnerInterceptor {
    }

    private static final class OrderedCustomInterceptor implements InnerInterceptor, Ordered {

        @Override
        public int getOrder() {
            return 15;
        }
    }

    private static final class CustomPaginationInterceptor extends PaginationInnerInterceptor {
    }
}
