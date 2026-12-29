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

package top.continew.starter.data.datapermission;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 数据权限切面
 *
 * @author Charles7c
 * @since 1.1.0
 */
@Aspect
public class DataPermissionAspect {

    // 栈式 ThreadLocal 维护嵌套调用的注解上下文，栈空时立即清理避免线程复用泄漏
    private static final ThreadLocal<Deque<DataPermission>> THREAD_LOCAL = new ThreadLocal<>();

    /**
     * 数据权限注解切点
     *
     * @param dataPermission 数据权限注解
     */
    @Pointcut("@annotation(dataPermission)")
    public void dataPermissionPointcut(DataPermission dataPermission) {
    }

    /**
     * 环绕维护嵌套数据权限注解上下文栈
     *
     * @param joinPoint      连接点
     * @param dataPermission 数据权限注解
     * @return 目标方法返回值
     * @throws Throwable 目标方法抛出的异常
     * @since 3.1.0
     */
    @Around("dataPermissionPointcut(dataPermission)")
    public Object aroundMethod(ProceedingJoinPoint joinPoint, DataPermission dataPermission)
        throws Throwable {
        push(dataPermission);
        try {
            return joinPoint.proceed();
        } finally {
            pop();
        }
    }

    /**
     * 保留的兼容入口：注解上下文由 {@link #aroundMethod} 统一维护，本方法不带 advice 注解，
     * 切面织入不会重复压栈；保留至 4.0.0 移除。
     *
     * @param dataPermission 数据权限注解
     * @since 3.1.0
     * @deprecated 直接调用 {@link #aroundMethod} 或由切面自动织入维护上下文
     */
    @Deprecated(since = "3.1.0")
    @SuppressWarnings("java:S1133")
    public void beforeMethod(DataPermission dataPermission) {
        push(dataPermission);
    }

    /**
     * 保留的兼容入口：注解上下文由 {@link #aroundMethod} 统一维护，本方法不带 advice 注解，
     * 切面织入不会重复清理；保留至 4.0.0 移除。
     *
     * @param dataPermission 数据权限注解
     * @since 3.1.0
     * @deprecated 直接调用 {@link #aroundMethod} 或由切面自动织入维护上下文
     */
    @Deprecated(since = "3.1.0")
    @SuppressWarnings("java:S1133")
    public void afterMethod(DataPermission dataPermission) {
        pop();
    }

    /**
     * 保留的兼容入口：注解上下文由 {@link #aroundMethod} 统一维护，本方法不带 advice 注解，
     * 切面织入不会重复清理；保留至 4.0.0 移除。
     *
     * @param dataPermission 数据权限注解
     * @since 3.1.0
     * @deprecated 直接调用 {@link #aroundMethod} 或由切面自动织入维护上下文
     */
    @Deprecated(since = "3.1.0")
    @SuppressWarnings("java:S1133")
    public void afterThrowingMethod(DataPermission dataPermission) {
        pop();
    }

    /**
     * 获取当前线程栈顶的数据权限注解
     *
     * @return 当前数据权限注解，未处于注解作用域内时返回 {@code null}
     */
    public static DataPermission currentDataPermission() {
        Deque<DataPermission> stack = THREAD_LOCAL.get();
        return stack == null ? null : stack.peekFirst();
    }

    /**
     * 将数据权限注解压入当前线程上下文栈
     *
     * @param dataPermission 数据权限注解
     */
    private static void push(DataPermission dataPermission) {
        Deque<DataPermission> stack = THREAD_LOCAL.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            THREAD_LOCAL.set(stack);
        }
        stack.push(dataPermission);
    }

    /**
     * 弹出当前线程上下文栈顶的数据权限注解，栈空时清理线程变量
     */
    private static void pop() {
        Deque<DataPermission> stack = THREAD_LOCAL.get();
        if (stack == null) {
            return;
        }
        stack.pollFirst();
        if (stack.isEmpty()) {
            THREAD_LOCAL.remove();
        }
    }

}
