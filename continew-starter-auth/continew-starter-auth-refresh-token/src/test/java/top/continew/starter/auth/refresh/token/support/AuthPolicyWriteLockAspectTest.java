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

package top.continew.starter.auth.refresh.token.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import top.continew.starter.auth.refresh.token.api.AuthAccountId;
import top.continew.starter.auth.refresh.token.api.AuthPolicyLockTarget;
import top.continew.starter.auth.refresh.token.api.AuthPolicyLockTargetResolver;
import top.continew.starter.auth.refresh.token.api.AuthPolicyWriteLocked;

import java.util.Collection;
import java.util.List;

/**
 * 认证策略写锁切面按账号登录标识加锁测试。
 *
 * @author KAI
 * @since 3.1.0
 */
class AuthPolicyWriteLockAspectTest {

    @Test
    void shouldLockUserTargetByAccountLoginId() throws Throwable {
        AuthAccountId member = new AuthAccountId("MEMBER", 9L);
        RefreshSessionStore store = mock(RefreshSessionStore.class);
        AuthPolicyLock lock = mock(AuthPolicyLock.class);
        when(store.lockUserPolicy(member)).thenReturn(lock);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(MemberResolver.class)).thenReturn(new MemberResolver());
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(Target.class.getDeclaredMethod("change"));
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getTarget()).thenReturn(new Target());
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenReturn("done");

        Object result = new AuthPolicyWriteLockAspect(context, store).execute(joinPoint);

        assertEquals("done", result);
        verify(store).lockUserPolicy(member);
        verify(lock).close();
    }

    static class Target {

        @AuthPolicyWriteLocked(MemberResolver.class)
        void change() {
            // 空方法，仅作为切面拦截目标
        }
    }

    static class MemberResolver implements AuthPolicyLockTargetResolver {

        @Override
        public Collection<AuthPolicyLockTarget> resolve(Object[] args) {
            return List.of(AuthPolicyLockTarget.user(new AuthAccountId("MEMBER", 9L)));
        }
    }
}
