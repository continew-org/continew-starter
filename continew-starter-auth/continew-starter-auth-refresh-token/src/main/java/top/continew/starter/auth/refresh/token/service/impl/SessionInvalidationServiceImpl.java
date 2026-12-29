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

package top.continew.starter.auth.refresh.token.service.impl;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import top.continew.starter.auth.refresh.token.api.AuthAccountId;
import top.continew.starter.auth.refresh.token.service.RefreshTokenService;
import top.continew.starter.auth.refresh.token.service.SessionInvalidationService;

/**
 * 认证会话失效服务实现。
 *
 * @author luoqiz
 * @since 2.17.0
 */
public class SessionInvalidationServiceImpl implements SessionInvalidationService {

    private final RefreshTokenService refreshTokenService;

    /**
     * 创建认证会话失效服务。
     *
     * @param refreshTokenService Refresh Token 服务
     */
    public SessionInvalidationServiceImpl(RefreshTokenService refreshTokenService) {
        this.refreshTokenService = refreshTokenService;
    }

    @Override
    public void invalidateClient(String clientId) {
        this.afterCommit(() -> refreshTokenService.revokeByClient(clientId));
    }

    @Override
    public void invalidateTenant(Long tenantId) {
        this.afterCommit(() -> refreshTokenService.revokeByTenant(tenantId));
    }

    @Override
    public void invalidateUser(String accountType, Long userId) {
        if (userId != null) {
            // 事务提交前先校验账号类型，非法值不能等到业务数据已提交才在回调中失败
            AuthAccountId account = new AuthAccountId(accountType, userId);
            this.afterCommit(() -> refreshTokenService.revokeByUser(account.accountType(),
                account.userId()));
        }
    }

    @Override
    public void revokeSession(String sessionId) {
        this.afterCommit(() -> refreshTokenService.revokeBySessionId(sessionId));
    }

    /**
     * 业务数据提交后才撤销登录态。认证策略写锁由外层切面持有到事务 afterCompletion
     * 之后才释放；这里的 afterCommit（先于 afterCompletion 执行）会重新获取同一个
     * lockTenantPolicyWrite / lockUserPolicy / lockClientPolicyWrite，依赖 Redisson
     * 同线程写锁可重入。该不变量保证“数据库已提交而新登录会话穿过旧策略”的窗口不会
     * 出现；改动本方法时不得把撤销时机移出写锁持有区间。
     *
     * @param action 事务提交后执行的动作
     */
    private void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
