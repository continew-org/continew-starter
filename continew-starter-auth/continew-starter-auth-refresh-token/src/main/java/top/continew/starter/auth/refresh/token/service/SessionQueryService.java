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

package top.continew.starter.auth.refresh.token.service;

import top.continew.starter.auth.refresh.token.model.SessionView;

import java.util.List;

/**
 * 认证会话安全查询入口。
 *
 * <p>返回 {@link SessionView}，不暴露指纹、安全版本与轮换快照。</p>
 *
 * @author luoqiz
 * @author KAI
 * @since 2.17.0
 */
public interface SessionQueryService {

    /**
     * 查询指定有效登录会话。
     *
     * @param sessionId 会话 ID
     * @return 会话视图，不存在或已失效时返回 {@code null}
     */
    SessionView getSession(String sessionId);

    /**
     * 查询有效登录会话。
     *
     * @param tenantId 租户 ID，为空时查询全部租户
     * @return 会话视图列表
     */
    List<SessionView> listSessions(Long tenantId);

    /**
     * 查询默认账号体系中指定用户的有效登录会话。
     *
     * @param userId 用户 ID
     * @return 会话视图列表，按创建时间倒序
     * @since 3.1.0
     */
    default List<SessionView> listSessionsByUser(Long userId) {
        return this.listSessionsByUser(null, userId);
    }

    /**
     * 查询指定账号的有效登录会话，按用户索引读取，不遍历租户或全部会话。
     *
     * @param accountType 账号类型，为空表示默认账号体系
     * @param userId      用户 ID
     * @return 会话视图列表，按创建时间倒序
     * @since 3.1.0
     */
    List<SessionView> listSessionsByUser(String accountType, Long userId);
}
