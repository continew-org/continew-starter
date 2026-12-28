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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.cache.Cache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import top.continew.starter.cache.multicache.autoconfigure.MultiLevelCacheProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 多级缓存失效广播消息编解码与解析测试
 *
 * @author KAI
 * @since 3.1.0
 */
class CacheInvalidationPublisherTest {

    private static final String TOPIC = "test-topic";

    @Test
    @DisplayName("cacheName 含百分号/竖线时广播转义解码无损，key 含分隔符也精确失效单个键")
    void testEscapedCacheNameAndSpecialKeysRoundTrip() {
        String cacheName = "cache%7C|name";
        String[] keys = {"plain", "a|b", "a%b", "~", "%7C", "", "|~%|"};
        for (String key : keys) {
            assertRoundTripEvictsOnlyTargetKey(cacheName, key);
        }
    }

    private void assertRoundTripEvictsOnlyTargetKey(String cacheName, String key) {
        StringRedisTemplate template = mockRedisTemplate();
        List<String> sent = new ArrayList<>();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer(invocation -> {
                sent.add(invocation.getArgument(1));
                return 1L;
            });
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        CacheInvalidationPublisher targetPublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        MultiLevelCacheManager targetManager = newManager(writer, targetPublisher, cacheName);
        targetPublisher.setCacheManager(targetManager);
        Cache targetCache = targetManager.getCache(cacheName);
        targetCache.put(key, "stale");
        targetCache.put("keep", "keep-stale");
        // 另一节点直接写共享 L2，本节点 L1 仍保留旧值
        Cache remoteCache = newManager(writer, null, cacheName).getCache(cacheName);
        remoteCache.put(key, "fresh");
        remoteCache.put("keep", "keep-fresh");
        assertEquals("stale", targetCache.get(key).get());
        sent.clear();

        CacheInvalidationPublisher sourcePublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        sourcePublisher.publish(cacheName, key, false);
        assertEquals(1, sent.size());
        String message = sent.get(0);
        String[] parts = message.split("\\|", 4);
        assertEquals(4, parts.length, "cacheName 中的竖线必须转义，避免消息段错位");
        assertEquals("false", parts[1]);
        assertEquals(key, parts[3], "key 位于末尾，允许包含分隔符与百分号");

        targetPublisher.onMessage(new FakeMessage(message), null);
        assertEquals("fresh", targetCache.get(key).get(), "目标键的本地 L1 应已失效");
        assertEquals("keep-stale", targetCache.get("keep").get(), "其他键的本地 L1 不应受影响");
        assertEquals(1, sent.size(), "收到广播后只清本地，不级联再广播");
    }

    @Test
    @DisplayName("key 为 null 或 allEntries 为 true 按清空整个 cacheName 语义广播")
    void testClearSemanticsForNullKeyAndAllEntries() {
        String cacheName = "CLEAR:";
        assertClearAll(cacheName, null, false);
        assertClearAll(cacheName, "ignored", true);
    }

    private void assertClearAll(String cacheName, String key, boolean allEntries) {
        StringRedisTemplate template = mockRedisTemplate();
        List<String> sent = new ArrayList<>();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer(invocation -> {
                sent.add(invocation.getArgument(1));
                return 1L;
            });
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        CacheInvalidationPublisher targetPublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        MultiLevelCacheManager targetManager = newManager(writer, targetPublisher, cacheName);
        targetPublisher.setCacheManager(targetManager);
        Cache targetCache = targetManager.getCache(cacheName);
        targetCache.put("k1", "stale-1");
        targetCache.put("k2", "stale-2");
        Cache remoteCache = newManager(writer, null, cacheName).getCache(cacheName);
        remoteCache.put("k1", "fresh-1");
        remoteCache.put("k2", "fresh-2");
        sent.clear();

        new CacheInvalidationPublisher(template, TOPIC).publish(cacheName, key, allEntries);
        String message = sent.get(0);
        assertEquals("true", message.split("\\|", 4)[1]);
        targetPublisher.onMessage(new FakeMessage(message), null);
        assertEquals("fresh-1", targetCache.get("k1").get());
        assertEquals("fresh-2", targetCache.get("k2").get());
    }

    @Test
    @DisplayName("key 为 ~ 时只失效该键，不会误判为清空整个 cacheName")
    void testTildeKeyDoesNotClearAll() {
        StringRedisTemplate template = mockRedisTemplate();
        List<String> sent = new ArrayList<>();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer(invocation -> {
                sent.add(invocation.getArgument(1));
                return 1L;
            });
        String cacheName = "CLEAR:";
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        CacheInvalidationPublisher targetPublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        MultiLevelCacheManager targetManager = newManager(writer, targetPublisher, cacheName);
        targetPublisher.setCacheManager(targetManager);
        Cache targetCache = targetManager.getCache(cacheName);
        targetCache.put("~", "tilde-stale");
        targetCache.put("keep", "keep-stale");
        Cache remoteCache = newManager(writer, null, cacheName).getCache(cacheName);
        remoteCache.put("~", "tilde-fresh");
        remoteCache.put("keep", "keep-fresh");
        sent.clear();

        new CacheInvalidationPublisher(template, TOPIC).publish(cacheName, "~", false);
        targetPublisher.onMessage(new FakeMessage(sent.get(0)), null);
        assertEquals("tilde-fresh", targetCache.get("~").get());
        assertEquals("keep-stale", targetCache.get("keep").get());
    }

