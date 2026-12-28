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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 默认重放防护测试：原子占位、租约所有权、有效期、释放后可重占位、并发仅一次成功
 *
 * @author Charles7c
 * @since 3.1.0
 */
class DefaultReplayGuardTest {

    /**
     * 首次占位成功，有效期内再次占位失败
     */
    @Test
    void tryAcquireShouldAllowOnlyOnceWithinTtl() {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNotNull();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNull();
        assertThat(guard.tryAcquire("nonce-2", Duration.ofSeconds(60))).isNotNull();
    }

    /**
     * 持有租约释放后同键可重新占位（验签后续失败时释放名额）
     */
    @Test
    void releaseShouldFreeTheKeyForRetry() {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        ReplayGuard.Lease lease = guard.tryAcquire("nonce-1", Duration.ofSeconds(60));
        assertThat(lease).isNotNull();
        assertThat(guard.release(lease)).isTrue();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNotNull();
    }

    /**
     * 慢请求占位过期被重新占位后，旧租约释放不生效：不误删新占位（所有权回归）
     */
    @Test
    void staleLeaseReleaseShouldNotRemoveNewPlaceholder() {
        MutableClock clock = new MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
        DefaultReplayGuard guard = new DefaultReplayGuard(clock);
        ReplayGuard.Lease staleLease = guard.tryAcquire("nonce-1", Duration.ofMillis(50));
        assertThat(staleLease).isNotNull();
        // 占位过期后同键被重新占位（新租约）
        clock.advance(Duration.ofMillis(80));
        ReplayGuard.Lease newLease = guard.tryAcquire("nonce-1", Duration.ofSeconds(60));
        assertThat(newLease).isNotNull().isNotSameAs(staleLease);
        // 旧租约释放不生效，新占位仍在
        assertThat(guard.release(staleLease)).isFalse();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNull();
        assertThat(guard.release(newLease)).isTrue();
    }

    /**
     * 租约释放仅一次生效：重复释放与外部租约释放均不生效
     */
    @Test
    void releaseShouldWorkOnlyForCurrentHolder() {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        ReplayGuard.Lease lease = guard.tryAcquire("nonce-1", Duration.ofSeconds(60));
        assertThat(guard.release(lease)).isTrue();
        // 同一租约重复释放不生效（键已删除）
        assertThat(guard.release(lease)).isFalse();
        // 非本实现签发的租约不生效
        assertThat(guard.release(new ReplayGuard.Lease() {
        })).isFalse();
    }

    /**
     * 占位过期后同键可重新占位
     */
    @Test
    void expiredEntryShouldBeReplaceable() {
        MutableClock clock = new MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
        DefaultReplayGuard guard = new DefaultReplayGuard(clock);
        assertThat(guard.tryAcquire("nonce-1", Duration.ofMillis(50))).isNotNull();
        clock.advance(Duration.ofMillis(80));
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNotNull();
    }

    /**
     * 并发抢占同一键时仅一个线程成功（原子占位）
     */
    @Test
    void concurrentAcquireShouldSucceedExactlyOnce() throws Exception {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        int threadCount = 32;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ReplayGuard.Lease>> futures = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return guard.tryAcquire("same-nonce", Duration.ofSeconds(60));
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            long successCount = 0;
            for (Future<ReplayGuard.Lease> future : futures) {
                if (future.get(5, TimeUnit.SECONDS) != null) {
                    successCount++;
                }
            }
            assertThat(successCount).isEqualTo(1);
        } finally {
            executor.shutdown();
        }
    }

    /**
     * 超大 TTL 毫秒换算溢出时过期时间饱和到上限：占位不因溢出而立即过期，
     * 同键在饱和有效期内再次占位仍被拒绝
     */
    @Test
    void hugeTtlShouldSaturateExpirationInsteadOfOverflowing() {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(Long.MAX_VALUE))).isNotNull();
        assertThat(guard.tryAcquire("nonce-1", Duration.ofSeconds(60))).isNull();
    }

    /**
     * 成功占位同样推进清理节奏：从不 release 的全成功流量下，达到清理间隔时过期条目被清除
     */
    @Test
    void acquireShouldTriggerPurgeOfExpiredEntries() {
        MutableClock clock = new MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
        DefaultReplayGuard guard = new DefaultReplayGuard(clock);
        assertThat(guard.tryAcquire("expired-nonce", Duration.ofMillis(1))).isNotNull();
        // 推进时钟使首个条目过期，随后仅通过 tryAcquire（无任何 release）累计超过清理间隔
        clock.advance(Duration.ofMillis(20));
        for (int i = 0; i < 69; i++) {
            assertThat(guard.tryAcquire("nonce-" + i, Duration.ofSeconds(60))).isNotNull();
        }
        // 第 64 次成功占位触发过期清理，expired-nonce 已被移除，仅剩 69 个有效占位
        assertThat(guard.size()).isEqualTo(69);
        assertThat(guard.tryAcquire("expired-nonce", Duration.ofSeconds(60))).isNotNull();
    }

    /**
     * 非正有效期拒绝：null、零与负 ttl 会使占位立即过期（重放防护静默失效），入口直接拒绝
     */
    @Test
    void tryAcquireShouldRejectNonPositiveTtl() {
        DefaultReplayGuard guard = new DefaultReplayGuard();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> guard.tryAcquire("nonce-1", null))
            .withMessage("Replay guard ttl must be positive");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> guard.tryAcquire("nonce-1", Duration.ZERO))
            .withMessage("Replay guard ttl must be positive");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> guard.tryAcquire("nonce-1", Duration.ofSeconds(-1)))
            .withMessage("Replay guard ttl must be positive");
    }

    /**
     * 最小清理间隔节流：操作计数命中清理间隔但距上次清理不足最小间隔时不执行全量扫描，
     * 过期条目保留到下一次越过间隔的清理窗口才被移除
     */
    @Test
    void purgeShouldBeThrottledByMinInterval() {
        MutableClock clock = new MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
        DefaultReplayGuard guard = new DefaultReplayGuard(clock);
        // 第 64 次操作触发首次清理，lastPurgeAt 落在 T0
        for (int i = 0; i < 64; i++) {
            assertThat(guard.tryAcquire("block1-" + i, Duration.ofSeconds(60))).isNotNull();
        }
        // 1ms 即过期的占位：下一次清理窗口一旦执行就会被移除
        assertThat(guard.tryAcquire("expired-1", Duration.ofMillis(1))).isNotNull();
        // 63 次占位每次推进 5ms，第 128 次操作命中清理间隔，但距上次清理仅 315ms，清理被节流
        for (int i = 0; i < 63; i++) {
            clock.advance(Duration.ofMillis(5));
            assertThat(guard.tryAcquire("block2-" + i, Duration.ofSeconds(60))).isNotNull();
        }
        // 节流窗口内全量扫描未执行，过期条目仍保留在存储中
        assertThat(guard.size()).isEqualTo(128);
        // 越过最小间隔后，下一次命中清理间隔（第 192 次操作）执行清理，过期条目被移除
        clock.advance(Duration.ofMillis(1000));
        for (int i = 0; i < 64; i++) {
            assertThat(guard.tryAcquire("block3-" + i, Duration.ofSeconds(60))).isNotNull();
        }
        assertThat(guard.size()).isEqualTo(191);
    }

    /**
     * 可推进时钟：用 advance 模拟时间流逝驱动 TTL 过期，替代真实等待
     */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return this.now;
        }
    }
}
