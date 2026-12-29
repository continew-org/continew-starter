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

package top.continew.starter.messaging.websocket.util;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.extra.spring.SpringUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import top.continew.starter.messaging.websocket.dao.WebSocketSessionDao;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * WebSocket 工具类
 *
 * @author WeiRan
 * @author Charles7c
 * @since 2.1.0
 */
public class WebSocketUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebSocketUtils.class);
    private static final WebSocketSessionDao SESSION_DAO =
        SpringUtil.getBean(WebSocketSessionDao.class);

    /**
     * 禁止实例化（工具类）
     */
    private WebSocketUtils() {
    }

    /**
     * 发送消息
     *
     * @param clientId 客户端 ID
     * @param message  消息内容
     */
    public static void sendMessage(String clientId, String message) {
        WebSocketSession session = SESSION_DAO.get(clientId);
        sendMessage(session, message);
    }

    /**
     * 发送消息
     *
     * @param session 会话
     * @param message 消息内容
     */
    public static void sendMessage(WebSocketSession session, String message) {
        sendMessage(session, new TextMessage(message));
    }

    /**
     * 批量发送消息
     *
     * @param clientIds 客户端 ID 列表
     * @param message   消息内容
     * @since 2.12.1
     */
    public static void sendMessage(List<String> clientIds, String message) {
        Collection<String> sessionIds =
            CollUtil.intersection(SESSION_DAO.listAllSessionIds(), clientIds);
        sessionIds.parallelStream().forEach(sessionId -> sendMessage(sessionId, message));
    }

    /**
     * 发送消息给所有客户端
     *
     * @param message 消息内容
     * @since 2.12.1
     */
    public static void sendMessage(String message) {
        SESSION_DAO.listAll().forEach(session -> sendMessage(session, message));
    }

    /**
     * 发送消息
     *
     * @param session 会话
     * @param message 消息内容
     */
    public static void sendMessage(WebSocketSession session, WebSocketMessage<?> message) {
        if (session == null || !session.isOpen()) {
            LOGGER.warn("WebSocket session closed.");
            return;
        }
        try {
            session.sendMessage(message);
        } catch (IOException e) {
            LOGGER.error("WebSocket send message failed. sessionId: {}.", session.getId(), e);
        }
    }

    /**
     * 发送消息给指定客户端的全部连接（多标签页语义）。
     *
     * <p>当 {@code WebSocketSessionDao} 支持同一客户端 ID 登记多条连接（如
     * auth-refresh-token 模块的多标签页 DAO）时，{@link #sendMessage(String, String)}
     * 只会投递到其中一条；本方法按 {@link WebSocketSessionDao#listByKey(String)}
     * 对该客户端的全部存活连接逐一投递。</p>
     *
     * @param clientId 客户端 ID
     * @param message  消息内容
     * @since 2.17.0
     */
    public static void sendMessageToAll(String clientId, String message) {
        SESSION_DAO.listByKey(clientId)
            .forEach(session -> sendMessage(session, message));
    }
}
