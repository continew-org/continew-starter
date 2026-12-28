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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import cn.hutool.crypto.digest.DigestUtil;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.cache.autoconfigure.CacheAutoConfiguration;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheAspectSupport;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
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

    private final ApplicationContextRunner bootCacheContextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations
            .of(SpringCacheAutoConfiguration.class, CacheAutoConfiguration.class))
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
        // CacheAutoConfiguration 以 CacheAspectSupport Bean 存在为装配前提，Redis 连接以 mock 替代
        .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class))
        .withBean(CacheAspectSupport.class, () -> mock(CacheAspectSupport.class))
        .withPropertyValues("spring.cache.type=redis");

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
     * 默认缓存配置：启用缓存名前缀（缓存名 + ::），允许缓存空值，TTL 取模块内置 2 小时。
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
     * key-prefix 为空字符串时与未配置默认前缀一致（缓存名 + ::）。
     */
    @Test
    void shouldTreatEmptyKeyPrefixAsDefaultPrefix() {
        this.contextRunner.withPropertyValues("spring.cache.redis.key-prefix=")
            .run(context -> assertThat(context.getBean(RedisCacheConfiguration.class)
                .getKeyPrefixFor("USER")).isEqualTo("USER::"));
    }

    /**
     * key-prefix 原样拼接在缓存名之前：不自动补冒号，实际写入键为 app + 缓存名 + :: + 缓存键。
     */
    @Test
    void shouldApplyKeyPrefixWithoutSeparatorToActualCacheKey() {
        this.assertActualCacheKey("USER", "k", "appUSER::k", "spring.cache.redis.key-prefix=app");
    }

    /**
     * use-key-prefix=false 时关闭缓存名与自定义前缀，实际写入键不含缓存名与 ::。
     */
    @Test
    void shouldDisableKeyPrefixWhenUseKeyPrefixIsFalse() {
        this.assertActualCacheKey("USER", "k", "k",
            "spring.cache.redis.use-key-prefix=false");
        this.assertActualCacheKey("USER", "k", "k",
            "spring.cache.redis.use-key-prefix=false",
            "spring.cache.redis.key-prefix=app:");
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
     * 与 Spring Boot Cache 自动配置协作：默认 starter RedisCacheConfiguration 被 RedisCacheManager 采用。
     */
    @Test
    void shouldAdoptStarterConfigurationInBootRedisCacheManager() {
        RedisCacheWriter cacheWriter = mock(RedisCacheWriter.class);
        this.bootCacheContextRunner
            .withBean(RedisCacheManagerBuilderCustomizer.class,
                () -> builder -> builder.cacheWriter(cacheWriter))
            .run(context -> {
                assertThat(context).hasSingleBean(RedisCacheConfiguration.class);
                assertThat(context).hasSingleBean(RedisCacheManager.class);
                RedisCacheConfiguration config = context
                    .getBean(RedisCacheConfiguration.class);
                RedisCache cache = (RedisCache) context.getBean(RedisCacheManager.class)
                    .getCache("USER");
                assertThat(cache).isNotNull();
                assertThat(cache.getCacheConfiguration()).isSameAs(config);
                assertThat(config.usePrefix()).isTrue();
                assertThat(config.getKeyPrefixFor("USER")).isEqualTo("USER::");
                assertThat(config.getAllowCacheNullValues()).isTrue();
                assertThat(config.getTtlFunction().getTimeToLive("anyKey", "anyValue"))
                    .isEqualTo(Duration.ofHours(2));

                cache.put("k", "v");
                ArgumentCaptor<byte[]> keyCaptor = ArgumentCaptor.forClass(byte[].class);
                verify(cacheWriter).put(eq("USER"), keyCaptor.capture(), any(byte[].class),
                    any(Duration.class));
                assertThat(new String(keyCaptor.getValue(), StandardCharsets.UTF_8))
                    .isEqualTo("USER::k");
            });
    }

    /**
     * 与 Spring Boot Cache 自动配置协作：用户自定义 RedisCacheConfiguration 时不冲突且被实际采用。
     */
    @Test
    void shouldUseUserRedisCacheConfigurationInBootRedisCacheManager() {
        RedisCacheConfiguration custom = RedisCacheConfiguration.defaultCacheConfig()
            .prefixCacheNameWith("custom:")
            .entryTtl(Duration.ofMinutes(5))
            .disableCachingNullValues();
        RedisCacheWriter cacheWriter = mock(RedisCacheWriter.class);
        this.bootCacheContextRunner
            .withBean(RedisCacheManagerBuilderCustomizer.class,
                () -> builder -> builder.cacheWriter(cacheWriter))
            .withBean(RedisCacheConfiguration.class, () -> custom)
            .withPropertyValues("spring.cache.redis.time-to-live=PT1S",
                "spring.cache.redis.key-prefix=starter:",
                "spring.cache.redis.cache-null-values=true")
            .run(context -> {
                assertThat(context).hasSingleBean(RedisCacheConfiguration.class);
                assertThat(context).hasSingleBean(RedisCacheManager.class);
                RedisCacheConfiguration config = context
                    .getBean(RedisCacheConfiguration.class);
                assertThat(config).isSameAs(custom);
                RedisCache cache = (RedisCache) context.getBean(RedisCacheManager.class)
                    .getCache("USER");
                assertThat(cache).isNotNull();
                assertThat(cache.getCacheConfiguration()).isSameAs(custom);
                assertThat(custom.getKeyPrefixFor("USER")).isEqualTo("custom:USER::");
                assertThat(custom.getAllowCacheNullValues()).isFalse();
                assertThat(custom.getTtlFunction().getTimeToLive("anyKey", "anyValue"))
                    .isEqualTo(Duration.ofMinutes(5));

                cache.put("k", "v");
                ArgumentCaptor<byte[]> keyCaptor = ArgumentCaptor.forClass(byte[].class);
                verify(cacheWriter).put(eq("USER"), keyCaptor.capture(), any(byte[].class),
                    any(Duration.class));
                assertThat(new String(keyCaptor.getValue(), StandardCharsets.UTF_8))
                    .isEqualTo("custom:USER::k");
            });
    }

    /**
     * RedisCacheManagerBuilderCustomizer 与默认配置共存：自定义缓存配置生效且不影响默认配置。
     */
    @Test
    void shouldKeepRedisCacheManagerBuilderCustomizerEffective() {
        RedisCacheConfiguration special = RedisCacheConfiguration.defaultCacheConfig()
            .prefixCacheNameWith("special:")
            .entryTtl(Duration.ofMinutes(1));
        this.bootCacheContextRunner
            .withBean(RedisCacheManagerBuilderCustomizer.class,
                () -> builder -> builder.withCacheConfiguration("SPECIAL", special))
            .run(context -> {
                RedisCacheManager cacheManager = context.getBean(RedisCacheManager.class);
                RedisCache ordinary = (RedisCache) cacheManager.getCache("USER");
                assertThat(ordinary).isNotNull();
                assertThat(ordinary.getCacheConfiguration().getKeyPrefixFor("USER"))
                    .isEqualTo("USER::");
                assertThat(ordinary.getCacheConfiguration().getAllowCacheNullValues()).isTrue();
                RedisCache specialCache = (RedisCache) cacheManager.getCache("SPECIAL");
                assertThat(specialCache).isNotNull();
                assertThat(specialCache.getCacheConfiguration().getKeyPrefixFor("SPECIAL"))
                    .isEqualTo("special:SPECIAL::");
                assertThat(specialCache.getCacheConfiguration()
                    .getTtlFunction()
                    .getTimeToLive("anyKey", "anyValue")).isEqualTo(Duration.ofMinutes(1));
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
     * null 参数数组与无参调用生成相同键；无参调用、单个 null 实参与空字符串互不相同。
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
     * 超过 10 个参数时按参数索引顺序序列化，不随哈希桶顺序漂移。
     */
    @Test
    void shouldPreserveParameterOrderForMoreThanTenParams() throws Exception {
        Class<?>[] paramTypes = new Class<?>[16];
        Arrays.fill(paramTypes, String.class);
        Method queryMany = DemoService.class.getMethod("queryMany", paramTypes);
        this.contextRunner.run(context -> {
            KeyGenerator generator = context.getBean(KeyGenerator.class);
            Object[] params = new Object[16];
            StringBuilder json = new StringBuilder("{");
            for (int i = 0; i < params.length; i++) {
                params[i] = "v" + i;
                if (i > 0) {
                    json.append(',');
                }
                json.append('"').append(i).append("\":\"").append(params[i]).append('"');
            }
            json.append('}');
            String expected = "QUERY_MANY:" + DigestUtil.sha256Hex(json.toString());
            String key = generator.generate(new DemoService(), queryMany, params).toString();
            assertThat(key).isEqualTo(expected);
            assertThat(generator.generate(new DemoService(), queryMany, params).toString())
                .isEqualTo(key);
        });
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

        public String queryMany(String p0,
            String p1,
            String p2,
            String p3,
            String p4,
            String p5,
            String p6,
            String p7,
            String p8,
            String p9,
            String p10,
            String p11,
            String p12,
            String p13,
            String p14,
            String p15) {
            return p0 + p1 + p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9 + p10 + p11 + p12 + p13
                + p14 + p15;
        }
    }

    /**
     * 通过 Boot 构建的 RedisCache 执行写入路径，断言实际写入 Redis 的缓存键。
     *
     * @param cacheName 缓存名称
     * @param key 缓存键
     * @param expectedKey 期望的实际写入键
     * @param properties 测试属性
     */
    private void assertActualCacheKey(String cacheName,
        String key,
        String expectedKey,
        String... properties) {
        RedisCacheWriter cacheWriter = mock(RedisCacheWriter.class);
        this.bootCacheContextRunner
            .withBean(RedisCacheManagerBuilderCustomizer.class,
                () -> builder -> builder.cacheWriter(cacheWriter))
            .withPropertyValues(properties)
            .run(context -> {
                RedisCache cache = (RedisCache) context.getBean(RedisCacheManager.class)
                    .getCache(cacheName);
                assertThat(cache).isNotNull();
                cache.put(key, "v");
                ArgumentCaptor<byte[]> keyCaptor = ArgumentCaptor.forClass(byte[].class);
                verify(cacheWriter).put(eq(cacheName), keyCaptor.capture(), any(byte[].class),
                    any(Duration.class));
                assertThat(new String(keyCaptor.getValue(), StandardCharsets.UTF_8))
                    .isEqualTo(expectedKey);
            });
    }
}
