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

package top.continew.starter.cache.redisson.autoconfigure;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.text.CharSequenceUtil;
import org.redisson.codec.JsonJackson3Codec;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.Config;
import org.redisson.config.SentinelServersConfig;
import org.redisson.config.SingleServerConfig;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import top.continew.starter.cache.redisson.handler.NameMapperHandler;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.constant.StringConstants;

import java.util.List;

/**
 * Redisson 自动配置
 *
 * @author gengwei.zheng（<a href="https://gitee.com/herodotus/dante-engine">Dante Engine</a>）
 * @author Charles7c
 * @since 1.0.0
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "spring.data.redisson", name = PropertiesConstants.ENABLED,
    havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(RedissonProperties.class)
public class RedissonAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedissonAutoConfiguration.class);
    private final RedissonProperties properties;
    private final DataRedisProperties redisProperties;
    private final ObjectMapper objectMapper;
    private static final String REDIS_PROTOCOL_PREFIX = "redis://";
    private static final String REDISS_PROTOCOL_PREFIX = "rediss://";

    public RedissonAutoConfiguration(RedissonProperties properties,
        DataRedisProperties redisProperties,
        ObjectMapper objectMapper) {
        this.properties = properties;
        this.redisProperties = redisProperties;
        this.objectMapper = objectMapper;
    }

    @Bean
    public RedissonAutoConfigurationCustomizer redissonAutoConfigurationCustomizer() {
        return config -> {
            RedissonProperties.Mode mode = resolveMode(config);
            String protocolPrefix = redisProperties.getSsl() != null && redisProperties.getSsl()
                .isEnabled()
                    ? REDISS_PROTOCOL_PREFIX
                    : REDIS_PROTOCOL_PREFIX;
            applyCredentials(config, redisProperties.getUsername(), redisProperties
                .getPassword());
            switch (mode) {
                case CLUSTER -> this.buildClusterModeConfig(config, protocolPrefix);
                case SENTINEL -> this.buildSentinelModeConfig(config, protocolPrefix);
                default -> this.buildSingleModeConfig(config, protocolPrefix);
            }
            // Jackson 处理：JsonJackson3Codec 对传入的 ObjectMapper 不会追加多态类型信息（与 2.x
            // JsonJacksonCodec 行为不同），需基于容器 mapper 重建并显式开启 @class 类型，
            // 否则对象值序列化丢失类型、读回变为 LinkedHashMap
            ObjectMapper codecMapper = objectMapper.rebuild()
                .activateDefaultTypingAsProperty(BasicPolymorphicTypeValidator.builder()
                    .allowIfBaseType(Object.class)
                    .build(), DefaultTyping.NON_FINAL, "@class")
                .build();
            config.setCodec(new JsonJackson3Codec(codecMapper));
            LOGGER.debug(
                "[ContiNew Starter] - Auto Configuration 'Redisson' completed initialization.");
        };
    }

    /**
     * 解析实际模式：Redisson 官方自动配置已初始化某一模式时，Config 只能沿用该模式
     *
     * @param config 配置
     * @return 模式
     */
    private RedissonProperties.Mode resolveMode(Config config) {
        RedissonProperties.Mode existing = null;
        if (config.isClusterConfig()) {
            existing = RedissonProperties.Mode.CLUSTER;
        } else if (config.isSentinelConfig()) {
            existing = RedissonProperties.Mode.SENTINEL;
        } else if (config.isSingleConfig()) {
            existing = RedissonProperties.Mode.SINGLE;
        }
        RedissonProperties.Mode configured = properties.getMode();
        if (existing == null) {
            return configured != null ? configured : RedissonProperties.Mode.SINGLE;
        }
        if (configured != null && configured != RedissonProperties.Mode.SINGLE
            && configured != existing) {
            throw new IllegalStateException("'spring.data.redisson.mode' is " + configured
                + " but Redisson has already been initialized in " + existing + " mode; "
                + "configure matching 'spring.data.redis." + configured.name().toLowerCase()
                + "' properties.");
        }
        return existing;
    }

    private static void applyCredentials(Config config, String username, String password) {
        if (CharSequenceUtil.isBlank(config.getUsername()) && CharSequenceUtil.isNotBlank(
            username)) {
            config.setUsername(username);
        }
        if (CharSequenceUtil.isBlank(config.getPassword()) && CharSequenceUtil.isNotBlank(
            password)) {
            config.setPassword(password);
        }
    }

    /**
     * 构建集群模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     */
    private void buildClusterModeConfig(Config config, String protocolPrefix) {
        ClusterServersConfig clusterServersConfig = config.useClusterServers();
        ClusterServersConfig customClusterServersConfig = properties.getClusterServersConfig();
        if (customClusterServersConfig != null) {
            BeanUtil.copyProperties(customClusterServersConfig, clusterServersConfig, CopyOptions
                .create()
                .setIgnoreProperties("nodeAddresses")
                .ignoreNullValue());
            if (CollUtil.isNotEmpty(customClusterServersConfig.getNodeAddresses())) {
                clusterServersConfig.setNodeAddresses(customClusterServersConfig
                    .getNodeAddresses().stream().map(a -> normalizeAddress(protocolPrefix, a))
                    .toList());
            }
        }
        // 下方配置如果为空，则使用 Redis 的配置
        if (CollUtil.isEmpty(clusterServersConfig.getNodeAddresses())) {
            DataRedisProperties.Cluster cluster = redisProperties.getCluster();
            List<String> nodes = cluster != null ? cluster.getNodes() : null;
            if (CollUtil.isEmpty(nodes)) {
                throw new IllegalStateException(
                    "Redis cluster nodes must be configured via "
                        + "'spring.data.redisson.cluster-servers-config.node-addresses' "
                        + "or 'spring.data.redis.cluster.nodes'.");
            }
            nodes.stream().map(node -> normalizeAddress(protocolPrefix, node))
                .forEach(clusterServersConfig::addNodeAddress);
        }
        // Key 前缀
        if (CharSequenceUtil.isNotBlank(properties.getKeyPrefix())) {
            clusterServersConfig.setNameMapper(new NameMapperHandler(properties.getKeyPrefix()));
        }
    }

    /**
     * 构建哨兵模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     */
    private void buildSentinelModeConfig(Config config, String protocolPrefix) {
        SentinelServersConfig sentinelServersConfig = config.useSentinelServers();
        int existingDatabase = sentinelServersConfig.getDatabase();
        SentinelServersConfig customSentinelServersConfig = properties.getSentinelServersConfig();
        if (customSentinelServersConfig != null) {
            BeanUtil.copyProperties(customSentinelServersConfig, sentinelServersConfig, CopyOptions
                .create()
                .setIgnoreProperties("sentinelAddresses")
                .ignoreNullValue());
            if (CollUtil.isNotEmpty(customSentinelServersConfig.getSentinelAddresses())) {
                sentinelServersConfig
                    .setSentinelAddresses(customSentinelServersConfig.getSentinelAddresses()
                        .stream().map(a -> normalizeAddress(protocolPrefix, a)).toList());
            }
        }
        if (customSentinelServersConfig == null || customSentinelServersConfig.getDatabase() == 0) {
            sentinelServersConfig.setDatabase(existingDatabase != 0
                ? existingDatabase
                : redisProperties.getDatabase());
        }
        // 下方配置如果为空，则使用 Redis 的配置
        DataRedisProperties.Sentinel sentinel = redisProperties.getSentinel();
        if (CollUtil.isEmpty(sentinelServersConfig.getSentinelAddresses())) {
            List<String> nodes = sentinel != null ? sentinel.getNodes() : null;
            if (CollUtil.isEmpty(nodes)) {
                throw new IllegalStateException(
                    "Redis sentinel nodes must be configured via "
                        + "'spring.data.redisson.sentinel-servers-config.sentinel-addresses' "
                        + "or 'spring.data.redis.sentinel.nodes'.");
            }
            nodes.stream().map(node -> normalizeAddress(protocolPrefix, node))
                .forEach(sentinelServersConfig::addSentinelAddress);
        }
        if (CharSequenceUtil.isBlank(sentinelServersConfig.getMasterName())) {
            String master = sentinel != null ? sentinel.getMaster() : null;
            if (CharSequenceUtil.isBlank(master)) {
                throw new IllegalStateException(
                    "Redis sentinel master must be configured via "
                        + "'spring.data.redisson.sentinel-servers-config.master-name' "
                        + "or 'spring.data.redis.sentinel.master'.");
            }
            sentinelServersConfig.setMasterName(master);
        }
        // Key 前缀
        if (CharSequenceUtil.isNotBlank(properties.getKeyPrefix())) {
            sentinelServersConfig.setNameMapper(new NameMapperHandler(properties.getKeyPrefix()));
        }
    }

    /**
     * 构建单机模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     */
    private void buildSingleModeConfig(Config config, String protocolPrefix) {
        SingleServerConfig singleServerConfig = config.useSingleServer();
        int existingDatabase = singleServerConfig.getDatabase();
        SingleServerConfig customSingleServerConfig = properties.getSingleServerConfig();
        if (customSingleServerConfig != null) {
            BeanUtil.copyProperties(customSingleServerConfig, singleServerConfig, CopyOptions
                .create()
                .ignoreNullValue());
            if (CharSequenceUtil.isNotBlank(customSingleServerConfig.getAddress())) {
                singleServerConfig.setAddress(normalizeAddress(protocolPrefix,
                    customSingleServerConfig.getAddress()));
            }
        }
        // 自定义配置未显式指定非 0 库号时，保留已有库号或回退 spring.data.redis.database
        if (customSingleServerConfig == null || customSingleServerConfig.getDatabase() == 0) {
            singleServerConfig.setDatabase(existingDatabase != 0
                ? existingDatabase
                : redisProperties.getDatabase());
        }
        if (CharSequenceUtil.isBlank(singleServerConfig.getAddress())) {
            String url = redisProperties.getUrl();
            singleServerConfig.setAddress(CharSequenceUtil.isNotBlank(url)
                ? url
                : protocolPrefix + redisProperties.getHost() + StringConstants.COLON
                    + redisProperties.getPort());
        }
        // Key 前缀
        if (CharSequenceUtil.isNotBlank(properties.getKeyPrefix())) {
            singleServerConfig.setNameMapper(new NameMapperHandler(properties.getKeyPrefix()));
        }
    }

    private static String normalizeAddress(String protocolPrefix, String address) {
        String trimmed = address.trim();
        String lower = trimmed.toLowerCase();
        if (lower.startsWith(REDIS_PROTOCOL_PREFIX) || lower.startsWith(REDISS_PROTOCOL_PREFIX)) {
            return trimmed;
        }
        return protocolPrefix + trimmed;
    }
}
