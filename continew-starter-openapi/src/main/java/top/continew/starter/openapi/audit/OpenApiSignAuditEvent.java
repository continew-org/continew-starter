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

package top.continew.starter.openapi.audit;

import java.time.Instant;

/**
 * 开放接口验签审计事件
 *
 * <p>按应用粒度记录验签结果。密钥不进入本对象，accessKey 由构建器统一按
 * {@link #maskAccessKey(String)} 脱敏后携带；请求体原文不进入本对象。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
public class OpenApiSignAuditEvent {

    /**
     * 事件类型：验签通过
     */
    public static final String SIGN_SUCCESS = "SIGN_SUCCESS";

    /**
     * 事件类型：验签拒绝
     */
    public static final String SIGN_DENIED = "SIGN_DENIED";

    /**
     * 事件类型：授权拒绝
     */
    public static final String APP_DENIED = "APP_DENIED";

    /**
     * 事件类型（取 SIGN_SUCCESS、SIGN_DENIED、APP_DENIED 之一）
     */
    private final String eventType;

    /**
     * 应用 ID（头解析失败等无法识别应用时为 null）
     */
    private final Long appId;

    /**
     * 脱敏后的 accessKey（见 {@link #maskAccessKey(String)}）
     */
    private final String accessKey;

    /**
     * HTTP 方法
     */
    private final String method;

    /**
     * 请求路径（不含 context-path）
     */
    private final String path;

    /**
     * 失败错误码（成功时为 null）
     */
    private final String errorCode;

    /**
     * 请求关联 ID
     */
    private final String requestId;

    /**
     * 链路追踪 ID（链路上下文缺失时为 null）
     */
    private final String traceId;

    /**
     * 事件发生时间
     */
    private final Instant occurredAt;

    /**
     * 客户端 IP
     */
    private final String clientIp;

    /**
     * 私有构造：外部统一经由 {@link #builder()} 组装，避免多参构造器误传同型字段
     *
     * @param builder 构建器（含全部事件字段）
     */
    private OpenApiSignAuditEvent(Builder builder) {
        this.eventType = builder.eventType;
        this.appId = builder.appId;
        this.accessKey = builder.accessKey;
        this.method = builder.method;
        this.path = builder.path;
        this.errorCode = builder.errorCode;
        this.requestId = builder.requestId;
        this.traceId = builder.traceId;
        this.occurredAt = builder.occurredAt;
        this.clientIp = builder.clientIp;
    }

    public String getEventType() {
        return eventType;
    }

    public Long getAppId() {
        return appId;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public String getMethod() {
        return method;
    }

    public String getPath() {
        return path;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getTraceId() {
        return traceId;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getClientIp() {
        return clientIp;
    }

    /**
     * accessKey 脱敏：长度 12 及以上保留前 6 位与后 4 位，8 至 11 位保留前后各 3 位，
     * 更短整体掩码
     *
     * <p>任何长度下展示的前缀加后缀字符数都小于密钥总长度，不会还原出完整密钥。</p>
     *
     * @param accessKey 原始 accessKey
     * @return 脱敏后的 accessKey
     */
    public static String maskAccessKey(String accessKey) {
        if (accessKey == null || accessKey.isEmpty()) {
            return "";
        }
        int length = accessKey.length();
        if (length < 8) {
            return "****";
        }
        if (length < 12) {
            return accessKey.substring(0, 3) + "****" + accessKey.substring(length - 3);
        }
        return accessKey.substring(0, 6) + "****" + accessKey.substring(length - 4);
    }

    /**
     * 创建审计事件构建器
     *
     * @return 审计事件构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 审计事件构建器（字段与事件一一对应，链式组装后 {@link #build()} 出不可变事件）
     */
    public static class Builder {

        private String eventType;

        private Long appId;

        private String accessKey;

        private String method;

        private String path;

        private String errorCode;

        private String requestId;

        private String traceId;

        private Instant occurredAt;

        private String clientIp;

        /**
         * 设置事件类型
         *
         * @param eventType 事件类型（取 SIGN_SUCCESS、SIGN_DENIED、APP_DENIED 之一）
         * @return 当前构建器
         */
        public Builder eventType(String eventType) {
            this.eventType = eventType;
            return this;
        }

        /**
         * 设置应用 ID
         *
         * @param appId 应用 ID（未识别时为 null）
         * @return 当前构建器
         */
        public Builder appId(Long appId) {
            this.appId = appId;
            return this;
        }

        /**
         * 设置 accessKey（统一按 {@link #maskAccessKey(String)} 脱敏后保存，不变量由事件对象自身保证）
         *
         * @param accessKey 原始 accessKey
         * @return 当前构建器
         */
        public Builder accessKey(String accessKey) {
            this.accessKey = maskAccessKey(accessKey);
            return this;
        }

        /**
         * 设置 HTTP 方法
         *
         * @param method HTTP 方法
         * @return 当前构建器
         */
        public Builder method(String method) {
            this.method = method;
            return this;
        }

        /**
         * 设置请求路径
         *
         * @param path 请求路径（不含 context-path）
         * @return 当前构建器
         */
        public Builder path(String path) {
            this.path = path;
            return this;
        }

        /**
         * 设置失败错误码
         *
         * @param errorCode 失败错误码（成功时为 null）
         * @return 当前构建器
         */
        public Builder errorCode(String errorCode) {
            this.errorCode = errorCode;
            return this;
        }

        /**
         * 设置请求关联 ID
         *
         * @param requestId 请求关联 ID
         * @return 当前构建器
         */
        public Builder requestId(String requestId) {
            this.requestId = requestId;
            return this;
        }

        /**
         * 设置链路追踪 ID
         *
         * @param traceId 链路追踪 ID（可为 null）
         * @return 当前构建器
         */
        public Builder traceId(String traceId) {
            this.traceId = traceId;
            return this;
        }

        /**
         * 设置事件发生时间
         *
         * @param occurredAt 事件发生时间
         * @return 当前构建器
         */
        public Builder occurredAt(Instant occurredAt) {
            this.occurredAt = occurredAt;
            return this;
        }

        /**
         * 设置客户端 IP
         *
         * @param clientIp 客户端 IP
         * @return 当前构建器
         */
        public Builder clientIp(String clientIp) {
            this.clientIp = clientIp;
            return this;
        }

        /**
         * 构建审计事件
         *
         * @return 审计事件
         */
        public OpenApiSignAuditEvent build() {
            return new OpenApiSignAuditEvent(this);
        }
    }
}
