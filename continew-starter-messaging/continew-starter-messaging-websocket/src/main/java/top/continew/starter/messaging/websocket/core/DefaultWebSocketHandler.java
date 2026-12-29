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

package top.continew.starter.messaging.websocket.core;

import cn.hutool.core.convert.Convert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import top.continew.starter.messaging.websocket.autoconfigure.WebSocketProperties;
import top.continew.starter.messaging.websocket.dao.WebSocketSessionDao;

import java.io.IOException;

/**
 * WebSocket 处理器
 *
 * <p>
 * 命名为 DefaultWebSocketHandler 以避免与 Spring 的
 * {@link org.springframework.web.socket.WebSocketHandler} 接口同名遮蔽。
 * </p>
 *
 * @author WeiRan
 * @author Charles7c
 * @since 2.1.0
 */
public class DefaultWebSocketHandler extends TextWebSocketHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultWebSocketHandler.class);
    private final WebSocketProperties webSocketProperties;
    private final WebSocketSessionDao webSocketSessionDao;

    /**
     * 使用 WebSocket 配置属性和会话数据访问对象创建处理器
     *
     * @param webSocketProperties WebSocket 配置属性
     * @param webSocketSessionDao WebSocket 会话数据访问对象
     */
    public DefaultWebSocketHandler(WebSocketProperties webSocketProperties,
        WebSocketSessionDao webSocketSessionDao) {
        this.webSocketProperties = webSocketProperties;
        this.webSocketSessionDao = webSocketSessionDao;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message)
        throws Exception {
        String clientId = this.getClientId(session);
        // 不记录消息内容，避免将用户可控数据写入日志（敏感信息泄露风险）
        LOGGER.info("WebSocket receive message. clientId: {}, payloadLength: {}.", clientId,
            message.getPayloadLength());
        super.handleTextMessage(session, message);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String clientId = this.getClientId(session);
        webSocketSessionDao.add(clientId, session);
        LOGGER.info("WebSocket client connect successfully. clientId: {}.", clientId);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String clientId = this.getClientId(session);
        webSocketSessionDao.delete(clientId);
        LOGGER.info("WebSocket client connect closed. clientId: {}.", clientId);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception)
        throws IOException {
        String clientId = this.getClientId(session);
        if (session.isOpen()) {
            session.close();
        }
        webSocketSessionDao.delete(clientId);
    }

    /**
     * 获取客户端 ID
     *
     * @param session 会话
     * @return 客户端 ID
     */
    private String getClientId(WebSocketSession session) {
        return Convert.toStr(session.getAttributes().get(webSocketProperties.getClientIdKey()));
    }
}
