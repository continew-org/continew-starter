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

package top.continew.starter.openapi.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 默认重放防护实现（基于 JVM 内存）
 *
 * <p>用 {@link ConcurrentHashMap#compute} 保证「过期检查 + 占位」的原子性，等效于
 * setIfAbsent 语义；每次占位生成唯一 token 写入租约，释放时按 token 比对删除，
 * 慢请求占位过期被重新占位后，其旧租约的释放不会误删新占位。仅适用于单实例部署：
 * 多实例部署时各实例 nonce 互不可见，无法全局去重，使用方必须定义 Bean 覆盖为
 * 集中式存储（如 Redis）实现。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
public class DefaultReplayGuard implements ReplayGuard {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultReplayGuard.class);

    /**
     * 每隔多少次占位/释放操作触发一次过期清理尝试
     */
    private static final long CLEAN_INTERVAL = 64;

    /**
     * 两次全量过期清理的最小间隔（毫秒）：高并发下避免在请求线程高频全量扫描
     */
    private static final long MIN_PURGE_INTERVAL_MILLIS = 1000;

    private static final AtomicLong TOKEN_SEQUENCE = new AtomicLong();

    private final Map<String, Entry> store = new ConcurrentHashMap<>();

    private final AtomicLong operationCount = new AtomicLong();

    private final Clock clock;

    private final Object purgeLock = new Object();

    private volatile long lastPurgeAtMillis;

    /**
     * 使用系统默认时钟创建重放防护
     */
    public DefaultReplayGuard() {
        this(Clock.systemDefaultZone());
    }

    /**
     * 指定时钟构造：过期判定统一取自注入时钟，测试注入可推进时钟替代真实等待
     *
     * @param clock 过期判定基准时钟
     */
    public DefaultReplayGuard(Clock clock) {
        this.clock = clock;
    }

    /**
     * 原子占位：键不存在或已过期时写入并在有效期内拒绝相同键
     *
     * @param nonceKey nonce 去重键
     * @param ttl      占位有效期（必须为正数）
     * @return 占位成功（首次出现）返回租约（释放占位时须原样传回），键在有效期内已存在返回 {@code null}
     * @throws IllegalArgumentException 当 ttl 为 null 或非正时（非正有效期会使占位立即过期，重放防护静默失效）
     */
    @Override
    public Lease tryAcquire(String nonceKey, Duration ttl) {
        requirePositiveTtl(ttl);
        long now = clock.millis();
        // 大 TTL 相加溢出会得到负的过期时间（占位立即过期、重放防护静默失效），饱和到上限
        long expireAt = saturatedAdd(now, toMillisSaturated(ttl));
        long token = TOKEN_SEQUENCE.incrementAndGet();
        boolean[] acquired = {false};
        // compute 对同一键串行执行，「过期即重占位」判定不会与并发请求交错
        store.compute(nonceKey, (key, oldEntry) -> {
            if (oldEntry == null || oldEntry.expireAt <= now) {
                acquired[0] = true;
                return new Entry(expireAt, token);
            }
            return oldEntry;
        });
        // 成功占位同样计入清理节奏，全成功流量（从不 release）下过期条目也能被清理
        if (acquired[0]) {
            maybePurge();
        }
        return acquired[0] ? new LeaseImpl(nonceKey, token) : null;
    }

    @Override
    public boolean release(Lease lease) {
        if (!(lease instanceof LeaseImpl(String nonceKey, long token))) {
            return false;
        }
        boolean[] removed = {false};
        // 按 token 比对删除：占位过期后被重新占位（token 已更新）时旧租约释放不生效
        store.compute(nonceKey, (key, current) -> {
            if (current != null && current.token == token) {
                removed[0] = true;
                return null;
            }
            return current;
        });
        maybePurge();
        return removed[0];
    }

    /**
     * 触发一次过期清理尝试：操作计数命中清理间隔且距上次清理超过最小间隔时执行全量扫描，
     * 过期条目移除使用弱一致快照，并发占用不阻塞请求线程
     */
    private void maybePurge() {
        if (operationCount.incrementAndGet() % CLEAN_INTERVAL != 0) {
            return;
        }
        long now = clock.millis();
        if (now - lastPurgeAtMillis < MIN_PURGE_INTERVAL_MILLIS) {
            return;
        }
        synchronized (purgeLock) {
            long current = clock.millis();
            if (current - lastPurgeAtMillis < MIN_PURGE_INTERVAL_MILLIS) {
                return;
            }
            lastPurgeAtMillis = current;
            store.entrySet().removeIf(entry -> entry.getValue().expireAt <= current);
            LOGGER.debug(
                "[ContiNew Starter] - Default replay guard purged expired nonce entries, remain: {}",
                store.size());
        }
    }

    /**
     * 校验占位有效期必须为正数
     *
     * @param ttl 占位有效期
     */
    private static void requirePositiveTtl(Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Replay guard ttl must be positive");
        }
    }

    /**
     * 转换为毫秒，超出 long 范围时饱和到上限（超大 TTL 的占位按永不立即过期处理）
     *
     * <p>入口已校验 ttl 为正数，此处溢出仅来自正向毫秒换算。</p>
     *
     * @param ttl 占位有效期
     * @return 毫秒值，溢出时返回 {@link Long#MAX_VALUE}
     */
    private static long toMillisSaturated(Duration ttl) {
        try {
            return ttl.toMillis();
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * 饱和加法，溢出时返回 {@link Long#MAX_VALUE}
     *
     * @param a 加数
     * @param b 加数
     * @return 饱和和
     */
    private static long saturatedAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }

    /**
     * 当前占位条目数（包内可见，仅供测试观察清理效果）
     *
     * @return 占位条目数
     */
    int size() {
        return store.size();
    }

    /**
     * 占位条目（过期时间与占位 token，token 用于释放时的所有权比对）
     *
     * @param expireAt 过期时间（epoch 毫秒）
     * @param token    占位 token
     */
    private record Entry(long expireAt, long token) {
    }

    /**
     * 占位租约（键与 token，release 时按 token 比对删除）
     *
     * @param nonceKey nonce 去重键
     * @param token    占位 token
     */
    private record LeaseImpl(String nonceKey, long token) implements Lease {
    }
}
