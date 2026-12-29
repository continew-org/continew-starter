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

package top.continew.starter.auth.refresh.token.api;

/**
 * 认证会话安全策略锁的目标。
 *
 * @param type 锁目标类型
 * @param key  锁目标标识
 * @author luoqiz
 * @since 2.17.0
 */
public record AuthPolicyLockTarget(Type type, String key) {

    /**
     * 构建客户端维度的策略锁目标。
     *
     * @param clientId 客户端 ID
     * @return 客户端维度的锁目标
     */
    public static AuthPolicyLockTarget client(String clientId) {
        return new AuthPolicyLockTarget(Type.CLIENT, clientId);
    }

    /**
     * 构建租户维度的策略锁目标。
     *
     * @param tenantId 租户 ID
     * @return 租户维度的锁目标
     */
    public static AuthPolicyLockTarget tenant(Long tenantId) {
        return new AuthPolicyLockTarget(Type.TENANT, String.valueOf(tenantId));
    }

    /**
     * 构建默认账号体系的用户维度策略锁目标。
     *
     * @param userId 用户 ID
     * @return 用户维度的锁目标
     */
    public static AuthPolicyLockTarget user(Long userId) {
        return user(AuthAccountId.of(userId));
    }

    /**
     * 构建账号策略锁目标，Key 为账号的登录标识。
     *
     * @param account 账号标识
     * @return 用户维度的锁目标
     * @since 3.1.0
     */
    public static AuthPolicyLockTarget user(AuthAccountId account) {
        return new AuthPolicyLockTarget(Type.USER, account.toLoginId());
    }

    /**
     * 锁目标类型
     */
    public enum Type {
        USER,
        TENANT,
        CLIENT
    }
}
