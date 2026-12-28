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

package top.continew.starter.cache.multicache.aspect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import top.continew.starter.cache.multicache.annotation.MultiCacheRefresh;
import top.continew.starter.cache.multicache.autoconfigure.MultiLevelCacheProperties;
import top.continew.starter.cache.multicache.cache.FakeRedisCacheWriter;
import top.continew.starter.cache.multicache.cache.MultiLevelCacheManager;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.Delayed;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 多级缓存定时刷新切面测试（验证刷新真实回源并更新缓存，而不是被 @Cacheable 命中短路）
 *
 * @author KAI
 * @since 3.0.0
 */
class MultiCacheRefreshAspectTest {

    private static final String CACHE_NAME = "REFRESH:";
    private static final String SELF_CACHE_KEY = "self";
    private static final String MATRIX_CACHE_KEY = "matrix";

    @Test
    @DisplayName("缓存命中期间后台刷新真实回源并更新缓存")
    void testRefreshUpdatesCachedValue() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            TestConfig.class)) {
            RefreshService service = context.getBean(RefreshService.class);
            assertEquals("v1", service.load());
            assertEquals("v1", service.load());
            // 等待后台刷新：先失效该键再经代理重放，方法应重新执行并写回新值
            Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !"v1".equals(service.load()));
            String value = service.load();
            assertTrue(Integer.parseInt(value.substring(1)) >= 2, "方法应被重新执行");
            assertEquals(1, context.getBean(MultiCacheRefreshAspect.class).getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("单方法任务数达上限时淘汰最久未用任务，其他方法仍能注册并刷新")
    void testPerMethodTaskCapKeepsOtherMethodsWorking() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            PerMethodCappedConfig.class)) {
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            RefreshService service = context.getBean(RefreshService.class);
            for (int i = 0; i < 5; i++) {
                service.loadByKey("k" + i);
            }
            assertEquals(2, aspect.getRefreshTaskCount(), "动态参数方法应按方法上限封顶");
            String cached = service.load();
            assertEquals(3, aspect.getRefreshTaskCount(), "其他方法不应因上限被静默丢弃");
            awaitRefreshed(service, cached);
            assertEquals(3, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("全局任务数达上限时淘汰最久未用任务，新方法仍能注册并刷新")
    void testGlobalTaskCapEvictsLeastRecentlyUsed() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            GlobalCappedConfig.class)) {
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            RefreshService service = context.getBean(RefreshService.class);
            service.loadByKey("g0");
            service.loadByKey("g1");
            service.loadByKey("g2");
            assertEquals(2, aspect.getRefreshTaskCount());
            String cached = service.load();
            assertEquals(2, aspect.getRefreshTaskCount(), "全局上限应淘汰旧任务而不是丢弃新任务");
            awaitRefreshed(service, cached);
        }
    }

    @Test
    @DisplayName("哈希碰撞实参按值语义注册为不同任务并各自刷新")
    void testCollidingHashArgumentsRegisterDistinctTasks() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            TestConfig.class)) {
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            RefreshService service = context.getBean(RefreshService.class);
            String firstA = service.loadByCollisionKey("Aa");
            String firstB = service.loadByCollisionKey("BB");
            assertEquals(2, aspect.getRefreshTaskCount(), "String 哈希碰撞的实参不应共用刷新任务");
            Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !firstA.equals(service.loadByCollisionKey("Aa"))
                    && !firstB.equals(service.loadByCollisionKey("BB")));
        }
    }

    @Test
    @DisplayName("数组实参注册时拷贝快照，调用后修改原数组不影响任务键匹配")
    void testArrayArgumentsUseSnapshot() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            TestConfig.class)) {
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            RefreshService service = context.getBean(RefreshService.class);
            String[] tags = {"a", "b"};
            String first = service.loadByArgs("p", tags);
            assertEquals(1, aspect.getRefreshTaskCount());
            tags[0] = "changed";
            String second = service.loadByArgs("p", new String[] {"a", "b"});
            assertEquals(first, second);
            assertEquals(1, aspect.getRefreshTaskCount(), "原数组被修改不应改变已注册任务快照");
            service.loadByArgs("p", new String[] {"changed", "b"});
            assertEquals(2, aspect.getRefreshTaskCount(), "不同数组内容应注册不同任务");
        }
    }

    @Test
    @DisplayName("日志与任务标识不输出方法实参")
    void testLogsAndTaskKeyDoNotLeakArguments() {
        Logger logger = (Logger) LoggerFactory.getLogger(MultiCacheRefreshAspect.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            PerMethodCappedConfig.class)) {
            RefreshService service = context.getBean(RefreshService.class);
            service.loadByKey("secret-token-1");
            service.loadByKey("secret-token-2");
            service.loadByKey("secret-token-3");
            List<String> messages = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
            assertFalse(messages.isEmpty());
            assertTrue(messages.stream().noneMatch(message -> message.contains("secret-token")),
                "日志不得输出方法实参: " + messages);
            assertTrue(messages.stream()
                .anyMatch(message -> message.contains("loadByKey(java.lang.String)#")),
                "任务标识应包含方法签名与参数摘要: " + messages);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
        }
    }

    @Test
    @DisplayName("接口 @CacheConfig 的 cacheNames 与 keyGenerator 生效并支持刷新")
    void testInterfaceCacheConfigResolvedOnImplementationMethod() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            InterfaceCacheConfigCglibConfig.class)) {
            CacheConfigApi service = context.getBean(CacheConfigApi.class);
            PrefixKeyGenerator keyGenerator = context.getBean("customKeyGenerator",
                PrefixKeyGenerator.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            String initial = service.loadByKey("a");
            assertEquals("a-v1", initial);
            assertEquals(1, aspect.getRefreshTaskCount());
            Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !initial.equals(service.loadByKey("a")));
            assertTrue(keyGenerator.calls.get() >= 3, "刷新重放应使用 @CacheConfig 声明的 keyGenerator");
        }
    }

    @Test
    @DisplayName("接口方法声明 @Cacheable/@CacheConfig 时 JDK 代理实现类可解析并刷新")
    void testInterfaceAnnotationsResolvedWithJdkProxy() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            InterfaceCacheJdkProxyConfig.class)) {
            CacheApi service = context.getBean(CacheApi.class);
            assertTrue(AopUtils.isJdkDynamicProxy(service), "测试应覆盖 JDK 动态代理场景");
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("v1", service.load());
            assertEquals("v1", service.load());
            assertEquals(1, aspect.getRefreshTaskCount());
            Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !"v1".equals(service.load()));
        }
    }

    @Test
    @DisplayName("缺少 @Cacheable 或 cacheNames 为空时不注册刷新任务")
    void testNoCacheableOrEmptyCacheNamesDoesNotRegister() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            NoCachingConfig.class)) {
            NoNameService service = context.getBean(NoNameService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("v1", service.loadWithoutCacheNames());
            assertEquals("x", service.loadWithoutCacheable());
            assertEquals(0, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("SpEL key 不支持，不注册刷新任务但方法正常返回")
    void testSpelKeyDoesNotRegister() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
            TestConfig.class)) {
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            String first = service.loadWithSpelKey("a");
            assertEquals(first, service.loadWithSpelKey("a"));
            assertEquals(0, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("初始调度被拒绝时清理任务记录，不抛异常")
    void testInitialScheduleRejectionCleansTask() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenThrow(new RejectedExecutionException("rejected"));
        try (AnnotationConfigApplicationContext context = newContext(RaceConfig.class, scheduler)) {
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("v1", service.load());
            assertEquals(0, aspect.getRefreshTaskCount());
            assertEquals("v1", service.load());
            assertEquals(0, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("自续期调度被拒绝时停止任务并清理记录")
    void testRescheduleRejectionStopsTask() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<RecordingFuture> futures = new ArrayList<>();
        AtomicInteger scheduleCalls = new AtomicInteger();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                if (scheduleCalls.incrementAndGet() == 1) {
                    RecordingFuture future = new RecordingFuture();
                    futures.add(future);
                    return future;
                }
                throw new RejectedExecutionException("rejected");
            });
        try (AnnotationConfigApplicationContext context = newContext(RaceConfig.class, scheduler)) {
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("v1", service.load());
            assertEquals(1, aspect.getRefreshTaskCount());
            ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
            Mockito.verify(scheduler, Mockito.times(1)).schedule(captor.capture(),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
            captor.getValue().run();
            assertEquals(0, aspect.getRefreshTaskCount(), "调度被拒绝后应清理任务记录");
            assertTrue(futures.get(0).isCancelled(), "被拒绝续期的旧 future 应取消");
            assertEquals("v2", service.load(), "刷新已更新缓存");
            assertEquals(0, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("destroy 取消任务、阻止后续注册且幂等")
    void testDestroyCancelsTasksAndPreventsRegistration() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        RecordingFuture future = new RecordingFuture();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> future);
        try (AnnotationConfigApplicationContext context = newContext(RaceConfig.class, scheduler)) {
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("k1-v1", service.loadByKey("k1"));
            assertEquals(1, aspect.getRefreshTaskCount());
            aspect.destroy();
            assertTrue(future.isCancelled());
            assertEquals(0, aspect.getRefreshTaskCount());
            assertEquals("k2-v2", service.loadByKey("k2"));
            assertEquals(0, aspect.getRefreshTaskCount(), "销毁后不应再注册任务");
            aspect.destroy();
            Mockito.verify(scheduler, Mockito.times(1)).shutdownNow();
            Mockito.verify(scheduler, Mockito.times(1)).schedule(Mockito.any(Runnable.class),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
        }
    }

    @Test
    @DisplayName("刷新异常后线程刷新标记清理，同一线程仍可注册新任务")
    void testRefreshingFlagClearedAfterRefreshFailure() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        RecordingFuture future = new RecordingFuture();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> future);
        try (AnnotationConfigApplicationContext context = newContext(RaceConfig.class, scheduler)) {
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("failing-v1", service.loadFailingOnRefresh());
            assertEquals(1, aspect.getRefreshTaskCount());
            ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
            Mockito.verify(scheduler, Mockito.times(1)).schedule(captor.capture(),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
            captor.getValue().run();
            assertEquals(1, aspect.getRefreshTaskCount(), "刷新失败任务应保留并按重试间隔续期");
            service.loadByKey("after-fail");
            assertEquals(2, aspect.getRefreshTaskCount(), "刷新异常后线程标记必须清理，后续调用仍可注册");
        }
    }

    @Test
    @DisplayName("可变参数数组注册时拷贝快照，刷新重放不受调用后数组修改影响")
    void testVarargsSnapshotUsedForReplay() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> new RecordingFuture());
        try (AnnotationConfigApplicationContext context = newContext(RaceConfig.class, scheduler)) {
            RefreshService service = context.getBean(RefreshService.class);
            String[] tags = {"a", "b"};
            assertEquals("p:a,b-v1", service.loadByArgs("p", tags));
            tags[0] = "changed";
            ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
            Mockito.verify(scheduler, Mockito.times(1)).schedule(captor.capture(),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
            captor.getValue().run();
            assertEquals("p:a,b-v2", service.loadByArgs("p", new String[] {"a", "b"}),
                "刷新重放应使用注册时的参数快照");
            assertEquals("p:changed,b-v3", service.loadByArgs("p", new String[] {"changed", "b"}),
                "修改后的数组内容不应被写入缓存");
        }
    }

    @Test
    @DisplayName("方法修改数组实参后，连续刷新仍按注册快照失效并重放且不重复注册任务")
    void testMutatingArgsUsesPreInvocationSnapshot() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return new RecordingFuture();
            });
        try (AnnotationConfigApplicationContext context = newContext(MutatingArgsConfig.class,
            scheduler)) {
            MutatingArgsService service = context.getBean(MutatingArgsService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            MultiLevelCacheManager cacheManager = context.getBean(MultiLevelCacheManager.class);
            String[] values = {"a", "b"};
            assertEquals("a,b-v1", service.load(values));
            assertEquals("mutated", values[0], "测试方法应已修改调用方数组");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(1, scheduled.size());
            Cache cache = cacheManager.getCache(CACHE_NAME);
            assertNotNull(cache);

            scheduled.get(0).run();
            assertEquals("a,b-v2", cache.get("a,b").get(),
                "第一次刷新应按注册时原键失效并回源写回");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(2, scheduled.size());

            scheduled.get(1).run();
            assertEquals("a,b-v3", cache.get("a,b").get(),
                "第二次刷新仍应按注册时原键失效并回源写回");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(3, scheduled.size());
            MutationObservation observation = context.getBean(MutationObservation.class);
            assertEquals(List.of("a,b", "a,b", "a,b"), observation.receivedValues(),
                "目标方法每次都应收到注册时的完整参数值");
            assertTrue(observation.receivedDistinctInstances(),
                "目标方法每次应收到独立参数数组副本");

            cache.evict("a,b");
            assertEquals("a,b-v4", service.load(new String[] {"a", "b"}),
                "缓存失效后再次以原参数调用应正常回源");
            assertEquals(1, aspect.getRefreshTaskCount(),
                "以原参数再次调用不应新增刷新任务");
            assertEquals(3, scheduled.size(), "已有任务不应重复调度");
        }
    }

    @Test
    @DisplayName("方法修改可变参数数组后，连续刷新仍按注册快照失效并重放")
    void testMutatingVarargsUsesPreInvocationSnapshot() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return new RecordingFuture();
            });
        try (AnnotationConfigApplicationContext context = newContext(MutatingArgsConfig.class,
            scheduler)) {
            MutatingArgsService service = context.getBean(MutatingArgsService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            MultiLevelCacheManager cacheManager = context.getBean(MultiLevelCacheManager.class);
            String[] tags = {"a", "b"};
            assertEquals("p:a,b-v1", service.loadVarargs("p", tags));
            assertEquals("mutated", tags[0], "测试方法应已修改调用方可变参数数组");
            assertEquals(1, aspect.getRefreshTaskCount());
            Cache cache = cacheManager.getCache(CACHE_NAME);
            assertNotNull(cache);

            scheduled.get(0).run();
            assertEquals("p:a,b-v2", cache.get("p:a:b").get(),
                "第一次刷新应按注册时原键失效并回源写回");
            scheduled.get(1).run();
            assertEquals("p:a,b-v3", cache.get("p:a:b").get(),
                "第二次刷新仍应按注册时原键失效并回源写回");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(3, scheduled.size());
            MutationObservation observation = context.getBean(MutationObservation.class);
            assertEquals(List.of("a,b", "a,b", "a,b"), observation.receivedValues(),
                "可变参数每次都应收到注册时的完整值");
            assertTrue(observation.receivedDistinctInstances(),
                "可变参数每次应收到独立数组副本");
        }
    }

    @Test
    @DisplayName("自引用数组实参快照不递归溢出，任务可注册并刷新")
    void testSelfReferencingArraySnapshotDoesNotOverflow() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return new RecordingFuture();
            });
        try (
            AnnotationConfigApplicationContext context = newContext(SelfReferencingArgsConfig.class,
                scheduler)) {
            SelfReferencingArgsService service = context.getBean(SelfReferencingArgsService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            MultiLevelCacheManager cacheManager = context.getBean(MultiLevelCacheManager.class);
            Object[] cyclic = new Object[1];
            cyclic[0] = cyclic;
            assertEquals("self-v1", service.load(cyclic));
            assertEquals(1, aspect.getRefreshTaskCount());
            Cache cache = cacheManager.getCache(CACHE_NAME);
            assertNotNull(cache);
            scheduled.get(0).run();
            assertEquals("self-v2", cache.get(SELF_CACHE_KEY).get(), "自引用数组参数任务应可正常刷新");
            assertEquals(1, aspect.getRefreshTaskCount());
            cache.evict(SELF_CACHE_KEY);
            assertEquals("self-v3", service.load(cyclic));
            assertEquals(1, aspect.getRefreshTaskCount(), "同一自引用数组参数不应重复注册任务");
        }
    }

    @Test
    @DisplayName("自引用 Object[][] 实参快照不抛异常，任务可注册并连续刷新且重放隔离")
    void testSelfReferencingTypedArraySnapshotDoesNotFail() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return new RecordingFuture();
            });
        try (
            AnnotationConfigApplicationContext context = newContext(SelfReferencingArgsConfig.class,
                scheduler)) {
            MatrixArgsService service = context.getBean(MatrixArgsService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            MultiLevelCacheManager cacheManager = context.getBean(MultiLevelCacheManager.class);
            Object[][] cyclic = new Object[1][];
            cyclic[0] = cyclic;
            assertEquals("matrix-1-v1", service.loadMatrix(cyclic));
            assertEquals(1, aspect.getRefreshTaskCount(), "自引用 Object[][] 参数应能注册刷新任务");
            Cache cache = cacheManager.getCache(CACHE_NAME);
            assertNotNull(cache);
            assertEquals(1, scheduled.size());

            scheduled.get(0).run();
            assertEquals("matrix-1-v2", cache.get(MATRIX_CACHE_KEY).get(),
                "第一次刷新应按注册快照重放并写回");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(2, scheduled.size());

            scheduled.get(1).run();
            assertEquals("matrix-1-v3", cache.get(MATRIX_CACHE_KEY).get(),
                "连续刷新应使用独立快照副本并可重复回源");
            assertEquals(1, aspect.getRefreshTaskCount());
            assertEquals(3, scheduled.size());
            assertEquals(3, service.received().size(), "初始调用加两次刷新共执行三次");
            assertTrue(service.receivedDistinctInstances(), "每次重放应收到独立参数快照副本");
            Object degraded = service.received().get(1)[0];
            assertInstanceOf(Object[].class, degraded, "循环元素应降级为携带标记的兼容占位数组");
            assertEquals(1, ((Object[]) degraded).length, "兼容占位数组应仅携带一个降级标记");

            cache.evict(MATRIX_CACHE_KEY);
            assertEquals("matrix-1-v4", service.loadMatrix(cyclic));
            assertEquals(1, aspect.getRefreshTaskCount(),
                "同一自引用 Object[][] 参数不应重复注册任务");
            assertEquals(3, scheduled.size(), "已有任务不应重复调度");
        }
    }

    @Test
    @DisplayName("超深嵌套多维数组实参快照降级后任务可注册并刷新")
    void testDeepNestedTypedArraySnapshotDegrades() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        List<Runnable> scheduled = new ArrayList<>();
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return new RecordingFuture();
            });
        try (
            AnnotationConfigApplicationContext context = newContext(SelfReferencingArgsConfig.class,
                scheduler)) {
            MatrixArgsService service = context.getBean(MatrixArgsService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            MultiLevelCacheManager cacheManager = context.getBean(MultiLevelCacheManager.class);
            Object[][] deep = new Object[1][];
            Object[][] current = deep;
            for (int i = 0; i < 40; i++) {
                Object[][] child = new Object[1][];
                current[0] = child;
                current = child;
            }
            assertEquals("matrix-1-v1", service.loadMatrix(deep));
            assertEquals(1, aspect.getRefreshTaskCount(), "超深 Object[][] 参数应能注册刷新任务");
            Cache cache = cacheManager.getCache(CACHE_NAME);
            assertNotNull(cache);
            scheduled.get(0).run();
            assertEquals("matrix-1-v2", cache.get(MATRIX_CACHE_KEY).get(),
                "超深多维数组参数任务应可正常刷新");
            assertEquals(1, aspect.getRefreshTaskCount());
        }
    }

    @Test
    @DisplayName("刷新线程内嵌套调用不注册任务，刷新成功后线程状态恢复")
    void testNestedRefreshSuppressedAndFlagRestoredAfterSuccess() {
        ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        Mockito.when(scheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
            Mockito.any(TimeUnit.class))).thenAnswer(invocation -> new RecordingFuture());
        try (AnnotationConfigApplicationContext context = newContext(NestedRefreshConfig.class,
            scheduler)) {
            NestedRefreshService outer = context.getBean(NestedRefreshService.class);
            InnerRefreshService inner = context.getBean(InnerRefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            assertEquals("outer-v1", outer.load());
            assertEquals(1, aspect.getRefreshTaskCount());
            ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
            Mockito.verify(scheduler, Mockito.times(1)).schedule(captor.capture(),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
            captor.getValue().run();
            assertEquals(1, aspect.getRefreshTaskCount(), "刷新线程内嵌套调用不应注册新任务");
            assertEquals("outer-v2", outer.load());
            assertEquals("after-v2", inner.loadInner("after"));
            assertEquals(2, aspect.getRefreshTaskCount(), "刷新结束应恢复线程状态");
        }
    }

    @Test
    @DisplayName("实参快照异常时不影响业务方法执行且不注册刷新任务")
    void testSnapshotFailureDoesNotBlockInvocation() throws Throwable {
        CacheManager cacheManager = Mockito.mock(CacheManager.class);
        MultiCacheRefreshAspect aspect = new MultiCacheRefreshAspect(cacheManager);
        ProceedingJoinPoint joinPoint = Mockito.mock(ProceedingJoinPoint.class);
        MethodSignature signature = Mockito.mock(MethodSignature.class);
        MultiCacheRefresh refresh = RefreshService.class.getMethod("load")
            .getAnnotation(MultiCacheRefresh.class);
        assertNotNull(refresh);
        Mockito.when(joinPoint.getArgs()).thenThrow(new IllegalStateException("snapshot failure"));
        Mockito.when(joinPoint.proceed()).thenReturn("ok");
        Mockito.when(joinPoint.getSignature()).thenReturn(signature);
        Mockito.when(signature.toShortString()).thenReturn("refresh#load");
        try {
            assertEquals("ok", aspect.around(joinPoint, refresh));
            assertEquals(0, aspect.getRefreshTaskCount());
        } finally {
            aspect.destroy();
        }
    }

    @Test
    @DisplayName("目标对象为空时跳过刷新任务注册并正常返回方法结果")
    void testNullTargetSkipsRegistration() throws Throwable {
        CacheManager cacheManager = Mockito.mock(CacheManager.class);
        MultiCacheRefreshAspect aspect = new MultiCacheRefreshAspect(cacheManager);
        ProceedingJoinPoint joinPoint = Mockito.mock(ProceedingJoinPoint.class);
        MethodSignature signature = Mockito.mock(MethodSignature.class);
        MultiCacheRefresh refresh = RefreshService.class.getMethod("load")
            .getAnnotation(MultiCacheRefresh.class);
        assertNotNull(refresh);
        Mockito.when(joinPoint.getArgs()).thenReturn(new Object[0]);
        Mockito.when(joinPoint.proceed()).thenReturn("ok");
        Mockito.when(joinPoint.getTarget()).thenReturn(null);
        Mockito.when(joinPoint.getSignature()).thenReturn(signature);
        Mockito.when(signature.toShortString()).thenReturn("refresh#load");
        try {
            assertEquals("ok", aspect.around(joinPoint, refresh));
            assertEquals(0, aspect.getRefreshTaskCount());
        } finally {
            aspect.destroy();
        }
    }

    private static AnnotationConfigApplicationContext newContext(Class<?> configClass,
        ScheduledExecutorService scheduler) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().registerSingleton("mockScheduler", scheduler);
        context.register(configClass);
        context.refresh();
        return context;
    }

    /**
     * 等待固定参数方法的刷新任务生效（缓存值被后台刷新改写）
     *
     * <p>
     * 后台刷新周期为 100ms，轮询交给 Awaitility 调度，失败时直接抛 ConditionTimeoutException，
     * 无需手写 sleep 循环。
     * </p>
     *
     * @param service 被刷新的服务
     * @param cached  注册任务时的缓存值
     */
    private static void awaitRefreshed(RefreshService service, String cached) {
        Awaitility.await()
            .atMost(Duration.ofSeconds(5))
            .pollInterval(Duration.ofMillis(50))
            .until(() -> !cached.equals(service.load()));
    }

    private static MultiLevelCacheManager newCacheManager() {
        MultiLevelCacheManager manager = new MultiLevelCacheManager(new FakeRedisCacheWriter(),
            RedisCacheConfiguration.defaultCacheConfig().entryTtl(Duration.ofHours(1)),
            new MultiLevelCacheProperties(), null, List.of(CACHE_NAME));
        manager.afterPropertiesSet();
        return manager;
    }

    @Test
    @DisplayName("淘汰竞态：自续期新 future 提交后才被取消时，新 future 立即取消（不复活调度）")
    void testSelfRenewalRaceCancelsFreshFuture() {
        List<RecordingFuture> futures = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        ScheduledExecutorService mockScheduler = Mockito.mock(ScheduledExecutorService.class);
        try (
            AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("mockScheduler", mockScheduler);
            context.register(RaceConfig.class);
            context.refresh();
            RefreshService service = context.getBean(RefreshService.class);
            MultiCacheRefreshAspect aspect = context.getBean(MultiCacheRefreshAspect.class);
            // mock 不执行任务，只记录每次提交的 future；第 3 次提交（k1 的自续期）的回答内
            // 注册 k3 → 按方法上限淘汰 k1，复现「cancelTask 读到旧 future、新 future 随后提交」的窗口
            Mockito.when(mockScheduler.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
                Mockito.any(TimeUnit.class))).thenAnswer(invocation -> {
                    RecordingFuture future = new RecordingFuture();
                    futures.add(future);
                    if (calls.incrementAndGet() == 3) {
                        service.loadByKey("k3");
                    }
                    return future;
                });
            service.loadByKey("k1");
            service.loadByKey("k2");
            assertEquals(2, aspect.getRefreshTaskCount());
            ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
            Mockito.verify(mockScheduler, Mockito.times(2)).schedule(captor.capture(),
                Mockito.anyLong(), Mockito.any(TimeUnit.class));
            // 手动执行 k1 的自续期 runnable：schedule 提交新 future 后，k1 才被淘汰取消
            captor.getAllValues().get(0).run();
            assertEquals(4, calls.get(), "自续期在 mock 内触发第 3 次提交，k3 注册触发第 4 次");
            assertTrue(futures.get(0).isCancelled(), "被淘汰任务 k1 的旧 future 应已取消");
            assertTrue(futures.get(2).isCancelled(), "竞态窗口内 k1 的新 future 必须由复查取消");
            assertFalse(futures.get(3).isCancelled(), "新任务 k3 的 future 不应被误取消");
            assertEquals(2, aspect.getRefreshTaskCount(), "k1 淘汰、k3 注册，总数维持在上限");
        }
    }

    /**
     * 只记取消状态的 ScheduledFuture 桩（mock 调度器不真正执行任务）
     */
    static class RecordingFuture implements ScheduledFuture<Object> {

        private volatile boolean cancelled;

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            cancelled = true;
            return true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object get() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object get(long timeout, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getDelay(TimeUnit unit) {
            return 0;
        }

        @Override
        public int compareTo(Delayed o) {
            return 0;
        }
    }

    /**
     * 嵌套刷新测试配置：注入 mock 调度器，按方法与全局上限均为 4
     */
    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class NestedRefreshConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager,
            ScheduledExecutorService scheduler) {
            return new MultiCacheRefreshAspect(cacheManager, scheduler, 4, 4);
        }

        @Bean
        InnerRefreshService innerRefreshService() {
            return new InnerRefreshService();
        }

        @Bean
        NestedRefreshService nestedRefreshService(InnerRefreshService innerRefreshService) {
            return new NestedRefreshService(innerRefreshService);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class MutatingArgsConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        KeyGenerator arrayDigestKeyGenerator() {
            return (target, method, params) -> String.join(",", (String[]) params[0]);
        }

        @Bean
        KeyGenerator varargsDigestKeyGenerator() {
            return (target, method, params) -> {
                String[] values = new String[params.length];
                for (int i = 0; i < params.length; i++) {
                    values[i] = String.valueOf(params[i]);
                }
                return String.join(":", values);
            };
        }

        @Bean
        MutationObservation mutationObservation() {
            return new MutationObservation();
        }

        @Bean
        MutatingArgsService mutatingArgsService(MutationObservation observation) {
            return new MutatingArgsService(observation);
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager,
            ScheduledExecutorService scheduler) {
            return new MultiCacheRefreshAspect(cacheManager, scheduler, 2, 2);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class SelfReferencingArgsConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        KeyGenerator selfReferencingKeyGenerator() {
            return (target, method, params) -> SELF_CACHE_KEY;
        }

        @Bean
        KeyGenerator matrixKeyGenerator() {
            return (target, method, params) -> MATRIX_CACHE_KEY;
        }

        @Bean
        SelfReferencingArgsService selfReferencingArgsService() {
            return new SelfReferencingArgsService();
        }

        @Bean
        MatrixArgsService matrixArgsService() {
            return new MatrixArgsService();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager,
            ScheduledExecutorService scheduler) {
            return new MultiCacheRefreshAspect(cacheManager, scheduler, 2, 2);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class RaceConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        RefreshService refreshService() {
            return new RefreshService();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager,
            ScheduledExecutorService scheduler) {
            return new MultiCacheRefreshAspect(cacheManager, scheduler, 2, 2);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy
    static class TestConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager);
        }

        @Bean
        RefreshService refreshService() {
            return new RefreshService();
        }
    }

    /**
     * 按方法上限 2、全局上限 4 的切面配置
     */
    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy
    static class PerMethodCappedConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager, 4, 2);
        }

        @Bean
        RefreshService refreshService() {
            return new RefreshService();
        }
    }

    /**
     * 全局上限 2、按方法上限 2 的切面配置
     */
    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy
    static class GlobalCappedConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager, 2, 2);
        }

        @Bean
        RefreshService refreshService() {
            return new RefreshService();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class NoCachingConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager);
        }

        @Bean
        NoNameService noNameService() {
            return new NoNameService();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class InterfaceCacheConfigCglibConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager);
        }

        @Bean
        PrefixKeyGenerator customKeyGenerator() {
            return new PrefixKeyGenerator();
        }

        @Bean
        CacheConfigApi cacheConfigApi() {
            return new CacheConfigApiImpl();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching(proxyTargetClass = false)
    @EnableAspectJAutoProxy(proxyTargetClass = false)
    static class InterfaceCacheJdkProxyConfig {

        @Bean
        MultiLevelCacheManager cacheManager() {
            return newCacheManager();
        }

        @Bean
        MultiCacheRefreshAspect multiCacheRefreshAspect(CacheManager cacheManager) {
            return new MultiCacheRefreshAspect(cacheManager);
        }

        @Bean
        CacheApi cacheApi() {
            return new CacheApiImpl();
        }
    }

    @CacheConfig(cacheNames = CACHE_NAME, keyGenerator = "customKeyGenerator")
    public interface CacheConfigApi {

        String loadByKey(String key);
    }

    public static class CacheConfigApiImpl implements CacheConfigApi {

        private final AtomicInteger counter = new AtomicInteger();

        @Override
        @Cacheable
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS, retryAfterFailure = 50)
        public String loadByKey(String key) {
            return key + "-v" + counter.incrementAndGet();
        }
    }

    @CacheConfig(cacheNames = CACHE_NAME)
    public interface CacheApi {

        @Cacheable
        String load();
    }

    public static class CacheApiImpl implements CacheApi {

        private final AtomicInteger counter = new AtomicInteger();

        @Override
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS, retryAfterFailure = 50)
        public String load() {
            return "v" + counter.incrementAndGet();
        }
    }

    public static class PrefixKeyGenerator implements KeyGenerator {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public Object generate(Object target, Method method, Object... params) {
            calls.incrementAndGet();
            return "custom:" + params[0];
        }
    }

    static class NoNameService {

        private final AtomicInteger counter = new AtomicInteger();

        @Cacheable(cacheNames = {})
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS)
        public String loadWithoutCacheNames() {
            return "v" + counter.incrementAndGet();
        }

        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS)
        public String loadWithoutCacheable() {
            return "x";
        }
    }

    static class NestedRefreshService {

        private final InnerRefreshService innerRefreshService;
        private final AtomicInteger counter = new AtomicInteger();

        NestedRefreshService(InnerRefreshService innerRefreshService) {
            this.innerRefreshService = innerRefreshService;
        }

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String load() {
            int current = counter.incrementAndGet();
            if (current > 1) {
                innerRefreshService.loadInner("i");
            }
            return "outer-v" + current;
        }
    }

    static class InnerRefreshService {

        private final AtomicInteger counter = new AtomicInteger();

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadInner(String key) {
            return key + "-v" + counter.incrementAndGet();
        }
    }

    static class MutationObservation {

        private final List<String> receivedValues = new ArrayList<>();
        private final List<Object> receivedInstances = new ArrayList<>();

        void capture(String[] values) {
            receivedValues.add(String.join(",", values));
            receivedInstances.add(values);
        }

        List<String> receivedValues() {
            return new ArrayList<>(receivedValues);
        }

        boolean receivedDistinctInstances() {
            IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
            for (Object instance : receivedInstances) {
                if (seen.put(instance, Boolean.TRUE) != null) {
                    return false;
                }
            }
            return true;
        }
    }

    static class MutatingArgsService {

        private final AtomicInteger counter = new AtomicInteger();
        private final MutationObservation observation;

        MutatingArgsService(MutationObservation observation) {
            this.observation = observation;
        }

        @Cacheable(cacheNames = CACHE_NAME, keyGenerator = "arrayDigestKeyGenerator")
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String load(String[] values) {
            observation.capture(values);
            String result = String.join(",", values) + "-v" + counter.incrementAndGet();
            values[0] = "mutated";
            return result;
        }

        @Cacheable(cacheNames = CACHE_NAME, keyGenerator = "varargsDigestKeyGenerator")
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadVarargs(String prefix, String... tags) {
            observation.capture(tags);
            String result = prefix + ":" + String.join(",", tags) + "-v"
                + counter.incrementAndGet();
            tags[0] = "mutated";
            return result;
        }
    }

    static class SelfReferencingArgsService {

        private final AtomicInteger counter = new AtomicInteger();

        @Cacheable(cacheNames = CACHE_NAME, keyGenerator = "selfReferencingKeyGenerator")
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String load(Object[] values) {
            return "self-v" + counter.incrementAndGet();
        }
    }

    static class MatrixArgsService {

        private final AtomicInteger counter = new AtomicInteger();
        private final List<Object[][]> received = new ArrayList<>();

        @Cacheable(cacheNames = CACHE_NAME, keyGenerator = "matrixKeyGenerator")
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadMatrix(Object[][] values) {
            received.add(values);
            return "matrix-" + values.length + "-v" + counter.incrementAndGet();
        }

        List<Object[][]> received() {
            return new ArrayList<>(received);
        }

        boolean receivedDistinctInstances() {
            IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
            for (Object[][] values : received) {
                if (seen.put(values, Boolean.TRUE) != null) {
                    return false;
                }
            }
            return true;
        }
    }

    static class RefreshService {

        private final AtomicInteger counter = new AtomicInteger();
        private final AtomicInteger failingCounter = new AtomicInteger();

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS, retryAfterFailure = 50)
        public String load() {
            return "v" + counter.incrementAndGet();
        }

        /**
         * 动态参数方法：每个参数组合注册一个刷新任务（周期很长，避免与上位测试的 100ms 刷新互相干扰）
         *
         * @param key 缓存键
         * @return 由调用序号生成的缓存值
         */
        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadByKey(String key) {
            return key + "-v" + counter.incrementAndGet();
        }

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS, retryAfterFailure = 50)
        public String loadByCollisionKey(String key) {
            return key + "-v" + counter.incrementAndGet();
        }

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadByArgs(String prefix, String... tags) {
            return prefix + ":" + String.join(",", tags) + "-v" + counter.incrementAndGet();
        }

        @Cacheable(cacheNames = CACHE_NAME, key = "#key")
        @MultiCacheRefresh(refresh = 1, timeUnit = TimeUnit.HOURS)
        public String loadWithSpelKey(String key) {
            return key + "-spel" + counter.incrementAndGet();
        }

        @Cacheable(cacheNames = CACHE_NAME)
        @MultiCacheRefresh(refresh = 100, timeUnit = TimeUnit.MILLISECONDS, retryAfterFailure = 50)
        public String loadFailingOnRefresh() {
            if (failingCounter.incrementAndGet() > 1) {
                throw new IllegalStateException("refresh failure");
            }
            return "failing-v1";
        }
    }
}