    @Test
    @DisplayName("未知 cacheName 的消息忽略且不触发动态创建缓存")
    void testUnknownCacheNameIgnored() {
        CacheInvalidationPublisher publisher = new CacheInvalidationPublisher(mockRedisTemplate(),
            TOPIC);
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        MultiLevelCacheManager dynamicManager = new MultiLevelCacheManager(writer,
            RedisCacheConfiguration.defaultCacheConfig().serializeKeysWith(
                RedisSerializationContext.SerializationPair
                    .fromSerializer(new StringRedisSerializer())),
            new MultiLevelCacheProperties(), publisher, null);
        dynamicManager.afterPropertiesSet();
        publisher.setCacheManager(dynamicManager);

        publisher.onMessage(new FakeMessage("other-node|false|MISSING:|k1"), null);
        assertTrue(dynamicManager.getCacheNames().isEmpty(), "未知 cacheName 不应触发动态缓存创建");
    }

    @Test
    @DisplayName("格式非法消息与本节点消息均忽略，不影响本地 L1")
    void testMalformedAndSelfMessageIgnored() {
        StringRedisTemplate template = mockRedisTemplate();
        List<String> sent = new ArrayList<>();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer(invocation -> {
                sent.add(invocation.getArgument(1));
                return 1L;
            });
        String cacheName = "MALFORMED:";
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        CacheInvalidationPublisher targetPublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        MultiLevelCacheManager targetManager = newManager(writer, targetPublisher, cacheName);
        targetPublisher.setCacheManager(targetManager);
        Cache targetCache = targetManager.getCache(cacheName);
        targetCache.put("k1", "stale");
        Cache remoteCache = newManager(writer, null, cacheName).getCache(cacheName);
        remoteCache.put("k1", "fresh");
        sent.clear();

        targetPublisher.onMessage(new FakeMessage(""), null);
        targetPublisher.onMessage(new FakeMessage("other-node|false|MALFORMED"), null);
        targetPublisher.onMessage(new FakeMessage("other-node|false|MALFORMED:"), null);
        targetPublisher.onMessage(new FakeMessage("other-node|yes|MALFORMED:|k1"), null);
        assertEquals("stale", targetCache.get("k1").get(), "非法消息不应清本地 L1");

        // 本节点发出的消息不应重复处理
        targetPublisher.publish(cacheName, "k1", false);
        targetPublisher.onMessage(new FakeMessage(sent.get(0)), null);
        assertEquals("stale", targetCache.get("k1").get(), "本节点消息应被忽略");
    }

    @Test
    @DisplayName("key 含竖线时按完整 key 精确失效，不误伤前缀相同的键")
    void testKeyContainingSeparatorEvictsExactKey() {
        StringRedisTemplate template = mockRedisTemplate();
        List<String> sent = new ArrayList<>();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer(invocation -> {
                sent.add(invocation.getArgument(1));
                return 1L;
            });
        String cacheName = "PIPE:";
        FakeRedisCacheWriter writer = new FakeRedisCacheWriter();
        CacheInvalidationPublisher targetPublisher = new CacheInvalidationPublisher(template,
            TOPIC);
        MultiLevelCacheManager targetManager = newManager(writer, targetPublisher, cacheName);
        targetPublisher.setCacheManager(targetManager);
        Cache targetCache = targetManager.getCache(cacheName);
        targetCache.put("a", "stale-a");
        targetCache.put("a|b", "stale-ab");
        Cache remoteCache = newManager(writer, null, cacheName).getCache(cacheName);
        remoteCache.put("a", "fresh-a");
        remoteCache.put("a|b", "fresh-ab");
        sent.clear();

        new CacheInvalidationPublisher(template, TOPIC).publish(cacheName, "a|b", false);
        assertEquals(1, sent.size());
        targetPublisher.onMessage(new FakeMessage(sent.get(0)), null);
        assertEquals("fresh-ab", targetCache.get("a|b").get(), "含竖线的 key 应完整失效");
        assertEquals("stale-a", targetCache.get("a").get(), "前缀相同的其他键不应被误伤");
    }

    @Test
    @DisplayName("广播发送异常不向外抛出，不影响本地失效流程")
    void testPublishFailureDoesNotPropagate() {
        StringRedisTemplate template = mockRedisTemplate();
        Mockito.when(template.convertAndSend(Mockito.anyString(), Mockito.anyString()))
            .thenThrow(new RuntimeException("publish failed"));
        CacheInvalidationPublisher publisher = new CacheInvalidationPublisher(template, TOPIC);
        assertDoesNotThrow(() -> publisher.publish("CACHE:", "k1", false));
    }

    private static StringRedisTemplate mockRedisTemplate() {
        return Mockito.mock(StringRedisTemplate.class);
    }

    private static MultiLevelCacheManager newManager(FakeRedisCacheWriter writer,
        CacheInvalidationPublisher publisher, String cacheName) {
        MultiLevelCacheManager manager = new MultiLevelCacheManager(writer,
            RedisCacheConfiguration.defaultCacheConfig()
                .serializeKeysWith(RedisSerializationContext.SerializationPair
                    .fromSerializer(new StringRedisSerializer()))
                .entryTtl(Duration.ofHours(1)),
            new MultiLevelCacheProperties(), publisher, List.of(cacheName));
        manager.afterPropertiesSet();
        return manager;
    }
}
