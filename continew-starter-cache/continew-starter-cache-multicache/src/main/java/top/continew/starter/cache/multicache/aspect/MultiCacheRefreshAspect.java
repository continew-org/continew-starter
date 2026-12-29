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

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.cache.interceptor.SimpleKeyGenerator;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.ObjectUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;
import top.continew.starter.cache.multicache.annotation.MultiCacheRefresh;

import jakarta.annotation.PreDestroy;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 多级缓存定时刷新切面
 *
 * <p>
 * 拦截标注 {@link MultiCacheRefresh} 的方法：方法正常返回后，按注解周期在后台调度线程中刷新。
 * 刷新时先按 @Cacheable 声明的 cacheName 失效该键，再调用<b>Spring 代理对象</b>重放方法，
 * 让调用链经过 @Cacheable 的缓存拦截器完成回源并写回新值（等效于 JetCache 的 {@code @CacheRefresh}）。
 * 若不先失效，重放会被 @Cacheable 命中短路而无法真正刷新。
 * </p>
 * <p>
 * 同一方法 + 同一参数组合只注册一个刷新任务，任务键按实参值语义比较（实参数组在方法调用前
 * 递归拷贝快照，实参对象按 equals 比较）；可变实参对象在调用后继续修改会导致无法匹配原任务，
 * 应使用不可变实参。刷新重放使用注册时的参数快照副本，被刷新方法不得依赖修改入参数组或
 * 可变对象；自引用或嵌套过深的数组以占位标记降级快照，避免递归溢出。
 * 同一方法签名仅注册一个刷新任务（按首个调用目标重放），同一接口/类型存在多个 Bean 实例时
 * 需避免共享同一方法签名或自行区分调用。
 * 日志与任务标识只输出方法签名和参数摘要，不输出方法实参。
 * 任务按方法限流（每方法 {@code MAX_TASKS_PER_METHOD} 个、全局 {@code MAX_TASKS} 个），
 * 达到上限时淘汰最近最少使用的任务而不是丢弃新任务，
 * 因此某个动态参数方法刷屏不会让参数固定的正常方法静默失效。
 * 刷新执行期间设置线程标记，防止刷新调用再次进入本切面造成任务重复注册。
 * 支持在接口或实现类上声明 {@link Cacheable} / {@link CacheConfig}，按最具体方法与目标类解析；
 * {@link MultiCacheRefresh} 需声明在实现类方法上（Spring AOP 方法注解切点不匹配仅声明在接口上的注解）。
 * 仅支持 {@link Cacheable} 使用默认键生成器或显式 keyGenerator 的场景，SpEL key 不支持；无缓存名时不注册。
 * </p>
 *
 * @author KAI
 * @since 3.0.0
 */
@Aspect
public class MultiCacheRefreshAspect implements BeanFactoryAware {

    private static final Logger LOGGER = LoggerFactory.getLogger(MultiCacheRefreshAspect.class);

    /**
     * 刷新任务全局上限：任务按“方法 + 实参”注册，防止动态参数方法无界增长
     */
    private static final int MAX_TASKS = 1024;

    /**
     * 单个方法的刷新任务上限：动态参数方法只影响自己，不会挤占其他方法的名额
     */
    private static final int MAX_TASKS_PER_METHOD = 64;

    /**
     * 实参数组快照最大递归深度，超过后以占位标记降级，避免深层嵌套递归溢出
     */
    private static final int MAX_SNAPSHOT_DEPTH = 32;

    /**
     * 刷新执行标记：刷新线程重放方法时不再注册新任务
     */
    private static final ThreadLocal<Boolean> REFRESHING = new ThreadLocal<>();

    private final CacheManager cacheManager;
    private final ScheduledExecutorService scheduler;
    private final int maxTasks;
    private final int maxTasksPerMethod;

    /**
     * 已注册的刷新任务（方法签名 → (任务键 → 任务)），按方法分组便于按方法限流与淘汰
     */
    private final Map<String, Map<TaskKey, RefreshTask>> refreshTasks = new ConcurrentHashMap<>();

