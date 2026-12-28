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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.redisson.config.Config;
import org.redisson.config.NameMapper;
import org.redisson.config.SingleServerConfig;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import top.continew.starter.cache.redisson.handler.NameMapperHandler;
import top.continew.starter.test.support.AutoConfigurationImportsAssert;

import java.util.Locale;

/**
 * Redisson 自动配置契约测试。
 *
 * <p>固化装配契约：模块开关（spring.data.redisson.enabled）装配条件、key-prefix 到内置
 * NameMapper 实现的回退、配置属性绑定与自定义配置合并语义。DataRedisProperties 与
 * ObjectMapper 为装配硬前置，分别以绑定后的默认实例与 Jackson 3 JsonMapper 提供；不创建
 * 真实 RedissonClient，仅验证配置器生成阶段的条件行为。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@SuppressWarnings("deprecation")
class RedissonAutoConfigurationContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(RedissonAutoConfiguration.class))
        .withUserConfiguration(DataRedisPropertiesConfiguration.class)
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());

    /**
     * imports 注册完整性：包内全部自动配置类均已登记进 AutoConfiguration.imports。
     */
    @Test
    void shouldRegisterAllAutoConfigurationClasses() {
        assertThat(AutoConfigurationImportsAssert
            .findUnregistered("top.continew.starter.cache.redisson")).isEmpty();
    }

    /**
     * 开关默认开启（matchIfMissing）：Redisson 配置定制器应注册。
     */
    @Test
    void shouldRegisterCustomizerByDefault() {
        this.contextRunner.run(context -> assertThat(context)
            .hasSingleBean(RedissonAutoConfigurationCustomizer.class));
    }

    /**
     * 开关关闭时跳过，不注册配置定制器且不影响应用启动。
     */
    @Test
    void shouldSkipSilentlyWhenDisabled() {
        this.contextRunner.withPropertyValues("spring.data.redisson.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(RedissonAutoConfigurationCustomizer.class);
            });
    }

    /**
     * 配置 key-prefix 后在 Config 根层设置内置 NameMapper，保证缓存键带前缀。
     */
    @Test
    void shouldApplyNameMapperFallbackWhenKeyPrefixConfigured() {
        this.contextRunner
            .withPropertyValues("spring.data.redisson.key-prefix=continew:cache:pre:")
            .run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                NameMapper nameMapper = config.getNameMapper();
                assertThat(nameMapper).isInstanceOf(NameMapperHandler.class);
                assertThat(nameMapper.map("user:1")).isEqualTo("continew:cache:pre:user:1");
                assertThat(nameMapper.unmap("continew:cache:pre:user:1")).isEqualTo("user:1");
            });
    }

    /**
     * 空白 key-prefix 不设置 NameMapper，避免已有名称映射被空处理器替换。
     */
    @Test
    void shouldKeepExistingNameMapperWhenKeyPrefixBlank() {
        this.contextRunner.withPropertyValues("spring.data.redisson.key-prefix=   ")
            .run(context -> {
                Config config = new Config();
                NameMapper existingRootMapper = mock(NameMapper.class);
                config.setNameMapper(existingRootMapper);
                customizer(context).customize(config);
                assertThat(config.getNameMapper()).isSameAs(existingRootMapper);
            });
    }

    /**
     * NameMapperHandler 对空白前缀直接透传名称，不拼接、不截断。
     */
    @Test
    void shouldPassThroughWhenNameMapperKeyPrefixBlank() {
        NameMapperHandler blankPrefixHandler = new NameMapperHandler("   ");
        NameMapperHandler nullPrefixHandler = new NameMapperHandler(null);
        assertThat(blankPrefixHandler.map("cache:key")).isEqualTo("cache:key");
        assertThat(blankPrefixHandler.unmap("cache:key")).isEqualTo("cache:key");
        assertThat(nullPrefixHandler.map("cache:key")).isEqualTo("cache:key");
        assertThat(nullPrefixHandler.unmap("cache:key")).isEqualTo("cache:key");
        assertThat(nullPrefixHandler.map(null)).isNull();
        assertThat(nullPrefixHandler.unmap(null)).isNull();
    }

    /**
     * 属性绑定：key-prefix 与 mode 默认未设置，覆盖值生效。
     */
    @Test
    void shouldBindKeyPrefixAndModeProperties() {
        this.contextRunner.run(context -> {
            RedissonProperties properties = context.getBean(RedissonProperties.class);
            assertThat(properties.getKeyPrefix()).isNull();
            assertThat(properties.getMode()).isNull();
        });
        this.contextRunner.withPropertyValues("spring.data.redisson.key-prefix=continew:cache:pre:",
            "spring.data.redisson.mode=cluster").run(context -> {
                RedissonProperties properties = context.getBean(RedissonProperties.class);
                assertThat(properties.getKeyPrefix()).isEqualTo("continew:cache:pre:");
                assertThat(properties.getMode()).isEqualTo(RedissonProperties.Mode.CLUSTER);
            });
    }

    /**
     * 未配置 mode 且无既有 Redisson 配置时保持单机默认行为。
     */
    @Test
    void shouldDefaultToSingleModeWhenModeAndExistingConfigAbsent() {
        this.contextRunner.run(context -> {
            Config config = new Config();
            customizer(context).customize(config);
            assertThat(config.isSingleConfig()).isTrue();
            assertThat(config.useSingleServer().getAddress()).isEqualTo("redis://localhost:6379");
        });
    }

    /**
     * 单机自定义配置合并忽略 null 与默认值，保留 Redisson 已初始化的连接参数。
     */
    @Test
    void shouldMergeSingleCustomConfigWithoutOverwritingExistingParameters() {
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.connection-pool-size=32",
            "spring.data.redisson.single-server-config.timeout=7654").run(context -> {
                Config config = new Config();
                SingleServerConfig existing = config.useSingleServer();
                existing.setAddress("redis://official:6379");
                existing.setTimeout(6500);
                existing.setConnectTimeout(4500);
                existing.setClientName("official-client");
                existing.setDatabase(5);
                customizer(context).customize(config);
                SingleServerConfig actual = config.useSingleServer();
                assertThat(actual.getConnectionPoolSize()).isEqualTo(32);
                assertThat(actual.getTimeout()).isEqualTo(7654);
                assertThat(actual.getConnectTimeout()).isEqualTo(4500);
                assertThat(actual.getClientName()).isEqualTo("official-client");
                assertThat(actual.getAddress()).isEqualTo("redis://official:6379");
                assertThat(actual.getDatabase()).isEqualTo(5);
            });
    }

    /**
     * 自定义配置中与默认值一致的 primitive 字段（如 0）不覆盖 Redisson 已初始化的非默认值。
     */
    @Test
    void shouldPreserveExistingZeroPrimitiveValuesDuringMerge() {
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.connection-pool-size=32").run(context -> {
                Config config = new Config();
                SingleServerConfig existing = config.useSingleServer();
                existing.setTimeout(0);
                existing.setRetryAttempts(0);
                customizer(context).customize(config);
                SingleServerConfig actual = config.useSingleServer();
                assertThat(actual.getConnectionPoolSize()).isEqualTo(32);
                assertThat(actual.getTimeout()).isZero();
                assertThat(actual.getRetryAttempts()).isZero();
            });
    }

    /**
     * 集群与哨兵自定义配置合并同样保留已初始化参数。
     */
    @Test
    void shouldMergeClusterAndSentinelCustomConfigsWithoutOverwritingExistingParameters() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redisson.cluster-servers-config.master-connection-pool-size=24").run(
                context -> {
                    Config config = new Config();
                    var existing = config.useClusterServers();
                    existing.addNodeAddress("redis://node1:7000");
                    existing.setTimeout(6000);
                    existing.setConnectTimeout(4000);
                    existing.setDatabase(3);
                    customizer(context).customize(config);
                    var actual = config.useClusterServers();
                    assertThat(actual.getMasterConnectionPoolSize()).isEqualTo(24);
                    assertThat(actual.getTimeout()).isEqualTo(6000);
                    assertThat(actual.getConnectTimeout()).isEqualTo(4000);
                    assertThat(actual.getDatabase()).isEqualTo(3);
                    assertThat(actual.getNodeAddresses()).containsExactly("redis://node1:7000");
                });
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=sentinel",
            "spring.data.redisson.sentinel-servers-config.master-connection-pool-size=25").run(
                context -> {
                    Config config = new Config();
                    var existing = config.useSentinelServers();
                    existing.setMasterName("official-master");
                    existing.addSentinelAddress("redis://sentinel1:26379");
                    existing.setTimeout(6100);
                    existing.setConnectTimeout(4100);
                    existing.setDatabase(4);
                    customizer(context).customize(config);
                    var actual = config.useSentinelServers();
                    assertThat(actual.getMasterConnectionPoolSize()).isEqualTo(25);
                    assertThat(actual.getTimeout()).isEqualTo(6100);
                    assertThat(actual.getConnectTimeout()).isEqualTo(4100);
                    assertThat(actual.getDatabase()).isEqualTo(4);
                    assertThat(actual.getMasterName()).isEqualTo("official-master");
                    assertThat(actual.getSentinelAddresses())
                        .containsExactly("redis://sentinel1:26379");
                });
    }

    /**
     * 凭据缺失时回退 spring.data.redis 的用户名与密码，写入 Config 根层。
     */
    @Test
    void shouldFallbackCredentialsFromRedisProperties() {
        this.contextRunner.withPropertyValues("spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.getUsername()).isEqualTo("redis-user");
                assertThat(config.getPassword()).isEqualTo("redis-pass");
                assertThat(config.useSingleServer().getUsername()).isNull();
                assertThat(config.useSingleServer().getPassword()).isNull();
            });
    }

    /**
     * 自定义服务配置凭据写入 Config 根层，优先于已有根凭据与基础 Redis 凭据。
     */
    @Test
    void shouldApplyCustomServerCredentialsToConfigRoot() {
        this.contextRunner.withPropertyValues("spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass",
            "spring.data.redisson.single-server-config.username=custom-user",
            "spring.data.redisson.single-server-config.password=custom-pass").run(context -> {
                Config config = new Config();
                config.setUsername("official-user").setPassword("official-pass");
                customizer(context).customize(config);
                assertThat(config.getUsername()).isEqualTo("custom-user");
                assertThat(config.getPassword()).isEqualTo("custom-pass");
                assertThat(config.useSingleServer().getUsername()).isNull();
                assertThat(config.useSingleServer().getPassword()).isNull();
            });
    }

    /**
     * 根凭据为空白字符串时会被服务配置凭据补齐，避免空白根值遮蔽已有服务凭据。
     */
    @Test
    void shouldLiftExistingServerCredentialsWhenRootCredentialBlank() {
        this.contextRunner.withPropertyValues("spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass").run(context -> {
                Config config = new Config();
                config.setUsername("");
                config.setPassword("   ");
                SingleServerConfig existing = config.useSingleServer();
                existing.setUsername("server-user");
                existing.setPassword("server-pass");
                customizer(context).customize(config);
                assertThat(config.getUsername()).isEqualTo("server-user");
                assertThat(config.getPassword()).isEqualTo("server-pass");
                assertThat(config.useSingleServer().getUsername()).isEqualTo("server-user");
                assertThat(config.useSingleServer().getPassword()).isEqualTo("server-pass");
            });
    }

    /**
     * 既有 Redisson 根凭据优先保留，不被 spring.data.redis 回退值覆盖。
     */
    @Test
    void shouldPreserveExistingRootCredentials() {
        this.contextRunner.withPropertyValues("spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass").run(context -> {
                Config config = new Config();
                config.setUsername("official-user").setPassword("official-pass");
                customizer(context).customize(config);
                assertThat(config.getUsername()).isEqualTo("official-user");
                assertThat(config.getPassword()).isEqualTo("official-pass");
                assertThat(config.useSingleServer().getUsername()).isNull();
                assertThat(config.useSingleServer().getPassword()).isNull();
            });
    }

    /**
     * 既有服务配置凭据优先保留，不被根配置回退值覆盖。
     */
    @Test
    void shouldPreserveExistingServerCredentials() {
        this.contextRunner.withPropertyValues("spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass").run(context -> {
                Config config = new Config();
                SingleServerConfig existing = config.useSingleServer();
                existing.setUsername("server-user");
                existing.setPassword("server-pass");
                customizer(context).customize(config);
                assertThat(config.getUsername()).isNull();
                assertThat(config.getPassword()).isNull();
                assertThat(config.useSingleServer().getUsername()).isEqualTo("server-user");
                assertThat(config.useSingleServer().getPassword()).isEqualTo("server-pass");
            });
    }

    /**
     * 未配置自定义地址时回退 spring.data.redis.url，并保留既有官方地址。
     */
    @Test
    void shouldFallbackToRedisUrlAndPreserveExistingAddress() {
        this.contextRunner.withPropertyValues("spring.data.redis.url=redis://url-host:6380").run(
            context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress())
                    .isEqualTo("redis://url-host:6380");
            });
        this.contextRunner.withPropertyValues("spring.data.redis.url=redis://url-host:6380").run(
            context -> {
                Config config = new Config();
                config.useSingleServer().setAddress("redis://official:6379");
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress())
                    .isEqualTo("redis://official:6379");
            });
    }

    /**
     * 自定义地址归一化协议前缀；未配置协议时按 SSL 开关拼接 redis/rediss。
     */
    @Test
    void shouldNormalizeCustomAndFallbackAddresses() {
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.address=  Host:6380  ").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress()).isEqualTo("redis://Host:6380");
            });
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.address=  REDIS://UpperHost:6379  ").run(
                context -> {
                    Config config = new Config();
                    customizer(context).customize(config);
                    assertThat(config.useSingleServer().getAddress())
                        .isEqualTo("REDIS://UpperHost:6379");
                });
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.address=rediss://SecureHost:6380").run(
                context -> {
                    Config config = new Config();
                    customizer(context).customize(config);
                    assertThat(config.useSingleServer().getAddress())
                        .isEqualTo("rediss://SecureHost:6380");
                });
        this.contextRunner.withPropertyValues("spring.data.redis.host=ssl-host",
            "spring.data.redis.port=6381", "spring.data.redis.ssl.enabled=true").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress())
                    .isEqualTo("rediss://ssl-host:6381");
            });
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.address=   ").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress())
                    .isEqualTo("redis://localhost:6379");
            });
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.single-server-config.address=CustomHost:6380",
            "spring.data.redis.url=redis://url-host:6381").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getAddress())
                    .isEqualTo("redis://CustomHost:6380");
            });
    }

    /**
     * redisProperties.getSsl() 为 null 时地址构建保持安全。
     */
    @Test
    void shouldHandleNullSslPropertiesSafely() {
        this.contextRunner.run(context -> {
            DataRedisProperties redisProperties = context.getBean(DataRedisProperties.class);
            ReflectionTestUtils.setField(redisProperties, "ssl", null);
            Config config = new Config();
            customizer(context).customize(config);
            assertThat(config.useSingleServer().getAddress()).isEqualTo("redis://localhost:6379");
        });
    }

    /**
     * 土耳其语环境下协议前缀判断不受 locale 影响。
     */
    @Test
    void shouldNormalizeAddressWithRootLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            this.contextRunner.withPropertyValues(
                "spring.data.redisson.single-server-config.address=REDIS://TurkishHost:6379").run(
                    context -> {
                        Config config = new Config();
                        customizer(context).customize(config);
                        assertThat(config.useSingleServer().getAddress())
                            .isEqualTo("REDIS://TurkishHost:6379");
                    });
        } finally {
            Locale.setDefault(original);
        }
    }

    /**
     * 集群地址支持协议前缀归一化并过滤空白节点。
     */
    @Test
    void shouldNormalizeClusterNodeAddressesAndIgnoreBlankNodes() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redisson.cluster-servers-config.node-addresses[0]=  Host1:7000 ",
            "spring.data.redisson.cluster-servers-config.node-addresses[1]=   ",
            "spring.data.redisson.cluster-servers-config.node-addresses[2]=rediss://Host2:7001")
            .run(
                context -> {
                    Config config = new Config();
                    customizer(context).customize(config);
                    assertThat(config.useClusterServers().getNodeAddresses())
                        .containsExactly("redis://Host1:7000", "rediss://Host2:7001");
                });
    }

    /**
     * 显式 mode 与既有 Redisson 配置模式不一致时抛出异常，并指出配置键与双方模式。
     */
    @Test
    void shouldRejectExplicitModeConflictingWithExistingMode() {
        Config existingCluster = new Config();
        existingCluster.useClusterServers().addNodeAddress("redis://node1:7000");
        assertModeConflict(existingCluster, "single", "SINGLE", "CLUSTER");
        assertModeConflict(existingCluster, "sentinel", "SENTINEL", "CLUSTER");

        Config existingSentinel = new Config();
        existingSentinel.useSentinelServers()
            .setMasterName("master")
            .addSentinelAddress("redis://sentinel1:26379");
        assertModeConflict(existingSentinel, "single", "SINGLE", "SENTINEL");
        assertModeConflict(existingSentinel, "cluster", "CLUSTER", "SENTINEL");

        Config existingSingle = new Config();
        existingSingle.useSingleServer().setAddress("redis://single:6379");
        assertModeConflict(existingSingle, "cluster", "CLUSTER", "SINGLE");
        assertModeConflict(existingSingle, "sentinel", "SENTINEL", "SINGLE");
    }

    /**
     * 未显式配置 mode 时沿用既有 Redisson 配置模式。
     */
    @Test
    void shouldFollowExistingModeWhenModeNotConfigured() {
        this.contextRunner.withPropertyValues(
            "spring.data.redisson.cluster-servers-config.master-connection-pool-size=24").run(
                context -> {
                    Config config = new Config();
                    config.useClusterServers().addNodeAddress("redis://node1:7000");
                    customizer(context).customize(config);
                    assertThat(config.isClusterConfig()).isTrue();
                    assertThat(config.useClusterServers().getMasterConnectionPoolSize())
                        .isEqualTo(24);
                });
        this.contextRunner.run(context -> {
            Config config = new Config();
            config.useSentinelServers()
                .setMasterName("official-master")
                .addSentinelAddress("redis://sentinel1:26379");
            customizer(context).customize(config);
            assertThat(config.isSentinelConfig()).isTrue();
            assertThat(config.useSentinelServers().getMasterName()).isEqualTo("official-master");
        });
        this.contextRunner.run(context -> {
            Config config = new Config();
            config.useSingleServer().setAddress("redis://official:6379");
            customizer(context).customize(config);
            assertThat(config.isSingleConfig()).isTrue();
            assertThat(config.useSingleServer().getAddress()).isEqualTo("redis://official:6379");
        });
    }

    /**
     * 显式 mode 与既有模式一致时正常合并。
     */
    @Test
    void shouldAcceptExplicitModeMatchingExistingMode() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redisson.cluster-servers-config.master-connection-pool-size=24").run(
                context -> {
                    Config config = new Config();
                    config.useClusterServers().addNodeAddress("redis://node1:7000");
                    customizer(context).customize(config);
                    assertThat(config.useClusterServers().getMasterConnectionPoolSize())
                        .isEqualTo(24);
                });
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=single").run(context -> {
            Config config = new Config();
            config.useSingleServer().setAddress("redis://official:6379");
            customizer(context).customize(config);
            assertThat(config.useSingleServer().getAddress()).isEqualTo("redis://official:6379");
        });
    }

    /**
     * 集群节点缺失时抛出明确异常，不使用 NPE。
     */
    @Test
    void shouldRejectClusterModeWithoutNodes() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster").run(context -> {
            assertThatThrownBy(() -> customizer(context).customize(new Config()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cluster-servers-config.node-addresses")
                .hasMessageContaining("spring.data.redis.cluster.nodes");
        });
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redisson.cluster-servers-config.node-addresses[0]=   ").run(context -> {
                assertThatThrownBy(() -> customizer(context).customize(new Config()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("cluster-servers-config.node-addresses");
            });
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redis.cluster.nodes[0]=   ").run(context -> {
                assertThatThrownBy(() -> customizer(context).customize(new Config()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("spring.data.redis.cluster.nodes");
            });
    }

    /**
     * 哨兵节点与 master 名称缺失时抛出明确异常。
     */
    @Test
    void shouldRejectSentinelModeWithoutNodesOrMaster() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=sentinel",
            "spring.data.redisson.sentinel-servers-config.master-name=master").run(context -> {
                assertThatThrownBy(() -> customizer(context).customize(new Config()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("sentinel-addresses")
                    .hasMessageContaining("spring.data.redis.sentinel.nodes");
            });
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=sentinel",
            "spring.data.redisson.sentinel-servers-config.sentinel-addresses[0]=Host:26379").run(
                context -> {
                    assertThatThrownBy(() -> customizer(context).customize(new Config()))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("master-name")
                        .hasMessageContaining("spring.data.redis.sentinel.master");
                });
    }

    /**
     * 集群与哨兵节点回退 spring.data.redis 配置，并应用凭据与库号回退。
     */
    @Test
    void shouldFallbackClusterNodesFromRedisProperties() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=cluster",
            "spring.data.redis.cluster.nodes[0]=redis-host:7000",
            "spring.data.redis.database=7", "spring.data.redis.username=redis-user",
            "spring.data.redis.password=redis-pass").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useClusterServers().getNodeAddresses())
                    .containsExactly("redis://redis-host:7000");
                assertThat(config.useClusterServers().getDatabase()).isEqualTo(7);
                assertThat(config.getUsername()).isEqualTo("redis-user");
                assertThat(config.getPassword()).isEqualTo("redis-pass");
            });
    }

    /**
     * 哨兵节点与 master 名称回退 spring.data.redis 配置。
     */
    @Test
    void shouldFallbackSentinelNodesAndMasterFromRedisProperties() {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=sentinel",
            "spring.data.redis.sentinel.master=my-master",
            "spring.data.redis.sentinel.nodes[0]=sentinel-host:26379",
            "spring.data.redis.database=7", "spring.data.redis.password=redis-pass").run(
                context -> {
                    Config config = new Config();
                    customizer(context).customize(config);
                    assertThat(config.useSentinelServers().getMasterName()).isEqualTo("my-master");
                    assertThat(config.useSentinelServers().getSentinelAddresses())
                        .containsExactly("redis://sentinel-host:26379");
                    assertThat(config.useSentinelServers().getDatabase()).isEqualTo(7);
                    assertThat(config.getPassword()).isEqualTo("redis-pass");
                    assertThat(config.useSentinelServers().getPassword()).isNull();
                });
    }

    /**
     * 库号合并：自定义非 0 库号生效；否则保留既有非 0 库号；再回退 spring.data.redis.database。
     */
    @Test
    void shouldResolveDatabaseFallbackForSingleMode() {
        this.contextRunner.withPropertyValues("spring.data.redis.database=7",
            "spring.data.redisson.single-server-config.database=3").run(context -> {
                Config config = new Config();
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getDatabase()).isEqualTo(3);
            });
        this.contextRunner.withPropertyValues("spring.data.redis.database=7",
            "spring.data.redisson.single-server-config.connection-pool-size=32").run(context -> {
                Config config = new Config();
                config.useSingleServer().setDatabase(5);
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getDatabase()).isEqualTo(5);
            });
        this.contextRunner.withPropertyValues("spring.data.redis.database=7",
            "spring.data.redisson.single-server-config.connection-pool-size=32").run(context -> {
                Config config = new Config();
                config.useSingleServer().setAddress("redis://official:6379");
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getDatabase()).isEqualTo(7);
            });
        this.contextRunner.withPropertyValues("spring.data.redis.database=7",
            "spring.data.redisson.single-server-config.database=0").run(context -> {
                Config config = new Config();
                config.useSingleServer().setDatabase(5);
                customizer(context).customize(config);
                assertThat(config.useSingleServer().getDatabase()).isEqualTo(5);
            });
    }

    private void assertModeConflict(Config config,
        String configuredMode,
        String expectedConfiguredMode,
        String expectedExistingMode) {
        this.contextRunner.withPropertyValues("spring.data.redisson.mode=" + configuredMode)
            .run(context -> assertThatThrownBy(() -> customizer(context).customize(config))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'spring.data.redisson.mode'")
                .hasMessageContaining(expectedConfiguredMode)
                .hasMessageContaining(expectedExistingMode));
    }

    private static RedissonAutoConfigurationCustomizer customizer(ApplicationContext context) {
        return context.getBean(RedissonAutoConfigurationCustomizer.class);
    }

    @EnableConfigurationProperties(DataRedisProperties.class)
    static class DataRedisPropertiesConfiguration {
    }
}
