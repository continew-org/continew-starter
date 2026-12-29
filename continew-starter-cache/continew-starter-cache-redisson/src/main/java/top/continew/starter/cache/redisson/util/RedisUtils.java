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

package top.continew.starter.cache.redisson.util;

import cn.hutool.core.util.ArrayUtil;
import cn.hutool.core.util.ObjectUtil;
import org.redisson.api.RBatch;
import org.redisson.api.RBucket;
import org.redisson.api.RList;
import org.redisson.api.RListAsync;
import org.redisson.api.RMap;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RTopic;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.redisson.api.options.KeysScanOptions;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.core.util.SpringUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Redis 工具类
 *
 * @author Charles7c
 * @since 1.0.0
 */
public class RedisUtils {

    // 双重检查锁定的客户端引用，volatile 保证可见性与有序性；RedissonClient 自身线程安全
    @SuppressWarnings("java:S3077")
    private static volatile RedissonClient client;

    /**
     * 禁止实例化（工具类）
     */
    private RedisUtils() {
    }

    /**
     * 获取 Redisson 客户端实例
     *
     * @return Redisson 客户端实例
     */
    public static RedissonClient getClient() {
        RedissonClient current = client;
        if (current == null || current.isShutdown() || current.isShuttingDown()) {
            synchronized (RedisUtils.class) {
                current = client;
                if (current == null || current.isShutdown() || current.isShuttingDown()) {
                    current = SpringUtils.getBean(RedissonClient.class, true);
                    if (current == null) {
                        throw new IllegalStateException("RedissonClient bean is not available");
                    }
                    client = current;
                }
            }
        }
        return current;
    }

    /**
     * 设置缓存
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     */
    public static <T> void set(String key, T value) {
        getClient().getBucket(key).set(value);
    }

    /**
     * 设置缓存
     *
     * @param <T> 缓存值类型
     * @param key      键
     * @param value    值
     * @param duration 过期时间
     */
    public static <T> void set(String key, T value, Duration duration) {
        getClient().getBucket(key).set(value, duration);
    }

    /**
     * 设置缓存
     *
     * <p>如果键已存在，则不设置</p>
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @return true：设置成功；false：设置失败
     * @since 2.10.0
     */
    public static <T> boolean setIfAbsent(String key, T value) {
        return getClient().getBucket(key).setIfAbsent(value);
    }

    /**
     * 设置缓存
     *
     * <p>如果键已存在，则不设置</p>
     *
     * @param <T> 缓存值类型
     * @param key      键
     * @param value    值
     * @param duration 过期时间
     * @return true：设置成功；false：设置失败
     * @since 2.10.0
     */
    public static <T> boolean setIfAbsent(String key, T value, Duration duration) {
        return getClient().getBucket(key).setIfAbsent(value, duration);
    }

    /**
     * 设置缓存
     * <p>如果键不存在，则不设置</p>
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @return true：设置成功；false：设置失败
     * @since 2.10.0
     */
    public static <T> boolean setIfExists(String key, T value) {
        return getClient().getBucket(key).setIfExists(value);
    }

    /**
     * 设置缓存
     * <p>如果键不存在，则不设置</p>
     *
     * @param <T> 缓存值类型
     * @param key      键
     * @param value    值
     * @param duration 过期时间
     * @return true：设置成功；false：设置失败
     * @since 2.10.0
     */
    public static <T> boolean setIfExists(String key, T value, Duration duration) {
        return getClient().getBucket(key).setIfExists(value, duration);
    }

    /**
     * 查询指定缓存
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @return 值
     */
    public static <T> T get(String key) {
        RBucket<T> bucket = getClient().getBucket(key);
        return bucket.get();
    }

    /**
     * 查询指定缓存，若不存在则返回默认值
     *
     * @param <T> 缓存值类型
     * @param key          键
     * @param defaultValue 默认值
     * @return 值
     * @since 2.15.0
     */
    public static <T> T getOrDefault(String key, T defaultValue) {
        return ObjectUtil.defaultIfNull(get(key), defaultValue);
    }

    /**
     * 设置缓存（List 集合）
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @since 2.1.1
     */
    public static <T> void setList(String key, List<T> value) {
        RList<T> list = getClient().getList(key);
        list.addAll(value);
    }

    /**
     * 设置缓存（List 集合）
     *
     * @param <T> 缓存值类型
     * @param key      键
     * @param value    值
     * @param duration 过期时间
     * @since 2.1.1
     */
    public static <T> void setList(String key, List<T> value, Duration duration) {
        RBatch batch = getClient().createBatch();
        RListAsync<T> list = batch.getList(key);
        list.addAllAsync(value);
        list.expireAsync(duration);
        batch.execute();
    }

    /**
     * 查询指定缓存（List 集合）
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @return 值
     * @since 2.1.1
     */
    public static <T> List<T> getList(String key) {
        RList<T> list = getClient().getList(key);
        return list.readAll();
    }

