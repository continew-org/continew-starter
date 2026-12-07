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

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 认证会话中的账号标识，区分不同用户表中主键相同的账号。
 *
 * <p>{@code accountType} 为空表示默认账号体系，登录标识（Sa-Token {@code loginId}）与历史一致，
 * 就是纯数字的用户 ID，存量会话与 Redis 键无需迁移。非默认账号体系的登录标识为
 * {@code {accountType}-{userId}}，会话索引、策略锁与安全版本都按该标识隔离，两张用户表中
 * 主键相同的账号不会互相踢下线或互相占用登录名额。</p>
 *
 * <p>账号类型限定为字母开头的字母、数字与下划线，保证分隔符 {@code -} 只出现一次，
 * 且不含 Sa-Token 禁止出现在登录标识中的冒号。</p>
 *
 * @param accountType 账号类型，空白按默认账号体系处理并规整为 {@code null}
 * @param userId      用户 ID，在同一账号类型内唯一
 * @author KAI
 * @since 3.1.0
 */
public record AuthAccountId(String accountType, Long userId) {

    /**
     * 账号类型与用户 ID 之间的分隔符。
     */
    public static final String SEPARATOR = "-";

    private static final Pattern ACCOUNT_TYPE_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    public AuthAccountId {
        Objects.requireNonNull(userId, "userId 不能为空");
        accountType = normalizeAccountType(accountType);
        if (accountType != null && !ACCOUNT_TYPE_PATTERN.matcher(accountType).matches()) {
            throw new IllegalArgumentException("账号类型只能由字母、数字和下划线组成，且以字母开头：" + accountType);
        }
    }

    /**
     * 构建默认账号体系的账号标识。
     *
     * @param userId 用户 ID
     * @return 账号标识
     */
    public static AuthAccountId of(Long userId) {
        return new AuthAccountId(null, userId);
    }

    /**
     * 规整账号类型：空白视为默认账号体系。
     *
     * @param accountType 账号类型
     * @return 规整后的账号类型，默认账号体系返回 {@code null}
     */
    public static String normalizeAccountType(String accountType) {
        return accountType == null || accountType.isBlank() ? null : accountType;
    }

    /**
     * 解析登录标识。
     *
     * @param loginId 登录标识，默认账号体系为纯数字，其余为 {@code {accountType}-{userId}}
     * @return 账号标识
     * @throws IllegalArgumentException 登录标识为空或格式非法
     */
    public static AuthAccountId parse(String loginId) {
        if (loginId == null || loginId.isBlank()) {
            throw new IllegalArgumentException("登录标识不能为空");
        }
        int separatorIndex = loginId.indexOf(SEPARATOR);
        try {
            if (separatorIndex <= 0) {
                return new AuthAccountId(null, Long.parseLong(loginId));
            }
            return new AuthAccountId(loginId.substring(0, separatorIndex),
                Long.parseLong(loginId.substring(separatorIndex + 1)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("登录标识格式非法：" + loginId, e);
        }
    }

    /**
     * 生成登录标识。
     *
     * @return 默认账号体系为纯数字的用户 ID，其余为 {@code {accountType}-{userId}}
     */
    public String toLoginId() {
        return accountType == null ? String.valueOf(userId)
            : accountType + SEPARATOR + userId;
    }
}
