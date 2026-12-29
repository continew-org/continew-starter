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

package top.continew.starter.cache.multicache.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.support.AbstractCacheManager;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import top.continew.starter.cache.multicache.autoconfigure.MultiLevelCacheProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;

/**
 * 多级缓存管理器
 *
 * <p>
 * 按 cacheName 创建 {@link MultiLevelCache}（Caffeine L1 + Redis L2）。
 * 支持预声明 cacheNames（启动即建好缓存）和按 cacheName 覆盖配置（specs）。
 * </p>
 *
 * @author KAI
 * @since 3.0.0
 */
public class MultiLevelCacheManager extends AbstractCacheManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(MultiLevelCacheManager.class);

    private final MultiLevelCacheProperties properties;
    private final CacheInvalidationPublisher invalidationPublisher;
    private final boolean dynamic;
    private final Collection<String> initialCacheNames;

    /**
     * L2 工厂（复用 RedisCacheManager 的创建逻辑，RedisCache 构造器为 protected）
     */
    private final RedisCacheFactory redisCacheFactory;

    /**
     * 使用 Redis 缓存写入器、默认配置、多级缓存属性与失效发布器创建管理器
     *
     * @param cacheWriter                      Redis 缓存写入器
     * @param defaultRedisCacheConfiguration  默认 Redis 缓存配置
     * @param properties                      多级缓存属性
     * @param invalidationPublisher           失效广播发布器
     * @param initialCacheNames               初始缓存名称，为 {@code null} 时按需动态创建
     */
    public MultiLevelCacheManager(RedisCacheWriter cacheWriter,
        RedisCacheConfiguration defaultRedisCacheConfiguration,
        MultiLevelCacheProperties properties,
        CacheInvalidationPublisher invalidationPublisher,
        Collection<String> initialCacheNames) {
        this.properties = properties;
        this.invalidationPublisher = invalidationPublisher;
        this.redisCacheFactory = new RedisCacheFactory(cacheWriter, defaultRedisCacheConfiguration);
        this.dynamic = initialCacheNames == null;
        this.initialCacheNames = initialCacheNames == null
            ? Collections.emptyList()
            : initialCacheNames.stream().filter(Objects::nonNull).distinct().toList();
        if (initialCacheNames != null && properties.getSpecs() != null) {
            // 校验 specs 中配置的 cacheName 是否已注册
            for (String specName : properties.getSpecs().keySet()) {
                if (!this.initialCacheNames.contains(specName)) {
                    LOGGER.warn("[ContiNew Starter] - Cache spec '{}' is not in registered cache "
                        + "names, please check your configuration.", specName);
                }
            }
        }
    }

    @Override
    protected Collection<? extends Cache> loadCaches() {
        Collection<Cache> caches = new ArrayList<>(initialCacheNames.size());
        for (String cacheName : initialCacheNames) {
            caches.add(createMultiLevelCache(cacheName));
        }
        return caches;
    }

    @Override
    protected Cache getMissingCache(String name) {
        return dynamic ? createMultiLevelCache(name) : null;
    }

    /**
     * 按 cacheName 的覆盖配置动态创建多级缓存
     *
     * @param cacheName 缓存名称
     * @return 多级缓存
     */
    private MultiLevelCache createMultiLevelCache(String cacheName) {
        MultiLevelCacheProperties.CacheSpec spec = properties.getSpecs() == null
            ? null
            : properties.getSpecs().get(cacheName);
        MultiLevelCacheProperties.Local localConfig = resolveLocalConfig(spec);
        RedisCacheConfiguration redisConfig = resolveRedisCacheConfiguration(spec);
        RedisCache redisCache = redisCacheFactory.createRedisCache(cacheName, redisConfig);
        LOGGER.debug("[ContiNew Starter] - Created multi-level cache '{}'.", cacheName);
        return new MultiLevelCache(cacheName, localConfig, redisCache, invalidationPublisher,
            properties.isDegradeOnRedisFailure());
    }

    /**
     * 合并全局与单 cache 的本地配置：仅显式配置过的项覆盖全局，其余继承全局默认值
     *
     * @param spec 单 cache 覆盖配置（可为 null）
     * @return 合并后的本地配置
     */
    private MultiLevelCacheProperties.Local resolveLocalConfig(
        MultiLevelCacheProperties.CacheSpec spec) {
        MultiLevelCacheProperties.Local globalLocal = properties.getLocal() != null
            ? properties.getLocal()
            : new MultiLevelCacheProperties.Local();
        MultiLevelCacheProperties.Local specLocal = spec == null ? null : spec.getLocal();
        MultiLevelCacheProperties.Local merged = new MultiLevelCacheProperties.Local();
        merged.setExpireAfterWrite(specLocal != null && specLocal
            .resolveExpireAfterWriteConfigured()
                ? specLocal.getExpireAfterWrite()
                : globalLocal.getExpireAfterWrite());
        merged.setLimit(specLocal != null && specLocal.resolveLimitConfigured()
            ? specLocal.getLimit()
            : globalLocal.getLimit());
        return merged;
    }

    /**
     * 合并全局与单 cache 的远程配置：spec 显式设置的 TTL 与空值策略优先，否则继承全局显式
     * 配置；全局与 spec 均未显式配置时沿用 Spring Cache 传入的 RedisCacheConfiguration
     * （spring.cache.redis.time-to-live / cache-null-values）
     *
     * @param spec 单 cache 覆盖配置（可为 null）
     * @return 合并后的 Redis 缓存配置
     */
    private RedisCacheConfiguration resolveRedisCacheConfiguration(
        MultiLevelCacheProperties.CacheSpec spec) {
        RedisCacheConfiguration config = redisCacheFactory.getDefaultCacheConfiguration();
        MultiLevelCacheProperties.Remote globalRemote = properties.getRemote();
        MultiLevelCacheProperties.Remote specRemote = spec == null ? null : spec.getRemote();
        Duration remoteTtl = resolveRemoteTtl(globalRemote, specRemote);
        if (remoteTtl != null) {
            config = config.entryTtl(remoteTtl);
        }
        Boolean cacheNullValues = resolveCacheNullValues(globalRemote, specRemote);
        if (cacheNullValues == null) {
            return config;
        }
        if (!cacheNullValues) {
            return config.getAllowCacheNullValues() ? config.disableCachingNullValues() : config;
        }
        return config.getAllowCacheNullValues() ? config : allowNullValues(config);
    }

    /**
     * 解析远程缓存写入过期时间，优先使用 cacheName 覆盖配置
     *
     * @param globalRemote 全局远程配置
     * @param specRemote   cacheName 覆盖配置
     * @return 写入过期时间，未配置时为 {@code null}
     */
    private static Duration resolveRemoteTtl(MultiLevelCacheProperties.Remote globalRemote,
        MultiLevelCacheProperties.Remote specRemote) {
        if (specRemote != null && specRemote.resolveExpireAfterWriteConfigured()) {
            return specRemote.getExpireAfterWrite();
        }
        if (globalRemote != null && globalRemote.resolveExpireAfterWriteConfigured()) {
            return globalRemote.getExpireAfterWrite();
        }
        return null;
    }

    /**
     * 解析是否缓存空值，优先使用 cacheName 覆盖配置
     *
     * @param globalRemote 全局远程配置
     * @param specRemote   cacheName 覆盖配置
     * @return 是否缓存空值，未配置时为 {@code null}
     */
    private static Boolean resolveCacheNullValues(
        MultiLevelCacheProperties.Remote globalRemote,
        MultiLevelCacheProperties.Remote specRemote) {
        if (specRemote != null) {
            Boolean specValue = specRemote.resolveCacheNullValues();
            if (specValue != null) {
                return specValue;
            }
        }
        return globalRemote == null ? null : globalRemote.resolveCacheNullValues();
    }

    /**
     * RedisCacheConfiguration 不可变且没有开启空值缓存的入口，基于原配置重建并保留其余设置
     *
     * @param source 原配置
     * @return 允许缓存空值的新配置
     */
    private static RedisCacheConfiguration allowNullValues(RedisCacheConfiguration source) {
        RedisCacheConfiguration rebuilt = RedisCacheConfiguration.defaultCacheConfig()
            .serializeKeysWith(source.getKeySerializationPair())
            .serializeValuesWith(source.getValueSerializationPair())
            .computePrefixWith(source.getKeyPrefix())
            .entryTtl(source.getTtlFunction());
        rebuilt = rebuilt.withConversionService(source.getConversionService());
        if (source.isTimeToIdleEnabled()) {
            rebuilt = rebuilt.enableTimeToIdle();
        }
        return source.usePrefix() ? rebuilt : rebuilt.disableKeyPrefix();
    }

    /**
     * L2（RedisCache）工厂：继承 RedisCacheManager 以暴露 protected 的 createRedisCache
     *
     * <p>
     * 为什么用继承而不是组合：{@link RedisCacheManager#createRedisCache(String, RedisCacheConfiguration)}
     * 与 {@link RedisCacheManager#getDefaultCacheConfiguration()} 均为 protected，Spring 未提供
     * 公开的工厂入口。继承是访问这两个方法的最直接方式，语义上等价于「工厂方法适配器」，
     * 而非完整的 CacheManager 使用。若未来 Spring 开放公开工厂 API，应改为组合。
     * </p>
     */
    private static class RedisCacheFactory extends RedisCacheManager {

        /**
         * 使用 Redis 缓存写入器与默认配置创建缓存工厂
         *
         * @param cacheWriter              Redis 缓存写入器
         * @param defaultCacheConfiguration 默认缓存配置
         */
        RedisCacheFactory(RedisCacheWriter cacheWriter,
            RedisCacheConfiguration defaultCacheConfiguration) {
            super(cacheWriter, defaultCacheConfiguration);
        }

        // 两个 override 仅转发 super 调用：受 JLS 6.6.2 限制，外层类无法直接访问嵌套类
        // 从 RedisCacheManager 继承的 protected 方法，必须以桥接方法形式暴露给本类使用
        @SuppressWarnings("java:S1185")
        @Override
        protected RedisCache createRedisCache(String name,
            RedisCacheConfiguration cacheConfiguration) {
            return super.createRedisCache(name, cacheConfiguration);
        }

        @SuppressWarnings("java:S1185")
        @Override
        protected RedisCacheConfiguration getDefaultCacheConfiguration() {
            return super.getDefaultCacheConfiguration();
        }
    }
}
