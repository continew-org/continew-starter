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

/**
 * 验签审计事件接收 SPI
 *
 * <p>由使用方实现审计落库与统计；默认实现为空操作，不阻塞验签主流程。
 * 使用方定义同类型 Bean 覆盖默认实现，落库同步或异步由实现方自行决定。
 * 实现方抛出异常由过滤器捕获并记录错误日志（不记录密钥与请求体原文），
 * 不影响验签主流程与既定响应，接收方自身故障由实现方监控。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@FunctionalInterface
public interface OpenApiSignAuditSink {

    /**
     * 接收审计事件
     *
     * <p>抛出异常不影响验签结果与响应：过滤器隔离本方法异常，仅记录错误日志。</p>
     *
     * @param event 审计事件
     */
    void accept(OpenApiSignAuditEvent event);
}