    /**
     * 删除缓存
     *
     * @param key 键
     * @return true：设置成功；false：设置失败
     */
    public static boolean delete(String key) {
        return getClient().getBucket(key).delete();
    }

    /**
     * 删除缓存
     *
     * @param pattern 键模式
     */
    public static void deleteByPattern(String pattern) {
        getClient().getKeys().deleteByPattern(pattern);
    }

    /**
     * 递增 1
     *
     * @param key 键
     * @return 当前值
     * @since 2.0.1
     */
    public static long incr(String key) {
        return getClient().getAtomicLong(key).incrementAndGet();
    }

    /**
     * 递减 1
     *
     * @param key 键
     * @return 当前值
     * @since 2.0.1
     */
    public static long decr(String key) {
        return getClient().getAtomicLong(key).decrementAndGet();
    }

    /**
     * 设置缓存过期时间
     *
     * @param key      键
     * @param duration 过期时间
     * @return true：设置成功；false：设置失败
     */
    public static boolean expire(String key, Duration duration) {
        return getClient().getBucket(key).expire(duration);
    }

    /**
     * 查询缓存剩余过期时间
     *
     * @param key 键
     * @return 缓存剩余过期时间（单位：毫秒）
     */
    public static long getTimeToLive(String key) {
        return getClient().getBucket(key).remainTimeToLive();
    }

    /**
     * 是否存在指定缓存
     *
     * @param key 键
     * @return true：存在；false：不存在
     */
    public static boolean exists(String key) {
        return getClient().getKeys().countExists(key) > 0;
    }

    /**
     * 查询缓存列表
     *
     * @param pattern 键模式
     * @return 缓存列表
     */
    public static Collection<String> keys(String pattern) {
        KeysScanOptions options = KeysScanOptions.defaults();
        options.pattern(pattern);
        return getClient().getKeys().getKeysStream(options).toList();
    }

    /**
     * 设置 Hash 中指定字段的值
     *
     * @param <T> 缓存值类型
     * @param key   Hash 键
     * @param field 字段
     * @param value 值
     * @since 2.13.4
     */
    public static <T> void hSet(String key, String field, T value) {
        RMap<String, T> map = getClient().getMap(key);
        map.put(field, value);
    }

    /**
     * 获取 Hash 中指定字段的值
     *
     * @param <T> 缓存值类型
     * @param key   Hash 键
     * @param field 字段
     * @return 值
     * @since 2.13.4
     */
    public static <T> T hGet(String key, String field) {
        RMap<String, T> map = getClient().getMap(key);
        return map.get(field);
    }

    /**
     * 获取整个 Hash 的所有字段值
     *
     * @param <T> 缓存值类型
     * @param key Hash 键
     * @return Map
     * @since 2.13.4
     */
    public static <T> Map<String, T> hGetAll(String key) {
        RMap<String, T> map = getClient().getMap(key);
        return map.readAllMap();
    }

    /**
     * 判断 Hash 中是否存在指定字段
     *
     * @param key   Hash 键
     * @param field 字段
     * @return true：存在；false：不存在
     * @since 2.13.4
     */
    public static boolean hExists(String key, String field) {
        RMap<String, ?> map = getClient().getMap(key);
        return map.containsKey(field);
    }

    /**
     * 删除 Hash 中指定字段
     *
     * @param key    Hash 键
     * @param fields 字段数组
     * @return 删除成功的字段数量
     * @since 2.13.4
     */
    public static long hDel(String key, String... fields) {
        RMap<String, ?> map = getClient().getMap(key);
        return map.fastRemove(fields);
    }