    /**
     * 已注册任务总数（与 {@link #refreshTasks} 同步维护，避免每次调用遍历统计）
     */
    private final AtomicInteger taskCount = new AtomicInteger();
    private volatile boolean destroyed;
    private BeanFactory beanFactory;

    /**
     * 使用缓存管理器创建刷新切面，采用默认任务上限与单线程刷新调度器
     *
     * @param cacheManager 缓存管理器
     */
    public MultiCacheRefreshAspect(CacheManager cacheManager) {
        this(cacheManager, Executors.newScheduledThreadPool(1, new RefreshThreadFactory()),
            MAX_TASKS, MAX_TASKS_PER_METHOD);
    }

    /**
     * 使用指定任务上限创建刷新切面（仅供测试缩小上限）
     *
     * @param cacheManager      缓存管理器
     * @param maxTasks          刷新任务全局上限
     * @param maxTasksPerMethod 单个方法的刷新任务上限
     */
    MultiCacheRefreshAspect(CacheManager cacheManager, int maxTasks, int maxTasksPerMethod) {
        this(cacheManager, Executors.newScheduledThreadPool(1, new RefreshThreadFactory()),
            maxTasks, maxTasksPerMethod);
    }

    /**
     * 可指定上限与调度器的构造器（仅供测试缩小上限或注入调度器，业务请使用
     * {@link #MultiCacheRefreshAspect(CacheManager)}）
     *
     * @param cacheManager      缓存管理器
     * @param scheduler         刷新调度器
     * @param maxTasks          刷新任务全局上限
     * @param maxTasksPerMethod 单个方法的刷新任务上限
     */
    MultiCacheRefreshAspect(CacheManager cacheManager, ScheduledExecutorService scheduler,
        int maxTasks, int maxTasksPerMethod) {
        this.cacheManager = cacheManager;
        this.scheduler = scheduler;
        this.maxTasks = maxTasks;
        this.maxTasksPerMethod = maxTasksPerMethod;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
    }

