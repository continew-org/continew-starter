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
import org.redisson.config.BaseConfig;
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
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import top.continew.starter.cache.redisson.handler.NameMapperHandler;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.constant.StringConstants;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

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
    private static final String SINGLE_SERVER_CONFIG_PREFIX =
        "spring.data.redisson.single-server-config";
    private static final String CLUSTER_SERVERS_CONFIG_PREFIX =
        "spring.data.redisson.cluster-servers-config";
    private static final String SENTINEL_SERVERS_CONFIG_PREFIX =
        "spring.data.redisson.sentinel-servers-config";
    private static final String PROPERTY_DATABASE = "database";
    private static final String PROPERTY_USERNAME = "username";
    private static final String PROPERTY_PASSWORD = "password";

    public RedissonAutoConfiguration(RedissonProperties properties,
        DataRedisProperties redisProperties,
        ObjectMapper objectMapper) {
        this.properties = properties;
        this.redisProperties = redisProperties;
        this.objectMapper = objectMapper;
    }

    @Bean
    public RedissonAutoConfigurationCustomizer redissonAutoConfigurationCustomizer(
        Environment environment) {
        return config -> {
            RedissonProperties.Mode mode = resolveMode(config);
            String protocolPrefix = redisProperties.getSsl() != null && redisProperties.getSsl()
                .isEnabled()
                    ? REDISS_PROTOCOL_PREFIX
                    : REDIS_PROTOCOL_PREFIX;
            switch (mode) {
                case CLUSTER -> this.buildClusterModeConfig(config, protocolPrefix, environment);
                case SENTINEL -> this.buildSentinelModeConfig(config, protocolPrefix, environment);
                default -> this.buildSingleModeConfig(config, protocolPrefix, environment);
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
        if (configured != null && configured != existing) {
            throw new IllegalStateException("'spring.data.redisson.mode' is " + configured
                + " but Redisson has already been initialized in " + existing
                + " mode; align 'spring.data.redisson.mode' with Redisson auto-configuration "
                + "or remove the conflicting Redis properties.");
        }
        return existing;
    }

    /**
     * 构建集群模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     * @param environment    环境
     */
    private void buildClusterModeConfig(Config config,
        String protocolPrefix,
        Environment environment) {
        ClusterServersConfig clusterServersConfig = config.useClusterServers();
        ClusterServersConfig customClusterServersConfig = properties.getClusterServersConfig();
        int customDatabase = customClusterServersConfig != null
            ? customClusterServersConfig.getDatabase()
            : 0;
        if (customClusterServersConfig != null) {
            mergeCustomServerConfig(customClusterServersConfig, clusterServersConfig,
                new Config().useClusterServers(), environment, CLUSTER_SERVERS_CONFIG_PREFIX,
                "nodeAddresses", PROPERTY_DATABASE, PROPERTY_USERNAME, PROPERTY_PASSWORD);
        }
        // Redis Cluster 仅支持 DB 0，不回退 spring.data.redis.database
        if (customDatabase != 0) {
            clusterServersConfig.setDatabase(customDatabase);
        }
        if (customClusterServersConfig != null) {
            List<String> customNodes = normalizeAddresses(protocolPrefix,
                customClusterServersConfig.getNodeAddresses());
            if (CollUtil.isNotEmpty(customNodes)) {
                clusterServersConfig.setNodeAddresses(customNodes);
            }
        }
        // 下方配置如果为空，则使用 Redis 的配置
        if (CollUtil.isEmpty(clusterServersConfig.getNodeAddresses())) {
            DataRedisProperties.Cluster cluster = redisProperties.getCluster();
            List<String> nodes = cluster != null ? cluster.getNodes() : null;
            List<String> normalizedNodes = normalizeAddresses(protocolPrefix, nodes);
            if (CollUtil.isEmpty(normalizedNodes)) {
                throw new IllegalStateException(
                    "Redis cluster nodes must be configured via "
                        + "'spring.data.redisson.cluster-servers-config.node-addresses' "
                        + "or 'spring.data.redis.cluster.nodes'.");
            }
            clusterServersConfig.setNodeAddresses(normalizedNodes);
        }
        applyCredentials(config, clusterServersConfig, customClusterServersConfig);
        // Key 前缀
        applyKeyPrefix(config);
    }

    /**
     * 构建哨兵模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     * @param environment    环境
     */
    private void buildSentinelModeConfig(Config config,
        String protocolPrefix,
        Environment environment) {
        SentinelServersConfig sentinelServersConfig = config.useSentinelServers();
        SentinelServersConfig customSentinelServersConfig = properties.getSentinelServersConfig();
        int existingDatabase = sentinelServersConfig.getDatabase();
        int customDatabase = customSentinelServersConfig != null
            ? customSentinelServersConfig.getDatabase()
            : 0;
        if (customSentinelServersConfig != null) {
            mergeCustomServerConfig(customSentinelServersConfig, sentinelServersConfig,
                new Config().useSentinelServers(), environment, SENTINEL_SERVERS_CONFIG_PREFIX,
                "sentinelAddresses", "masterName", PROPERTY_DATABASE, PROPERTY_USERNAME,
                PROPERTY_PASSWORD);
        }
        sentinelServersConfig.setDatabase(resolveDatabase(customDatabase, existingDatabase));
        applyCustomSentinelConfig(sentinelServersConfig, customSentinelServersConfig,
            protocolPrefix);
        // 下方配置如果为空，则使用 Redis 的配置
        DataRedisProperties.Sentinel sentinel = redisProperties.getSentinel();
        applyFallbackSentinelNodes(sentinelServersConfig, sentinel, protocolPrefix);
        applyFallbackSentinelMaster(sentinelServersConfig, sentinel);
        applyCredentials(config, sentinelServersConfig, customSentinelServersConfig);
        // Key 前缀
        applyKeyPrefix(config);
    }

    private static void applyCustomSentinelConfig(SentinelServersConfig target,
        SentinelServersConfig custom,
        String protocolPrefix) {
        if (custom == null) {
            return;
        }
        List<String> customNodes = normalizeAddresses(protocolPrefix,
            custom.getSentinelAddresses());
        if (CollUtil.isNotEmpty(customNodes)) {
            target.setSentinelAddresses(customNodes);
        }
        if (CharSequenceUtil.isNotBlank(custom.getMasterName())) {
            target.setMasterName(custom.getMasterName());
        }
    }

    private void applyFallbackSentinelNodes(SentinelServersConfig target,
        DataRedisProperties.Sentinel sentinel,
        String protocolPrefix) {
        if (CollUtil.isNotEmpty(target.getSentinelAddresses())) {
            return;
        }
        List<String> nodes = sentinel != null ? sentinel.getNodes() : null;
        List<String> normalizedNodes = normalizeAddresses(protocolPrefix, nodes);
        if (CollUtil.isEmpty(normalizedNodes)) {
            throw new IllegalStateException(
                "Redis sentinel nodes must be configured via "
                    + "'spring.data.redisson.sentinel-servers-config.sentinel-addresses' "
                    + "or 'spring.data.redis.sentinel.nodes'.");
        }
        target.setSentinelAddresses(normalizedNodes);
    }

    private void applyFallbackSentinelMaster(SentinelServersConfig target,
        DataRedisProperties.Sentinel sentinel) {
        if (CharSequenceUtil.isNotBlank(target.getMasterName())) {
            return;
        }
        String master = sentinel != null ? sentinel.getMaster() : null;
        if (CharSequenceUtil.isBlank(master)) {
            throw new IllegalStateException(
                "Redis sentinel master must be configured via "
                    + "'spring.data.redisson.sentinel-servers-config.master-name' "
                    + "or 'spring.data.redis.sentinel.master'.");
        }
        target.setMasterName(master);
    }

    /**
     * 构建单机模式配置
     *
     * @param config         配置
     * @param protocolPrefix 协议前缀
     * @param environment    环境
     */
    private void buildSingleModeConfig(Config config,
        String protocolPrefix,
        Environment environment) {
        SingleServerConfig singleServerConfig = config.useSingleServer();
        SingleServerConfig customSingleServerConfig = properties.getSingleServerConfig();
        int existingDatabase = singleServerConfig.getDatabase();
        int customDatabase = customSingleServerConfig != null
            ? customSingleServerConfig.getDatabase()
            : 0;
        if (customSingleServerConfig != null) {
            mergeCustomServerConfig(customSingleServerConfig, singleServerConfig,
                new Config().useSingleServer(), environment, SINGLE_SERVER_CONFIG_PREFIX,
                "address", PROPERTY_DATABASE, PROPERTY_USERNAME, PROPERTY_PASSWORD);
        }
        // 自定义配置未显式指定非 0 库号时，保留已有库号或回退 spring.data.redis.database
        singleServerConfig.setDatabase(resolveDatabase(customDatabase, existingDatabase));
        // 下方配置如果为空，则使用 Redis 的配置
        if (customSingleServerConfig != null) {
            String customAddress = normalizeAddress(protocolPrefix,
                customSingleServerConfig.getAddress());
            if (CharSequenceUtil.isNotBlank(customAddress)) {
                singleServerConfig.setAddress(customAddress);
            }
        }
        if (CharSequenceUtil.isBlank(singleServerConfig.getAddress())) {
            String url = normalizeAddress(protocolPrefix, redisProperties.getUrl());
            singleServerConfig.setAddress(CharSequenceUtil.isNotBlank(url)
                ? url
                : protocolPrefix + redisProperties.getHost() + StringConstants.COLON
                    + redisProperties.getPort());
        }
        applyCredentials(config, singleServerConfig, customSingleServerConfig);
        // Key 前缀
        applyKeyPrefix(config);
    }

    /**
     * 合并自定义服务配置：仅写入显式配置或偏离 Redisson 默认值的属性，保留已初始化的连接参数
     *
     * <p>显式配置按 Environment 实际绑定的顶层键识别（键名去除 -/_ 并转小写后与属性名比较），
     * 命中即写入，即使值等于 Redisson 默认值；程序化设置且未被 Environment 绑定的值回退为与
     * 默认值的内容比较，非标量对象通过 BeanUtil.beanToMap 比较顶层属性（嵌套对象按 equals，
     * 不做深度递归）。</p>
     *
     * @param custom            自定义配置
     * @param target            目标配置
     * @param defaults          默认配置
     * @param environment       环境
     * @param prefix            配置前缀
     * @param ignoredProperties 忽略的属性名
     * @param <T>               配置类型
     */
    private static <T extends BaseConfig<?>> void mergeCustomServerConfig(T custom,
        T target,
        T defaults,
        Environment environment,
        String prefix,
        String... ignoredProperties) {
        Map<String, Object> defaultValues = BeanUtil.beanToMap(defaults);
        Set<String> explicitProperties = collectExplicitProperties(environment, prefix);
        CopyOptions copyOptions = CopyOptions.create()
            .ignoreNullValue()
            .setIgnoreProperties(ignoredProperties)
            .setPropertiesFilter((field, value) -> shouldCopyProperty(field.getName(), value,
                defaultValues, explicitProperties));
        BeanUtil.copyProperties(custom, target, copyOptions);
    }

    private static Set<String> collectExplicitProperties(Environment environment, String prefix) {
        if (environment == null) {
            return Set.of();
        }
        BindResult<Map<String, Object>> bindResult = Binder.get(environment)
            .bind(prefix, Bindable.mapOf(String.class, Object.class));
        if (!bindResult.isBound()) {
            return Set.of();
        }
        Set<String> propertyNames = new HashSet<>();
        for (String name : bindResult.get().keySet()) {
            propertyNames.add(normalizePropertyName(name));
        }
        return propertyNames;
    }

    private static boolean shouldCopyProperty(String name,
        Object value,
        Map<String, Object> defaultValues,
        Set<String> explicitProperties) {
        if (value == null) {
            return false;
        }
        if (explicitProperties.contains(normalizePropertyName(name))) {
            return true;
        }
        return !isDefaultValue(value, defaultValues.get(name));
    }

    private static boolean isDefaultValue(Object value, Object defaultValue) {
        if (defaultValue == null) {
            return false;
        }
        if (isScalarValue(value) || isScalarValue(defaultValue)) {
            return Objects.deepEquals(value, defaultValue);
        }
        if (Objects.deepEquals(value, defaultValue)) {
            return true;
        }
        if (!value.getClass().equals(defaultValue.getClass())) {
            return false;
        }
        return BeanUtil.beanToMap(value).equals(BeanUtil.beanToMap(defaultValue));
    }

    private static boolean isScalarValue(Object value) {
        return value instanceof CharSequence || value instanceof Number || value instanceof Boolean
            || value instanceof Character || value instanceof Enum<?> || value instanceof URI
            || value instanceof URL || value instanceof Collection<?> || value instanceof Map<?, ?>
            || value.getClass().isArray();
    }

    private static String normalizePropertyName(String name) {
        return name.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    private int resolveDatabase(int customDatabase, int existingDatabase) {
        if (customDatabase != 0) {
            return customDatabase;
        }
        return existingDatabase == 0 ? redisProperties.getDatabase() : existingDatabase;
    }

    private void applyCredentials(Config config, BaseConfig<?> serverConfig, BaseConfig<?> custom) {
        applyCredential(config::setUsername,
            config.getUsername(),
            custom != null ? custom.getUsername() : null,
            serverConfig.getUsername(),
            redisProperties.getUsername());
        applyCredential(config::setPassword,
            config.getPassword(),
            custom != null ? custom.getPassword() : null,
            serverConfig.getPassword(),
            redisProperties.getPassword());
    }

    private static void applyCredential(Consumer<String> setter,
        String rootCredential,
        String customCredential,
        String serverCredential,
        String fallbackCredential) {
        if (CharSequenceUtil.isNotBlank(customCredential)) {
            setter.accept(customCredential);
            return;
        }
        if (CharSequenceUtil.isNotBlank(rootCredential)) {
            return;
        }
        if (CharSequenceUtil.isNotBlank(serverCredential)) {
            // 根层非 null 空白值会遮蔽服务配置凭据，需用服务凭据覆盖
            if (rootCredential != null) {
                setter.accept(serverCredential);
            }
            return;
        }
        if (CharSequenceUtil.isNotBlank(fallbackCredential)) {
            setter.accept(fallbackCredential);
        }
    }

    private void applyKeyPrefix(Config config) {
        String keyPrefix = properties.getKeyPrefix();
        if (CharSequenceUtil.isNotBlank(keyPrefix)) {
            config.setNameMapper(new NameMapperHandler(keyPrefix));
        }
    }

    private static List<String> normalizeAddresses(String protocolPrefix,
        List<String> addresses) {
        if (addresses == null || addresses.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> normalized = new ArrayList<>(addresses.size());
        for (String address : addresses) {
            if (CharSequenceUtil.isNotBlank(address)) {
                normalized.add(normalizeAddress(protocolPrefix, address));
            }
        }
        return normalized;
    }

    private static String normalizeAddress(String protocolPrefix, String address) {
        String trimmed = address == null ? "" : address.trim();
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith(REDIS_PROTOCOL_PREFIX)) {
            return REDIS_PROTOCOL_PREFIX + trimmed.substring(REDIS_PROTOCOL_PREFIX.length());
        }
        if (lower.startsWith(REDISS_PROTOCOL_PREFIX)) {
            return REDISS_PROTOCOL_PREFIX + trimmed.substring(REDISS_PROTOCOL_PREFIX.length());
        }
        return protocolPrefix + trimmed;
    }
}