    /**
     * 添加元素到 ZSet 中
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @param score 分数
     * @return true：添加成功；false：添加失败
     * @since 2.7.3
     */
    public static <T> boolean zAdd(String key, T value, double score) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.add(score, value);
    }

    /**
     * 查询 ZSet 中指定元素的分数
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @return 分数（null 表示元素不存在）
     * @since 2.7.3
     */
    public static <T> Double zScore(String key, T value) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.getScore(value);
    }

    /**
     * 查询 ZSet 中指定元素的排名
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @return 排名（从 0 开始，null 表示元素不存在）
     * @since 2.7.3
     */
    public static <T> Integer zRank(String key, T value) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.rank(value);
    }

    /**
     * 查询 ZSet 中的元素个数
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @return 元素个数
     * @since 2.7.3
     */
    public static <T> int zSize(String key) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.size();
    }

    /**
     * 从 ZSet 中删除指定元素
     *
     * @param <T> 缓存值类型
     * @param key   键
     * @param value 值
     * @return true：删除成功；false：删除失败
     * @since 2.7.3
     */
    public static <T> boolean zRemove(String key, T value) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.remove(value);
    }

    /**
     * 删除 ZSet 中指定分数范围内的元素
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @param min 最小分数（包含）
     * @param max 最大分数（包含）
     * @return 删除的元素个数
     * @since 2.7.3
     */
    public static <T> int zRemoveRangeByScore(String key, double min, double max) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.removeRangeByScore(min, true, max, true);
    }

    /**
     * 删除 ZSet 中指定排名范围内的元素
     *
     * <p>
     * 索引从 0 开始。<code>-1</code> 表示最高分，<code>-2</code> 表示第二高分。
     * </p>
     *
     * @param <T> 缓存值类型
     * @param key        键
     * @param startIndex 起始索引
     * @param endIndex   结束索引
     * @return 删除的元素个数
     * @since 2.7.3
     */
    public static <T> int zRemoveRangeByRank(String key, int startIndex, int endIndex) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.removeRangeByRank(startIndex, endIndex);
    }

    /**
     * 根据分数范围查询 ZSet 中的元素列表
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @param min 最小分数（包含）
     * @param max 最大分数（包含）
     * @return 元素列表
     * @since 2.7.3
     */
    public static <T> Collection<T> zRangeByScore(String key, double min, double max) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.valueRange(min, true, max, true);
    }

    /**
     * 根据分数范围查询 ZSet 中的元素列表
     *
     * @param <T> 缓存值类型
     * @param key    键
     * @param min    最小分数（包含）
     * @param max    最大分数（包含）
     * @param offset 偏移量
     * @param count  数量
     * @return 元素列表
     * @since 2.7.3
     */
    public static <T> Collection<T> zRangeByScore(String key, double min, double max, int offset,
        int count) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.valueRange(min, true, max, true, offset, count);
    }

    /**
     * 根据分数范围查询 ZSet 中的元素个数
     *
     * @param <T> 缓存值类型
     * @param key 键
     * @param min 最小分数（包含）
     * @param max 最大分数（包含）
     * @return 元素个数
     * @since 2.7.3
     */
    public static <T> int zCountRangeByScore(String key, double min, double max) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        return zSet.count(min, true, max, true);
    }

    /**
     * 计算 ZSet 中多个元素的分数之和
     *
     * @param <T> 缓存值类型
     * @param key    键
     * @param values 值列表
     * @return 分数之和
     * @since 2.7.3
     */
    public static <T> double zSum(String key, Collection<T> values) {
        RScoredSortedSet<T> zSet = getClient().getScoredSortedSet(key);
        double sum = 0;
        for (T value : values) {
            Double score = zSet.getScore(value);
            if (score != null) {
                sum += score;
            }
        }
        return sum;
    }

    /**
     * 限流
     *
     * @param key          键
     * @param rateType     限流类型（OVERALL：全局限流；PER_CLIENT：单机限流）
     * @param rate         速率（指定时间间隔产生的令牌数）
     * @param rateInterval 速率间隔（时间间隔，单位：秒）
     * @return true：成功；false：失败
     */
    public static boolean rateLimit(String key, RateType rateType, int rate, int rateInterval) {
        return rateLimit(key, rateType, rate, Duration.ofSeconds(rateInterval));
    }

    /**
     * 限流
     *
     * @param key          键
     * @param rateType     限流类型（OVERALL：全局限流；PER_CLIENT：单机限流）
     * @param rate         速率（指定时间间隔产生的令牌数）
     * @param rateInterval 速率间隔（时间间隔）
     * @return true：成功；false：失败
     */
    public static boolean rateLimit(String key, RateType rateType, int rate,
        Duration rateInterval) {
        RRateLimiter rateLimiter = getClient().getRateLimiter(key);
        rateLimiter.trySetRate(rateType, rate, rateInterval);
        return rateLimiter.tryAcquire(1);
    }

    /**
     * 发布消息
     *
     * @param <T> 缓存值类型
     * @param name     主题名称
     * @param msg      发送数据
     * @param consumer 自定义处理
     * @since 2.13.4
     */
    public static <T> void publish(String name, T msg, Consumer<T> consumer) {
        RTopic topic = getClient().getTopic(name);
        topic.publish(msg);
        consumer.accept(msg);
    }

    /**
     * 发布消息
     *
     * @param <T> 缓存值类型
     * @param name 主题名称
     * @param msg  发送数据
     * @since 2.13.4
     */
    public static <T> void publish(String name, T msg) {
        RTopic topic = getClient().getTopic(name);
        topic.publish(msg);
    }

    /**
     * 订阅消息
     *
     * @param <T> 缓存值类型
     * @param name     主题名称
     * @param clazz    消息类型
     * @param consumer 自定义处理
     * @since 2.13.4
     */
    public static <T> void subscribe(String name, Class<T> clazz, Consumer<T> consumer) {
        RTopic topic = getClient().getTopic(name);
        topic.addListener(clazz, (channel, msg) -> consumer.accept(msg));
    }

    /**
     * 格式化键，将各子键用 : 拼接起来
     *
     * @param subKeys 子键列表
     * @return 键
     */
    public static String formatKey(String... subKeys) {
        return String.join(StringConstants.COLON, ArrayUtil.removeBlank(subKeys));
    }
}
