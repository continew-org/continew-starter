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

package top.continew.starter.cache.multicache.autoconfigure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import java.time.Duration;
import java.util.Map;

/**
 * 多级缓存配置属性及显式覆盖标记绑定测试
 *
 * @author KAI
 * @since 3.1.0
 */
class MultiLevelCachePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withUserConfiguration(PropertiesConfig.class);

    @Test
    @DisplayName("默认值不视为显式覆盖，setter 调用后标记生效")
    void testExplicitFlagsOnSetter() {
        MultiLevelCacheProperties.Local local = new MultiLevelCacheProperties.Local();
        assertFalse(local.resolveExpireAfterWriteConfigured());
        assertFalse(local.resolveLimitConfigured());
        local.setExpireAfterWrite(Duration.ofMinutes(5));
        local.setLimit(10);
        assertTrue(local.resolveExpireAfterWriteConfigured());
        assertTrue(local.resolveLimitConfigured());

        MultiLevelCacheProperties.Remote remote = new MultiLevelCacheProperties.Remote();
        assertNull(remote.resolveCacheNullValues());
        assertTrue(remote.isCacheNullValues());
        remote.setCacheNullValues(false);
        assertEquals(Boolean.FALSE, remote.resolveCacheNullValues());
    }

    @Test
    @DisplayName("配置绑定：仅显式配置的 spec 项标记为覆盖，未配置项保持继承")
    void testBindingExplicitAndInheritedSpecValues() {
        withProperties(Map.ofEntries(
            Map.entry("continew-starter.cache.multi.local.expire-after-write", "30m"),
            Map.entry("continew-starter.cache.multi.local.limit", "500"),
            Map.entry("continew-starter.cache.multi.remote.expire-after-write", "10m"),
            Map.entry("continew-starter.cache.multi.remote.cache-null-values", "false"),
            Map.entry("continew-starter.cache.multi.specs[FULL:].local.expire-after-write", "1m"),
            Map.entry("continew-starter.cache.multi.specs[FULL:].local.limit", "10"),
            Map.entry("continew-starter.cache.multi.specs[FULL:].remote.expire-after-write", "2m"),
            Map.entry("continew-starter.cache.multi.specs[FULL:].remote.cache-null-values", "true"),
            Map.entry("continew-starter.cache.multi.specs[PARTIAL:].local.limit", "20"),
            Map.entry("continew-starter.cache.multi.specs[PARTIAL:].remote.expire-after-write",
                "3m")))
            .run(context -> {
                MultiLevelCacheProperties properties = context
                    .getBean(MultiLevelCacheProperties.class);
                assertTrue(properties.getLocal().resolveExpireAfterWriteConfigured());
                assertEquals(Duration.ofMinutes(30), properties.getLocal().getExpireAfterWrite());
                assertTrue(properties.getLocal().resolveLimitConfigured());
                assertEquals(500, properties.getLocal().getLimit());
                assertEquals(Duration.ofMinutes(10),
                    properties.getRemote().getExpireAfterWrite());
                assertEquals(Boolean.FALSE, properties.getRemote().resolveCacheNullValues());

                MultiLevelCacheProperties.CacheSpec full = properties.getSpecs().get("FULL:");
                assertTrue(full.getLocal().resolveExpireAfterWriteConfigured());
                assertEquals(Duration.ofMinutes(1), full.getLocal().getExpireAfterWrite());
                assertTrue(full.getLocal().resolveLimitConfigured());
                assertEquals(10, full.getLocal().getLimit());
                assertEquals(Duration.ofMinutes(2), full.getRemote().getExpireAfterWrite());
                assertEquals(Boolean.TRUE, full.getRemote().resolveCacheNullValues());

                MultiLevelCacheProperties.CacheSpec partial = properties.getSpecs()
                    .get("PARTIAL:");
                assertFalse(partial.getLocal().resolveExpireAfterWriteConfigured(),
                    "未配置的 spec TTL 应继承全局");
                assertTrue(partial.getLocal().resolveLimitConfigured());
                assertEquals(20, partial.getLocal().getLimit());
                assertNull(partial.getRemote().resolveCacheNullValues(), "未配置的 spec 空值策略应继承全局");
            });
    }

    @Test
    @DisplayName("配置绑定：spec 显式关闭空值缓存可覆盖全局开启")
    void testBindingSpecFalseOverridesGlobalTrue() {
        withProperties(Map.of(
            "continew-starter.cache.multi.specs[SPEC:].remote.cache-null-values", "false"))
            .run(context -> {
                MultiLevelCacheProperties properties = context
                    .getBean(MultiLevelCacheProperties.class);
                MultiLevelCacheProperties.CacheSpec spec = properties.getSpecs().get("SPEC:");
                assertEquals(Boolean.FALSE, spec.getRemote().resolveCacheNullValues());
                assertNull(properties.getRemote().resolveCacheNullValues(),
                    "全局未显式配置时标记为未覆盖，由空值策略默认开启兜底");
            });
    }

    private ApplicationContextRunner withProperties(Map<String, Object> properties) {
        return contextRunner.withInitializer(context -> context.getEnvironment()
            .getPropertySources()
            .addFirst(new MapPropertySource("test", properties)));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MultiLevelCacheProperties.class)
    static class PropertiesConfig {
    }
}
