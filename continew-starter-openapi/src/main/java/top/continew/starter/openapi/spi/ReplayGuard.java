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

package top.continew.starter.openapi.spi;

import java.time.Duration;

/**
 * 重放防护存储 SPI
 *
 * <p>以「原子占位 + 有效期 + 租约所有权」语义实现 nonce 一次性判定。占位成功返回租约，
 * 过滤器在进入业务链之前失败时调用 {@link #release(Lease)} 释放租约占位，保证接入方可重试；
 * 释放仅租约持有者生效，占位过期被新请求重新占位后，旧请求的释放不会误删新占位。
 * 使用方定义同类型 Bean 覆盖默认实现（多实例部署须覆盖为集中式存储版本）。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
public interface ReplayGuard {

    /**
     * 原子占位：键不存在或已过期时写入并在有效期内拒绝相同键
     *
     * @param nonceKey nonce 去重键
     * @param ttl      占位有效期（必须为正数，null 或非正时默认实现抛 {@link IllegalArgumentException}）
     * @return 占位成功（首次出现）返回租约（释放占位时须原样传回），键在有效期内已存在返回 {@code null}
     */
    Lease tryAcquire(String nonceKey, Duration ttl);

    /**
     * 释放租约占位（仅租约仍为键的持有者时生效）
     *
     * @param lease 占位成功时获得的租约
     * @return 释放成功返回 {@code true}，键已易主（如过期后被重新占位）或不存在返回 {@code false}
     */
    boolean release(Lease lease);

    /**
     * 占位租约（不透明令牌：内容由实现方定义，使用方仅在 {@link #release(Lease)} 原样传回）
     *
     * @author Charles7c
     * @since 3.1.0
     */
    interface Lease {
    }
}
