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

package top.continew.starter.cache.springcache.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Spring Cache 自动配置契约测试。
 *
 * <p>固化装配契约：该模块无开关属性，默认即注册 Redis 缓存配置与 key 生成策略；并验证
 * spring.cache.redis.* 属性绑定、用户自定义 RedisCacheConfiguration 覆盖以及默认 key 生成策略
 * 的方法名规范化、null 参数槽位与参数顺序处理。ObjectMapper 为构造硬前置，以 Jackson 3
 * JsonMapper 提供。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class SpringCacheAutoConfigurationContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SpringCacheAutoConfiguration.class))
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());

    /**
     * imports 注册完整性：包内全部自动配置类均已登记进 AutoConfiguration.imports。
     */
    @Test
    void shouldRegisterAllAutoConfigurationClasses() {
        assertThat(AutoConfigurationImportsAssert
            .findUnregistered("top.continew.starter.cache.springcache")).isEmpty();
    }

    /**
     * 无开关默认注册：Redis 缓存配置、key 生成策略与 CachingConfigurer 实现均应装配。
     */
    @Test
    void shouldRegisterCacheInfrastructureByDefault() {
        this.contextRunner.run(context -> {
            assertThat(context).hasSingleBean(RedisCacheConfiguration.class);
            assertThat(context).hasSingleBean(KeyGenerator.class);
            assertThat(context).hasSingleBean(CachingConfigurer.class);
        });
    }

    /**
     * 默认缓存配置不变：启用缓存名前缀（缓存名 + ::），允许缓存空值，TTL 取模块内置 2 小时。
     */
    @Test
    void shouldApplyDefaultRedisCacheConfiguration() {
        this.contextRunner.run(context -> {
            RedisCacheConfiguration config = context.getBean(RedisCacheConfiguration.class);
            assertThat(config.usePrefix()).isTrue();
            assertThat(config.getKeyPrefixFor("USER")).isEqualTo("USER::");
            assertThat(config.getAllowCacheNullValues()).isTrue();
            assertThat(config.getTtlFunction().getTimeToLive("anyKey", "anyValue"))
                .isEqualTo(Duration.ofHours(2));
        });
    }

    /**
     * 属性绑定：缓存 TTL 默认 2 小时（default-cache-springcache.yml 提供），覆盖值生效。
     */
    @Test
    void shouldBindTimeToLiveProperty() {
        this.contextRunner.run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
            .getTtlFunction()
            .getTimeToLive("anyKey", "anyValue")).isEqualTo(Duration.ofHours(2)));
        this.contextRunner.withPropertyValues("spring.cache.redis.time-to-live=PT10S")
            .run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
                .getTtlFunction()
                .getTimeToLive("anyKey", "anyValue")).isEqualTo(Duration.ofSeconds(10)));
    }

    /**
     * key-prefix 属性生效：自定义前缀拼接在缓存名之前，缓存名后仍保留 :: 分隔。
     */
    @Test
    void shouldApplyCustomKeyPrefixProperty() {
        this.contextRunner.withPropertyValues("spring.cache.redis.key-prefix=app:")
            .run(context -> {
                RedisCacheConfiguration config = context.getBean(RedisCacheConfiguration.class);
                assertThat(config.usePrefix()).isTrue();
                assertThat(config.getKeyPrefixFor("USER")).isEqualTo("app:USER::");
            });
    }

    /**
     * key-prefix 为空字符串时与未配置默认前缀一致（缓存名 + ::），不产生丢失缓存名的键前缀。
     */
    @Test
    void shouldTreatEmptyKeyPrefixAsDefaultPrefix() {
        this.contextRunner.withPropertyValues("spring.cache.redis.key-prefix=")
            .run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
                .getKeyPrefixFor("USER")).isEqualTo("USER::"));
    }

    /**
     * use-key-prefix=false 时关闭缓存名与自定义前缀；同时配置 key-prefix 也不启用前缀。
     */
    @Test
    void shouldDisableKeyPrefixWhenUseKeyPrefixIsFalse() {
        this.contextRunner.withPropertyValues("spring.cache.redis.use-key-prefix=false")
            .run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
                .usePrefix()).isFalse());
        this.contextRunner
            .withPropertyValues("spring.cache.redis.use-key-prefix=false",
                "spring.cache.redis.key-prefix=app:")
            .run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
                .usePrefix()).isFalse());
    }

    /**
     * 键前缀与 cache-null-values、time-to-live 组合时各自独立生效。
     */
    @Test
    void shouldKeepCacheNullValuesAndTtlWhenKeyPrefixConfigured() {
        this.contextRunner
            .withPropertyValues("spring.cache.redis.key-prefix=app:",
                "spring.cache.redis.cache-null-values=false",
                "spring.cache.redis.time-to-live=PT10S")
            .run(context -> {
                RedisCacheConfiguration config = context.getBean(RedisCacheConfiguration.class);
                assertThat(config.getKeyPrefixFor("USER")).isEqualTo("app:USER::");
                assertThat(config.getAllowCacheNullValues()).isFalse();
                assertThat(config.getTtlFunction().getTimeToLive("anyKey", "anyValue"))
                    .isEqualTo(Duration.ofSeconds(10));
            });
    }

    /**
     * 用户自定义 RedisCacheConfiguration 时默认配置回退，属性配置不覆盖用户实例。
     */
    @Test
    void shouldBackOffWhenUserDefinesRedisCacheConfiguration() {
        RedisCacheConfiguration custom = RedisCacheConfiguration.defaultCacheConfig()
            .prefixCacheNameWith("custom:")
            .entryTtl(Duration.ofMinutes(5))
            .disableCachingNullValues();
        this.contextRunner.withBean(RedisCacheConfiguration.class, () -> custom)
            .withPropertyValues("spring.cache.redis.time-to-live=PT1S",
                "spring.cache.redis.key-prefix=starter:",
                "spring.cache.redis.cache-null-values=true")
            .run(context -> {
                assertThat(context).hasSingleBean(RedisCacheConfiguration.class);
                RedisCacheConfiguration config = context.getBean(RedisCacheConfiguration.class);
                assertThat(config).isSameAs(custom);
                assertThat(config.getKeyPrefixFor("USER")).isEqualTo("custom:USER::");
                assertThat(config.getTtlFunction().getTimeToLive("anyKey", "anyValue"))
                    .isEqualTo(Duration.ofMinutes(5));
                assertThat(config.getAllowCacheNullValues()).isFalse();
            });
    }

    /**
     * 默认 keyGenerator：方法名转下划线大写后拼接参数摘要，结果稳定且格式为 METHOD:sha256。
     */
    @Test
    void shouldGenerateStableKeyWithMethodNameAndSha256() throws Exception {
        Method findById = DemoService.class.getMethod("findById", String.class);
        this.contextRunner.run(context -> {
            KeyGenerator generator = context.getBean(KeyGenerator.class);
            String key = generator.generate(new DemoService(), findById, "1").toString();
            assertThat(key).matches("FIND_BY_ID:[0-9a-f]{64}");
            assertThat(generator.generate(new DemoService(), findById, "1").toString())
                .isEqualTo(key);
            assertThat(generator.generate(new DemoService(), findById, "2").toString())
                .isNotEqualTo(key);
        });
    }

    /**
     * 无参调用与单个 null 实参、null 参数数组与无参调用应生成不同/一致边界键。
     */
    @Test
    void shouldDistinguishNoArgsFromNullArg() throws Exception {
        Method findById = DemoService.class.getMethod("findById", String.class);
        this.contextRunner.run(context -> {
            KeyGenerator generator = context.getBean(KeyGenerator.class);
            String noArg = generator.generate(new DemoService(), findById).toString();
            String nullParams = generator.generate(new DemoService(), findById, (Object[]) null)
                .toString();
            String singleNull = generator.generate(new DemoService(), findById, new Object[] {null})
                .toString();
            String emptyString = generator.generate(new DemoService(), findById, "").toString();
            assertThat(nullParams).isEqualTo(noArg);
            assertThat(List.of(noArg, singleNull, emptyString)).doesNotHaveDuplicates();
        });
    }

    /**
     * 多参数场景：null 槽位位置与参数顺序不同均应生成不同键。
     */
    @Test
    void shouldDistinguishNullSlotsAndParameterOrder() throws Exception {
        Method query = DemoService.class.getMethod("query",
            String.class,
            String.class,
            String.class);
        this.contextRunner.run(context -> {
            KeyGenerator generator = context.getBean(KeyGenerator.class);
            DemoService target = new DemoService();
            String firstNull = generator.generate(target, query, null, "b", "c").toString();
            String lastNull = generator.generate(target, query, "a", "b", null).toString();
            String middleNull = generator.generate(target, query, "a", null, "c").toString();
            String ordered = generator.generate(target, query, "a", "b", "c").toString();
            String reversed = generator.generate(target, query, "c", "b", "a").toString();
            assertThat(List.of(firstNull, lastNull, middleNull, ordered))
                .doesNotHaveDuplicates();
            assertThat(ordered).isNotEqualTo(reversed);
        });
    }

    /**
     * 方法名大写规范化不受默认区域设置影响（如土耳其语区域下 i 不得转为 İ）。
     */
    @Test
    void shouldNormalizeMethodNameWithRootLocale() throws Exception {
        Method findById = DemoService.class.getMethod("findById", String.class);
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            this.contextRunner.run(context -> {
                KeyGenerator generator = context.getBean(KeyGenerator.class);
                String key = generator.generate(new DemoService(), findById, "1").toString();
                assertThat(key).startsWith("FIND_BY_ID:");
            });
        } finally {
            Locale.setDefault(original);
        }
    }

    /**
     * 默认 keyGenerator 测试用服务。
     */
    static class DemoService {

        public String findById(String id) {
            return id;
        }

        public String query(String first, String second, String third) {
            return first + second + third;
        }
    }
}