    /**
     * 拦截标注 {@link MultiCacheRefresh} 的方法：正常返回后注册刷新任务，刷新线程内不重复注册
     *
     * @param joinPoint         连接点
     * @param multiCacheRefresh 刷新注解配置
     * @return 目标方法执行结果
     * @throws Throwable 目标方法抛出的异常
     */
    @Around("@annotation(multiCacheRefresh)")
    public Object around(ProceedingJoinPoint joinPoint, MultiCacheRefresh multiCacheRefresh)
        throws Throwable {
        Object[] args = null;
        try {
            args = snapshotArgs(joinPoint.getArgs());
        } catch (RuntimeException e) {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("[ContiNew Starter] - Failed to snapshot cache refresh arguments, "
                    + "refresh task is not registered: {}, cause: {}",
                    joinPoint.getSignature().toShortString(), e.getMessage());
            }
        }
        Object result = joinPoint.proceed();
        if (args != null && !Boolean.TRUE.equals(REFRESHING.get()) && !destroyed) {
            try {
                registerRefreshTask(joinPoint, multiCacheRefresh, args);
            } catch (RuntimeException e) {
                if (LOGGER.isWarnEnabled()) {
                    LOGGER.warn("[ContiNew Starter] - Failed to register cache refresh task: {}, "
                        + "cause: {}", joinPoint.getSignature().toShortString(), e.getMessage());
                }
            }
        }
        return result;
    }

    /**
     * 解析缓存配置并为标注方法注册刷新任务
     *
     * @param joinPoint  连接点
     * @param annotation 刷新注解配置
     * @param args       实参快照
     */
    private void registerRefreshTask(ProceedingJoinPoint joinPoint, MultiCacheRefresh annotation,
        Object[] args) {
        if (destroyed) {
            return;
        }
        Object target = joinPoint.getTarget();
        if (target == null) {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("[ContiNew Starter] - Cannot resolve target for cache refresh: {}",
                    joinPoint.getSignature().toShortString());
            }
            return;
        }
        Method signatureMethod = ((MethodSignature) joinPoint.getSignature()).getMethod();
        Class<?> targetClass = AopUtils.getTargetClass(target);
        Method method = AopUtils.getMostSpecificMethod(signatureMethod, targetClass);
        Cacheable cacheable = resolveCacheable(method, targetClass);
        if (cacheable == null && method != signatureMethod) {
            cacheable = resolveCacheable(signatureMethod, targetClass);
        }
        if (!isSupportedCacheable(cacheable, method)) {
            return;
        }
        long period = annotation.timeUnit().toMillis(annotation.refresh());
        if (period <= 0) {
            LOGGER.warn("[ContiNew Starter] - Cache refresh period must be positive, refresh task "
                + "is not registered: {}", method);
            return;
        }
        CacheConfig cacheConfig = resolveCacheConfig(targetClass);
        String[] cacheNames = resolveCacheNames(cacheable, cacheConfig);
        if (cacheNames.length == 0) {
            LOGGER.warn("[ContiNew Starter] - @Cacheable has no cache names, refresh task is "
                + "not registered: {}", method);
            return;
        }
        String methodKey = joinPoint.getSignature().toLongString();
        Object[] keyArgs = extractKeyArgs(method, args);
        TaskKey taskKey = new TaskKey(methodKey, keyArgs);
        if (isExistingTask(methodKey, taskKey)) {
            return;
        }
        String keyGeneratorName = resolveKeyGeneratorName(cacheable, cacheConfig);
        Object cacheKey = resolveKeyGenerator(keyGeneratorName).generate(target, method, keyArgs);
        Object proxy = joinPoint.getThis();
        // 代理对象上按方法签名查找目标方法，反射调用会经过完整代理链（含 @Cacheable 拦截器），
        // 确保刷新时真正回源；CGLIB 代理与 JDK 动态代理均可按签名定位到方法。
        Method proxyMethod = ReflectionUtils.findMethod(proxy.getClass(), method.getName(),
            method.getParameterTypes());
        if (proxyMethod == null) {
            LOGGER.warn("[ContiNew Starter] - Cannot resolve proxy method for cache refresh: {}",
                method);
            return;
        }
        ReplayTarget replayTarget = new ReplayTarget(proxy, proxyMethod, args);
        RefreshTask task = new RefreshTask(methodKey, taskKey, replayTarget, cacheNames, cacheKey,
            period, Math.max(annotation.timeUnit().toMillis(annotation.retryAfterFailure()), 1L));
        registerTask(methodKey, taskKey, task);
        if (!task.cancelled && LOGGER.isDebugEnabled()) {
            LOGGER.debug("[ContiNew Starter] - Registered cache refresh task: {}, period: {}ms",
                joinPoint.getSignature().toShortString(), task.period);
        }
    }

    /**
     * 校验方法上的 {@code @Cacheable} 是否可用于刷新任务
     *
     * @param cacheable 缓存注解
     * @param method    目标方法
     * @return 是否为受支持的缓存配置
     */
    private static boolean isSupportedCacheable(Cacheable cacheable, Method method) {
        if (cacheable == null) {
            LOGGER.warn("[ContiNew Starter] - @MultiCacheRefresh requires @Cacheable on the same "
                + "method, refresh task is not registered: {}", method);
            return false;
        }
        if (StringUtils.hasText(cacheable.key())) {
            LOGGER.warn("[ContiNew Starter] - @MultiCacheRefresh does not support SpEL key on "
                + "@Cacheable, refresh task is not registered: {}", method);
            return false;
        }
        return true;
    }

    /**
     * 判断任务是否已注册，已存在时仅刷新最近访问时间
     *
     * @param methodKey 方法签名
     * @param taskKey   任务键
     * @return 任务是否已存在
     */
    private boolean isExistingTask(String methodKey, TaskKey taskKey) {
        Map<TaskKey, RefreshTask> existingTasks = refreshTasks.get(methodKey);
        if (existingTasks == null) {
            return false;
        }
        RefreshTask registered = existingTasks.get(taskKey);
        if (registered == null) {
            return false;
        }
        // 热路径：已有任务只更新时间戳，作为达到上限时的淘汰依据
        registered.lastAccessNanos = System.nanoTime();
        return true;
    }

    /**
     * 解析 {@code @Cacheable} 或 {@code @CacheConfig} 指定的键生成器名称
     *
     * @param cacheable   缓存注解
     * @param cacheConfig 类级缓存配置
     * @return 键生成器名称，未指定时为空字符串
     */
    private static String resolveKeyGeneratorName(Cacheable cacheable, CacheConfig cacheConfig) {
        if (StringUtils.hasText(cacheable.keyGenerator())) {
            return cacheable.keyGenerator();
        }
        if (cacheConfig != null) {
            return cacheConfig.keyGenerator();
        }
        return "";
    }

    /**
     * 在上限约束下登记刷新任务并启动调度，超过上限时淘汰最久未使用的任务
     *
     * @param methodKey 方法签名
     * @param taskKey   任务键
     * @param task      刷新任务
     */
    private void registerTask(String methodKey, TaskKey taskKey, RefreshTask task) {
        synchronized (this) {
            if (destroyed) {
                return;
            }
            // 任务组在确认注册成功后才创建，JDK 动态代理等提前返回的路径不留空分组
            Map<TaskKey, RefreshTask> methodTasks =
                refreshTasks.computeIfAbsent(methodKey, key -> new ConcurrentHashMap<>());
            if (methodTasks.get(taskKey) != null) {
                return;
            }
            if (methodTasks.size() >= maxTasksPerMethod) {
                evictLeastRecentlyUsed(methodTasks);
            }
            if (taskCount.get() >= maxTasks) {
                evictGlobalLeastRecentlyUsed();
            }
            methodTasks.put(taskKey, task);
            taskCount.incrementAndGet();
            schedule(task, task.period);
        }
    }

    /**
     * 解析 @Cacheable：优先最具体方法，其次目标类层级与接口上声明的方法注解
     *
     * @param method      目标类上的方法
     * @param targetClass 目标类
     * @return @Cacheable 注解，未找到时返回 null
     */
    private static Cacheable resolveCacheable(Method method, @NonNull Class<?> targetClass) {
        Cacheable cacheable = AnnotatedElementUtils.findMergedAnnotation(method, Cacheable.class);
        if (cacheable != null) {
            return cacheable;
        }
        for (Class<?> current = targetClass; current != null && current != Object.class; current =
            current.getSuperclass()) {
            cacheable = findCacheableOnType(current, method);
            if (cacheable != null) {
                return cacheable;
            }
        }
        for (Class<?> iface : ClassUtils.getAllInterfacesForClass(targetClass)) {
            cacheable = findCacheableOnType(iface, method);
            if (cacheable != null) {
                return cacheable;
            }
        }
        return null;
    }

    /**
     * 在指定类型上查找同名方法的 {@code @Cacheable} 注解
     *
     * @param type   目标类型
     * @param method 参考方法
     * @return 缓存注解，未找到时为 {@code null}
     */
    private static Cacheable findCacheableOnType(Class<?> type, Method method) {
        Method candidate = ReflectionUtils.findMethod(type, method.getName(),
            method.getParameterTypes());
        return candidate == null
            ? null
            : AnnotatedElementUtils.findMergedAnnotation(candidate, Cacheable.class);
    }

    /**
     * 解析 @CacheConfig：目标类优先，未声明时沿实现接口查找
     *
     * @param targetClass 目标类
     * @return @CacheConfig 注解，未找到时返回 null
     */
    private static CacheConfig resolveCacheConfig(@NonNull Class<?> targetClass) {
        for (Class<?> current = targetClass; current != null && current != Object.class; current =
            current.getSuperclass()) {
            CacheConfig cacheConfig = AnnotatedElementUtils.findMergedAnnotation(current,
                CacheConfig.class);
            if (cacheConfig != null) {
                return cacheConfig;
            }
        }
        for (Class<?> iface : ClassUtils.getAllInterfacesForClass(targetClass)) {
            CacheConfig cacheConfig = AnnotatedElementUtils.findMergedAnnotation(iface,
                CacheConfig.class);
            if (cacheConfig != null) {
                return cacheConfig;
            }
        }
        return null;
    }

    /**
     * 解析 {@code @Cacheable} 与 {@code @CacheConfig} 声明的缓存名称
     *
     * @param cacheable   缓存注解
     * @param cacheConfig 类级缓存配置
     * @return 缓存名称数组
     */
    private static String[] resolveCacheNames(Cacheable cacheable, CacheConfig cacheConfig) {
        String[] cacheNames = cacheable.cacheNames().length > 0
            ? cacheable.cacheNames()
            : cacheable.value();
        if (cacheNames.length == 0 && cacheConfig != null) {
            cacheNames = cacheConfig.cacheNames();
        }
        return cacheNames.clone();
    }

    /**
     * 与 Spring CacheOperationContext 一致地展开可变参数，使键生成器看到与 @Cacheable 相同的实参
     *
     * @param method 目标方法
     * @param args   实参快照
     * @return 展开可变参数后的实参
     */
    private static Object[] extractKeyArgs(Method method, Object[] args) {
        if (!method.isVarArgs() || args.length == 0) {
            return args;
        }
        Object lastArg = args[args.length - 1];
        Object[] varArgs = ObjectUtils.toObjectArray(lastArg);
        Object[] extracted = new Object[args.length - 1 + varArgs.length];
        System.arraycopy(args, 0, extracted, 0, args.length - 1);
        System.arraycopy(varArgs, 0, extracted, args.length - 1, varArgs.length);
        return extracted;
    }

    /**
     * 递归拷贝实参数组作为任务键与重放参数快照，循环引用或超深嵌套降级为占位标记
     *
     * @param args 原始实参
     * @return 快照副本
     */
    private static Object[] snapshotArgs(Object[] args) {
        if (args == null) {
            return new Object[0];
        }
        Object[] snapshot = new Object[args.length];
        IdentityHashMap<Object, Boolean> visiting = new IdentityHashMap<>();
        for (int i = 0; i < args.length; i++) {
            snapshot[i] = snapshotValue(args[i], visiting, 0);
        }
        return snapshot;
    }

    /**
     * 递归复制数组参数，生成与后续修改隔离的参数快照
     *
     * @param value    参数值
     * @param visiting 当前递归路径上的数组对象
     * @param depth    当前递归深度
     * @return 参数快照
     */
    private static Object snapshotValue(Object value, IdentityHashMap<Object, Boolean> visiting,
        int depth) {
        if (value == null || !value.getClass().isArray()) {
            return value;
        }
        if (depth >= MAX_SNAPSHOT_DEPTH || visiting.put(value, Boolean.TRUE) != null) {
            return new SnapshotMarker(value);
        }
        try {
            int length = Array.getLength(value);
            Object copy = Array.newInstance(value.getClass().getComponentType(), length);
            if (value instanceof Object[]) {
                Class<?> componentType = copy.getClass().getComponentType();
                for (int i = 0; i < length; i++) {
                    Object element = snapshotValue(Array.get(value, i), visiting, depth + 1);
                    Array.set(copy, i, toComponentValue(element, componentType));
                }
            } else {
                System.arraycopy(value, 0, copy, 0, length);
            }
            return copy;
        } finally {
            visiting.remove(value);
        }
    }

    /**
     * 将数组元素快照转换为元素类型可容纳的值，避免向类型化数组写入占位标记时类型不匹配
     *
     * @param element       元素快照
     * @param componentType 数组元素类型
     * @return 可写入该元素类型的值
     */
    private static Object toComponentValue(Object element, Class<?> componentType) {
        if (!(element instanceof SnapshotMarker marker) || componentType.isInstance(marker)) {
            return element;
        }
        return markerPlaceholder(marker, componentType);
    }

    /**
     * 构造与元素类型兼容且携带占位标记的嵌套占位数组；元素类型无法承载标记时返回 null
     *
     * @param marker        占位标记
     * @param componentType 目标元素类型
     * @return 类型兼容的占位值，无法承载标记时返回 null
     */
    private static Object markerPlaceholder(SnapshotMarker marker, Class<?> componentType) {
        if (componentType.isInstance(marker)) {
            return marker;
        }
        Class<?> nestedComponent = componentType.getComponentType();
        if (nestedComponent == null || nestedComponent.isPrimitive()) {
            return null;
        }
        Object nested = markerPlaceholder(marker, nestedComponent);
        if (nested == null) {
            return null;
        }
        Object placeholder = Array.newInstance(nestedComponent, 1);
        Array.set(placeholder, 0, nested);
        return placeholder;
    }

    /**
     * 淘汰同一方法内最近最少使用的任务（达到按方法上限时调用），保证该方法的新任务仍能注册
     *
     * @param methodTasks 该方法的任务表
     */
    private void evictLeastRecentlyUsed(Map<TaskKey, RefreshTask> methodTasks) {
        RefreshTask victim = null;
        for (RefreshTask task : methodTasks.values()) {
            if (victim == null || task.lastAccessNanos < victim.lastAccessNanos) {
                victim = task;
            }
        }
        if (victim == null || !detachTask(victim)) {
            return;
        }
        LOGGER.warn("[ContiNew Starter] - Cache refresh task limit per method ({}) reached, "
            + "evicted least recently used task: {}, period: {}ms", maxTasksPerMethod,
            victim.taskKey, victim.period);
    }

    /**
     * 淘汰全局最近最少使用的任务（达到全局上限时调用），保证新任务仍能注册
     */
    private void evictGlobalLeastRecentlyUsed() {
        RefreshTask victim = null;
        for (Map<TaskKey, RefreshTask> methodTasks : refreshTasks.values()) {
            for (RefreshTask task : methodTasks.values()) {
                if (victim == null || task.lastAccessNanos < victim.lastAccessNanos) {
                    victim = task;
                }
            }
        }
        if (victim == null || !detachTask(victim)) {
            return;
        }
        LOGGER.warn("[ContiNew Starter] - Cache refresh task limit ({}) reached, evicted least "
            + "recently used task: {}, method: {}", maxTasks, victim.taskKey, victim.methodKey);
    }

    /**
     * 移除任务记录并取消后续调度（重复调用只取消一次并只扣减一次计数）
     *
     * @param task 待移除的任务
     * @return 是否从任务表成功移除
     */
    private boolean detachTask(RefreshTask task) {
        Map<TaskKey, RefreshTask> methodTasks = refreshTasks.get(task.methodKey);
        boolean removed = methodTasks != null && methodTasks.remove(task.taskKey, task);
        if (removed) {
            taskCount.decrementAndGet();
        }
        cancelTask(task);
        return removed;
    }

    /**
     * 注销任务：标记取消并撤销后续调度
     *
     * @param task 待注销的任务
     */
    private void cancelTask(RefreshTask task) {
        task.cancelled = true;
        ScheduledFuture<?> future = task.currentFuture.get();
        if (future != null) {
            future.cancel(false);
        }
    }

    /**
     * 与 @Cacheable 一致地解析键生成器：显式指定的按 Bean 名查找；未指定时优先复用容器中
     * 唯一的 KeyGenerator Bean（含 CachingConfigurer 提供的），否则回退 SimpleKeyGenerator
     *
     * @param generatorBeanName @Cacheable 显式指定的键生成器 Bean 名（可为空）
     * @return 键生成器
     */
    private KeyGenerator resolveKeyGenerator(String generatorBeanName) {
        if (StringUtils.hasText(generatorBeanName) && beanFactory != null) {
            return beanFactory.getBean(generatorBeanName, KeyGenerator.class);
        }
        if (beanFactory instanceof ListableBeanFactory listableBeanFactory) {
            Map<String, KeyGenerator> generators =
                listableBeanFactory.getBeansOfType(KeyGenerator.class);
            if (generators.size() == 1) {
                return generators.values().iterator().next();
            }
            KeyGenerator generator = generators.get("keyGenerator");
            if (generator != null) {
                return generator;
            }
        }
        return new SimpleKeyGenerator();
    }

    /**
     * 单次调度、自续期：刷新成功按刷新周期续期，失败按重试间隔续期
     *
     * @param task        刷新任务
     * @param delayMillis 距下次执行的延迟（毫秒）
     */
    private void schedule(RefreshTask task, long delayMillis) {
        if (destroyed || task.cancelled) {
            return;
        }
        ScheduledFuture<?> future;
        try {
            future = scheduler.schedule(() -> {
                boolean success = executeRefresh(task);
                schedule(task, success ? task.period : task.retryDelay);
            }, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            LOGGER.warn("[ContiNew Starter] - Cache refresh scheduler rejected task, "
                + "refresh stopped: {}", task.taskKey);
            detachTask(task);
            return;
        }
        task.currentFuture.set(future);
        // 复查取消：cancelTask 或 destroy 可能恰在上面的检查后、本行赋值前执行，
        // 彼时它读到旧的（或空的）currentFuture，新提交的 future 由这里兜住取消
        if (destroyed || task.cancelled) {
            future.cancel(false);
        }
    }

    /**
     * 刷新：先逐个 cacheName 失效该键，再经代理重放方法，@Cacheable 未命中后回源并写回新值
     *
     * @param task 刷新任务
     * @return 刷新是否成功（失败后按重试间隔续期）
     */
    private boolean executeRefresh(RefreshTask task) {
        if (destroyed || task.cancelled) {
            return true;
        }
        Boolean previous = REFRESHING.get();
        REFRESHING.set(Boolean.TRUE);
        try {
            for (String cacheName : task.cacheNames) {
                Cache cache = cacheManager.getCache(cacheName);
                if (cache != null) {
                    cache.evict(task.cacheKey);
                }
            }
            ReflectionUtils.makeAccessible(task.replayTarget.method);
            Object[] replayArgs = snapshotArgs(task.replayTarget.args);
            task.replayTarget.method.invoke(task.replayTarget.proxy, replayArgs);
            return true;
        } catch (Exception e) {
            Throwable cause = e instanceof InvocationTargetException ite && ite.getCause() != null
                ? ite.getCause()
                : e;
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn(
                    "[ContiNew Starter] - Cache refresh task failed, will retry after {}ms. "
                        + "Method: {}, cause: {}",
                    task.retryDelay, task.methodKey,
                    cause.getMessage());
            }
            return false;
        } finally {
            if (previous == null) {
                REFRESHING.remove();
            } else {
                REFRESHING.set(previous);
            }
        }
    }

    /**
     * 停止全部刷新任务并关闭调度线程
     */
    @PreDestroy
    public synchronized void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        refreshTasks.values().forEach(methodTasks -> methodTasks.values().forEach(task -> {
            task.cancelled = true;
            ScheduledFuture<?> future = task.currentFuture.get();
            if (future != null) {
                future.cancel(false);
            }
        }));
        refreshTasks.clear();
        taskCount.set(0);
        scheduler.shutdownNow();
    }

    /**
     * 当前已注册的刷新任务数（监控/测试用）
     *
     * @return 已注册的刷新任务数
     */
    public int getRefreshTaskCount() {
        return taskCount.get();
    }

    /**
     * 值语义任务键（按方法签名与参数深度等值区分，避免 32 位哈希碰撞）
     */
    private static final class TaskKey {

        private final String methodKey;
        private final Object[] args;
        private final int hash;

        /**
         * 使用方法签名与参数快照创建任务键
         *
         * @param methodKey 方法签名
         * @param args      参数快照
         */
        private TaskKey(String methodKey, Object[] args) {
            this.methodKey = methodKey;
            this.args = snapshotArgs(args);
            this.hash = 31 * Objects.hashCode(methodKey) + Arrays.deepHashCode(this.args);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TaskKey other)) {
                return false;
            }
            return Objects.equals(methodKey, other.methodKey) && Arrays.deepEquals(args,
                other.args);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public String toString() {
            // 仅输出散列，避免把方法实参（可能含密码、大对象）写入日志
            return methodKey + "#" + Integer.toHexString(hash);
        }
    }

    /**
     * 重放三件套：刷新时经代理重放方法所需的代理、方法与参数快照
     */
    private static final class ReplayTarget {

        final Object proxy;
        final Method method;
        final Object[] args;

        /**
         * 代理、方法与实参在注册时一次性确定，刷新线程只读
         *
         * @param proxy  Spring 代理对象
         * @param method 代理对象上的目标方法
         * @param args   注册时的实参快照
         */
        ReplayTarget(Object proxy, Method method, Object[] args) {
            this.proxy = proxy;
            this.method = method;
            this.args = snapshotArgs(args);
        }
    }

    /**
     * 循环引用或嵌套过深的数组元素占位，使快照与任务键比较可终止
     */
    private static final class SnapshotMarker {

        private final Class<?> type;
        private final int identityHash;

        /**
         * 使用源对象类型与身份哈希创建快照占位
         *
         * @param source 源对象
         */
        SnapshotMarker(Object source) {
            this.type = source.getClass();
            this.identityHash = System.identityHashCode(source);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof SnapshotMarker other && type == other.type
                && identityHash == other.identityHash;
        }

        @Override
        public int hashCode() {
            return 31 * type.hashCode() + identityHash;
        }

        @Override
        public String toString() {
            return "SnapshotMarker";
        }
    }

    /**
     * 刷新任务（持有重放所需的代理、方法与参数快照）
     */
    private static final class RefreshTask {

        final String methodKey;
        final TaskKey taskKey;
        final ReplayTarget replayTarget;
        final String[] cacheNames;
        final Object cacheKey;
        final long period;
        final long retryDelay;
        final AtomicReference<ScheduledFuture<?>> currentFuture = new AtomicReference<>();
        volatile boolean cancelled;

        /**
         * 最近一次注册/命中时间（纳秒），达到上限时据此淘汰
         */
        volatile long lastAccessNanos;

        /**
         * 使用刷新任务配置创建任务实例
         *
         * @param methodKey    方法签名
         * @param taskKey      任务键
         * @param replayTarget 重放目标
         * @param cacheNames   缓存名称
         * @param cacheKey     缓存键
         * @param period       刷新周期（毫秒）
         * @param retryDelay   失败重试间隔（毫秒）
         */
        RefreshTask(String methodKey,
            TaskKey taskKey,
            ReplayTarget replayTarget,
            String[] cacheNames,
            Object cacheKey,
            long period,
            long retryDelay) {
            this.methodKey = methodKey;
            this.taskKey = taskKey;
            this.replayTarget = replayTarget;
            this.cacheNames = cacheNames;
            this.cacheKey = cacheKey;
            this.period = period;
            this.retryDelay = retryDelay;
            this.lastAccessNanos = System.nanoTime();
        }
    }

    /**
     * 刷新调度线程工厂（守护线程，命名规范）
     */
    private static class RefreshThreadFactory implements ThreadFactory {

        private final AtomicInteger index = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable,
                "continew-cache-refresh-" + index.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        }
    }
}
