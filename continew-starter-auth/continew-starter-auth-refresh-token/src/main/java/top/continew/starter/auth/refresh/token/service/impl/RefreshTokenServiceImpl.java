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

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.StrUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import top.continew.starter.auth.refresh.token.api.AuthAccountId;
import top.continew.starter.auth.refresh.token.api.AuthSessionRevocationNotifier;
import top.continew.starter.auth.refresh.token.autoconfigure.RefreshTokenProperties;
import top.continew.starter.auth.refresh.token.enums.LogoutReasonEnum;
import top.continew.starter.auth.refresh.token.enums.RefreshTokenModeEnum;
import top.continew.starter.auth.refresh.token.enums.SessionReplacementScope;
import top.continew.starter.auth.refresh.token.exception.RefreshTokenException;
import top.continew.starter.auth.refresh.token.model.AuthSecurityVersion;
import top.continew.starter.auth.refresh.token.model.IssuedAccessToken;
import top.continew.starter.auth.refresh.token.model.RefreshClientPolicy;
import top.continew.starter.auth.refresh.token.model.RefreshIssueResult;
import top.continew.starter.auth.refresh.token.model.RefreshRotationResult;
import top.continew.starter.auth.refresh.token.model.RefreshSession;
import top.continew.starter.auth.refresh.token.model.RefreshSessionPrincipal;
import top.continew.starter.auth.refresh.token.service.RefreshTokenService;
import top.continew.starter.auth.refresh.token.support.AccessSessionCache;
import top.continew.starter.auth.refresh.token.support.AccessTokenClaimsReader;
import top.continew.starter.auth.refresh.token.support.AuthPolicyLock;
import top.continew.starter.auth.refresh.token.support.RefreshSessionStore;
import top.continew.starter.auth.refresh.token.support.RefreshTokenCodec;
import top.continew.starter.auth.refresh.token.support.RefreshTokenCodec.IssuedToken;
import top.continew.starter.auth.refresh.token.support.RefreshTokenCodec.ParsedToken;
import top.continew.starter.auth.refresh.token.support.RefreshTokenRequestGuard;
import top.continew.starter.cache.redisson.util.RedisLockUtils;
import top.continew.starter.core.exception.BusinessException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 基于单 Session 状态的 Refresh Token 实现。
 *
 * <p>Refresh Token 使用 {@code sessionId.secret} 格式。轮换时只更新 Session 记录中的
 * current/previous 指纹，并用短时加密快照保证并发请求得到同一组 Token。未知 secret
 * 只会认证失败，不会撤销 Session，避免攻击者利用公开 sessionId 强制用户下线。</p>
 *
 * @author luoqiz
 * @author Charles7c
 * @author KAI
 * @since 2.17.0
 */
public class RefreshTokenServiceImpl implements RefreshTokenService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RefreshTokenServiceImpl.class);

    private final RefreshTokenProperties properties;
    private final RefreshTokenCodec tokenCodec;
    private final RefreshSessionStore sessionStore;
    private final RefreshTokenRequestGuard requestGuard;
    private final List<AuthSessionRevocationNotifier> sessionRevocationNotifiers;
    private final AccessSessionCache accessSessionCache;

    /**
     * 创建基于单 Session 状态的 Refresh Token 服务。
     *
     * @param properties                 Refresh Token 配置
     * @param tokenCodec                 Refresh Token 编解码器
     * @param sessionStore               Refresh Session 存储
     * @param requestGuard               请求校验与 Cookie 写入组件
     * @param sessionRevocationNotifiers 会话撤销通知器列表
     * @param accessSessionCache         Access Token 会话有效状态缓存
     */
    public RefreshTokenServiceImpl(RefreshTokenProperties properties, RefreshTokenCodec tokenCodec,
        RefreshSessionStore sessionStore, RefreshTokenRequestGuard requestGuard,
        List<AuthSessionRevocationNotifier> sessionRevocationNotifiers,
        AccessSessionCache accessSessionCache) {
        this.properties = properties;
        this.tokenCodec = tokenCodec;
        this.sessionStore = sessionStore;
        this.requestGuard = requestGuard;
        this.sessionRevocationNotifiers = List.copyOf(sessionRevocationNotifiers);
        this.accessSessionCache = accessSessionCache;
    }

    @Override
    public String newSessionId() {
        return tokenCodec.newSessionId();
    }

    @Override
    public <T> T executeLoginPolicy(String accountType, Long userId, String clientId,
        Long tenantId, Function<AuthSecurityVersion, LoginAttempt<T>> attemptFactory) {
        AuthAccountId account = new AuthAccountId(accountType, userId);
        List<Supplier<AuthPolicyLock>> lockSuppliers = new ArrayList<>(3);
        lockSuppliers.add(() -> sessionStore.lockUserPolicy(account));
        if (tenantId != null) {
            lockSuppliers.add(() -> sessionStore.lockTenantPolicyRead(tenantId));
        }
        lockSuppliers.add(() -> sessionStore.lockClientPolicyRead(clientId));
        return this.executeWithLocks(lockSuppliers, () -> {
            AuthSecurityVersion securityVersion = sessionStore.getSecurityVersion(account,
                clientId, tenantId);
            LoginAttempt<T> attempt = attemptFactory.apply(securityVersion);
            this.requireValidLoginAttempt(account, clientId, attempt);
            this.applyLoginPolicy(attempt);
            return attempt.issuer().get();
        });
    }

    /**
     * 应用登录策略：撤销被本次登录覆盖的会话，并按客户端配置顶人下线或淘汰超出登录数的会话。
     *
     * @param <T>     登录结果类型
     * @param attempt 锁内复查后的登录尝试
     */
    private <T> void applyLoginPolicy(LoginAttempt<T> attempt) {
        AuthAccountId account = new AuthAccountId(attempt.accountType(), attempt.userId());
        RefreshClientPolicy client = attempt.clientPolicy();
        // 浏览器新登录会覆盖现有 Cookie。无论客户端是否允许并发，都必须先撤销被
        // 覆盖的会话，避免服务端遗留一个客户端再也无法主动退出的长期凭证。
        Set<String> replacedSessionIds = new LinkedHashSet<>();
        String accessSessionId =
            AccessTokenClaimsReader.resolveSessionIdQuietly(attempt.currentAccessToken());
        if (accessSessionId != null) {
            replacedSessionIds.add(accessSessionId);
        }
        String refreshSessionId = this.findAuthenticatedSessionId(attempt.currentRefreshToken());
        if (refreshSessionId != null) {
            replacedSessionIds.add(refreshSessionId);
        }
        this.revokeSessions(replacedSessionIds, LogoutReasonEnum.REPLACED);

        List<RefreshSession> activeSessions = this.listActiveSessions(account);
        if (!client.concurrent()) {
            SessionReplacementScope replacedRange = client.replacementScope();
            if (replacedRange == null) {
                throw new BusinessException("客户端顶人下线范围配置无效");
            }
            Set<String> sessionIds = activeSessions.stream()
                .filter(session -> this.isReplaced(replacedRange, client, session))
                .map(RefreshSession::getSessionId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
            this.revokeSessions(sessionIds, LogoutReasonEnum.REPLACED);
        } else {
            // Web、App 和小程序分别控制并发数量，避免某一端的登录挤掉其他端。
            List<RefreshSession> sameClientTypeSessions = activeSessions.stream()
                .filter(session -> Objects.equals(client.clientType(), session.getClientType()))
                .toList();
            this.evictOverflowSessions(sameClientTypeSessions, client.maxLoginCount(),
                client.overflowLogoutMode());
        }
    }

    /**
     * 判断已有会话是否属于本次新登录需要顶下线的范围。
     *
     * @param scope   顶人下线范围
     * @param client  当前客户端配置
     * @param session 待判断的已有会话
     * @return 需要撤销返回 {@code true}
     */
    private boolean isReplaced(SessionReplacementScope scope, RefreshClientPolicy client,
        RefreshSession session) {
        return switch (scope) {
            case ALL_CLIENT_TYPES -> true;
            case CURRENT_CLIENT_TYPE -> Objects.equals(client.clientType(),
                session.getClientType());
            case CURRENT_CLIENT_ID -> Objects.equals(client.clientId(), session.getClientId());
        };
    }

    /**
     * 校验锁内登录复查结果与认证锁范围一致。
     *
     * @param <T>      登录结果类型
     * @param account  认证锁的账号范围
     * @param clientId 认证锁的客户端 ID
     * @param attempt  登录复查结果
     */
    private <T> void requireValidLoginAttempt(AuthAccountId account, String clientId,
        LoginAttempt<T> attempt) {
        if (attempt == null || attempt.clientPolicy() == null || attempt.issuer() == null
            || attempt.userId() == null
            || !account.equals(new AuthAccountId(attempt.accountType(), attempt.userId()))
            || !Objects.equals(clientId, attempt.clientPolicy().clientId())) {
            throw new IllegalStateException("登录状态复查结果与认证锁范围不一致");
        }
    }

    @Override
    public String issue(String sessionId, RefreshSessionPrincipal principal,
        RefreshClientPolicy client, AuthSecurityVersion securityVersion,
        HttpServletResponse response) {
        long now = System.currentTimeMillis();
        long refreshTimeout = client.refreshTokenTimeout();
        long expiresAt = this.calculateExpiresAt(now, refreshTimeout);
        IssuedToken token = tokenCodec.issue(sessionId);
        RefreshSession session = this.newSession(token, principal, client, securityVersion,
            expiresAt);
        try (RedisLockUtils ignored = sessionStore.lockSession(sessionId)) {
            if (sessionStore.get(sessionId) != null) {
                throw new BusinessException("登录会话创建失败，请重新登录");
            }
            sessionStore.save(session);
            sessionStore.index(session);
            if (!sessionStore.isSecurityVersionCurrent(session)) {
                this.revokeSessionLocked(session, LogoutReasonEnum.KICKOUT);
                throw this.invalidToken();
            }
        } catch (Exception e) {
            this.revokeAfterFailure(sessionId);
            throw e;
        }
        requestGuard.disableCaching(response);
        if (RefreshTokenModeEnum.COOKIE.equals(session.getMode())) {
            requestGuard.writeCookie(response, token.rawToken(), refreshTimeout);
        }
        return token.rawToken();
    }

    @Override
    public RefreshIssueResult rotate(String rawRefreshToken, HttpServletResponse response,
        Function<RefreshSession, IssuedAccessToken> accessTokenIssuer) {
        ParsedToken presentedToken = tokenCodec.parse(rawRefreshToken);
        // 在进入 Session 串行化区之前先验证凭证是否可能有效。否则只知道公开 sid 的
        // 攻击者可用随机 secret 长时间争抢该 Session 的锁，影响合法用户刷新。
        RefreshSession candidateSession = sessionStore.get(presentedToken.sessionId());
        if (!this.isKnownToken(candidateSession, presentedToken.fingerprint())
            && sessionStore.getRotation(presentedToken.fingerprint()) == null) {
            throw this.invalidToken();
        }
        // 会话已撤销或过期时，旧代指纹的轮换快照可能仍在宽限期内残留（R0→R1→R2 后
        // 撤销会话只清理 current/previous 两代快照）。此时凭证已无对应会话，必须按
        // 无效令牌处理，否则下方解析 candidateSession 所属账号时会触发空指针。
        if (candidateSession == null) {
            throw this.invalidToken();
        }
        AuthAccountId account = accountOf(candidateSession);
        List<Supplier<AuthPolicyLock>> lockSuppliers = new ArrayList<>(3);
        lockSuppliers.add(() -> sessionStore.lockUserPolicy(account));
        if (candidateSession.getTenantId() != null) {
            lockSuppliers
                .add(() -> sessionStore.lockTenantPolicyRead(candidateSession.getTenantId()));
        }
        lockSuppliers.add(() -> sessionStore.lockClientPolicyRead(candidateSession.getClientId()));
        return this.executeWithLocks(lockSuppliers,
            () -> this.rotateLocked(presentedToken, response, accessTokenIssuer));
    }

    /**
     * 在已持有策略锁的前提下串行执行 Refresh Token 轮换。
     *
     * @param presentedToken    客户端出示的 Refresh Token
     * @param response          当前响应
     * @param accessTokenIssuer Access Token 签发回调
     * @return 轮换结果
     */
    private RefreshIssueResult rotateLocked(ParsedToken presentedToken,
        HttpServletResponse response,
        Function<RefreshSession, IssuedAccessToken> accessTokenIssuer) {
        try (RedisLockUtils ignored = sessionStore.lockSession(presentedToken.sessionId())) {
            RefreshSession session = this.requireActiveSession(presentedToken.sessionId());
            RefreshRotationResult cached = sessionStore.getRotation(presentedToken.fingerprint());
            boolean current = tokenCodec.matches(presentedToken.fingerprint(),
                session.getCurrentTokenFingerprint());
            boolean previous = tokenCodec.matches(presentedToken.fingerprint(),
                session.getPreviousTokenFingerprint());
            // 只有能够证明持有当前/上一代 Token，或命中服务端短时加密快照的请求，才消耗
            // Session 级配额，避免攻击者仅凭公开 sid 耗尽合法会话的刷新次数。
            if (!current && !previous && cached == null) {
                throw this.invalidToken();
            }
            RefreshIssueResult replayed = this.tryReplayRotation(session, cached, response);
            if (replayed != null) {
                return replayed;
            }
            if (previous && cached == null) {
                // 上一代合法 Token 的宽限期已经结束，属于明确重放。撤销不能被会话
                // 限流挡住，否则攻击者可先耗尽配额，再让被盗旧 Token 延迟触发失效。
                this.revokeSessionLocked(session, LogoutReasonEnum.KICKOUT);
                throw this.invalidToken();
            }
            // 完整幂等快照已经优先返回，只有真正产生新 Access Token 的轮换才消耗配额。
            requestGuard.checkSessionRateLimit(session.getSessionId());
            String newRefreshToken = this.advanceTokenGeneration(presentedToken, session, current,
                previous, cached);
            return this.issueAndCompleteRotation(presentedToken, session, newRefreshToken,
                accessTokenIssuer, response);
        }
    }

    /**
     * 若可命中宽限期内的完整轮换快照，直接幂等返回首次轮换结果。
     *
     * <p>宽限期内整个 Session 只允许前进一代：后续请求统一返回最新结果，避免
     * R0→R1→R2 后迟到的 R0 响应把客户端 Cookie 回退到已经失效的 R1。</p>
     *
     * @param session  当前会话
     * @param cached   已缓存的轮换快照
     * @param response 当前响应
     * @return 可重放的轮换结果；无法重放返回 {@code null}
     */
    private RefreshIssueResult tryReplayRotation(RefreshSession session,
        RefreshRotationResult cached, HttpServletResponse response) {
        RefreshRotationResult latest = sessionStore.getLatestRotation(session.getSessionId());
        if (latest != null && latest.isComplete()
            && this.isCurrentRotationResult(session, latest)) {
            return this.replayRotation(latest, session.getMode(), response);
        }
        if (cached == null || !cached.isComplete()) {
            return null;
        }
        if (this.isCurrentRotationResult(session, cached)) {
            sessionStore.saveLatestRotation(session.getSessionId(), cached,
                properties.getRotationGracePeriod());
            return this.replayRotation(cached, session.getMode(), response);
        }
        // 旧快照的输出已经不是当前代，不能再把陈旧凭证返回给客户端。
        throw this.invalidToken();
    }

    /**
     * 执行令牌代际切换（或从中断的轮换中恢复），返回可用于完成签发的新 Refresh Token。
     *
     * @param presentedToken 客户端出示的 Refresh Token
     * @param session        当前会话
     * @param current        是否命中当前代
     * @param previous       是否命中上一代
     * @param cached         已缓存的轮换快照
     * @return 新 Refresh Token
     */
    private String advanceTokenGeneration(ParsedToken presentedToken, RefreshSession session,
        boolean current, boolean previous, RefreshRotationResult cached) {
        if (current) {
            IssuedToken newToken = tokenCodec.issue(session.getSessionId());
            String newRefreshToken = newToken.rawToken();
            // 先保存待恢复密文，再原子切换 Session。进程在任意一步退出，旧 Token 都能
            // 从快照恢复出同一个新 Token；TTL 用独立的恢复窗口（必须覆盖崩溃节点
            // watchdog 锁残留），与成功后的短期幂等宽限期区分。
            sessionStore.saveRotation(presentedToken.fingerprint(),
                this.pendingRotation(newRefreshToken),
                properties.getRotationPendingPeriod());
            session.setPreviousTokenFingerprint(session.getCurrentTokenFingerprint());
            session.setCurrentTokenFingerprint(newToken.fingerprint());
            session.setLastRefreshAt(System.currentTimeMillis());
            sessionStore.save(session);
            return newRefreshToken;
        }
        if (previous && cached != null) {
            // 上次进程可能在 Session 已切换、Access Token 尚未签发时退出；从加密快照
            // 恢复完全相同的新 Refresh Token，并继续完成这一轮签发。
            String newRefreshToken = tokenCodec.decrypt(cached.getEncryptedRefreshToken());
            this.requireCurrentToken(session, newRefreshToken);
            return newRefreshToken;
        }
        // current/previous/cached 已在锁内完整分类，此分支仅保护未来改动不变量。
        throw this.invalidToken();
    }

    /**
     * 通过回调重新签发 Access Token 并完成轮换；对业务校验失败与基础设施故障分别
     * 执行撤销与会话保留两种降级策略。
     *
     * @param presentedToken    客户端出示的 Refresh Token
     * @param session           当前会话
     * @param newRefreshToken   新 Refresh Token
     * @param accessTokenIssuer Access Token 签发回调
     * @param response          当前响应
     * @return 签发结果
     */
    private RefreshIssueResult issueAndCompleteRotation(ParsedToken presentedToken,
        RefreshSession session, String newRefreshToken,
        Function<RefreshSession, IssuedAccessToken> accessTokenIssuer,
        HttpServletResponse response) {
        RefreshIssueResult result = null;
        try {
            IssuedAccessToken issued = accessTokenIssuer.apply(session);
            result = this.toIssueResult(issued);
            this.requireCurrentSecurityVersion(session);
            return this.completeRotationLocked(presentedToken, session, newRefreshToken,
                result, response);
        } catch (RefreshTokenException e) {
            if (result != null && result.getAccessToken() != null) {
                this.kickoutQuietly(result.getAccessToken());
            }
            if (HttpStatus.UNAUTHORIZED.equals(e.getStatus())) {
                this.revokeSessionLocked(session, LogoutReasonEnum.KICKOUT);
            }
            throw e;
        } catch (Exception e) {
            if (result != null && result.getAccessToken() != null) {
                this.kickoutQuietly(result.getAccessToken());
            }
            // 基础设施临时故障不撤销仍然有效的 Session。保留待完成的新 Refresh
            // Token，客户端用旧 Token 重试时可继续同一轮换，而不是被迫重新登录。
            this.preservePendingRotation(presentedToken, session, newRefreshToken);
            throw e;
        }
    }

    /**
     * 将 Access Token 签发结果转换为响应模型。
     *
     * @param issued Access Token 签发结果
     * @return Refresh Token 签发结果
     */
    private RefreshIssueResult toIssueResult(IssuedAccessToken issued) {
        RefreshIssueResult result = new RefreshIssueResult();
        result.setAccessToken(issued.accessToken());
        result.setTokenType("Bearer");
        result.setExpiresIn(issued.expiresIn());
        result.setTenantId(issued.tenantId());
        return result;
    }

    /**
     * 在 Session 串行化区内保存完整轮换快照，并按 Token 模式回写 Refresh Token。
     *
     * @param presentedToken  客户端出示的 Refresh Token
     * @param session         当前会话
     * @param newRefreshToken 新 Refresh Token
     * @param result          待返回的签发结果
     * @param response        当前响应
     * @return 完成后的签发结果
     */
    private RefreshIssueResult completeRotationLocked(ParsedToken presentedToken,
        RefreshSession session, String newRefreshToken, RefreshIssueResult result,
        HttpServletResponse response) {
        long now = System.currentTimeMillis();
        this.requireCurrentToken(session, newRefreshToken);
        result.setRefreshExpiresIn(this.remainingSeconds(session.getExpiresAt(), now));
        RefreshRotationResult completed = this.completedRotation(result, newRefreshToken);
        sessionStore.saveLatestRotation(session.getSessionId(), completed,
            properties.getRotationGracePeriod());
        sessionStore.saveRotation(presentedToken.fingerprint(), completed,
            properties.getRotationGracePeriod());
        if (RefreshTokenModeEnum.BODY.equals(session.getMode())) {
            result.setRefreshToken(newRefreshToken);
        } else {
            requestGuard.writeCookie(response, newRefreshToken, result.getRefreshExpiresIn());
        }
        requestGuard.disableCaching(response);
        return result;
    }

    @Override
    public String resolve(String bodyRefreshToken, HttpServletRequest request) {
        return requestGuard.resolve(bodyRefreshToken, request);
    }

    @Override
    public void checkRequestRateLimit(HttpServletRequest request) {
        requestGuard.checkRequestRateLimit(request);
    }

    @Override
    public void validateRequest(String rawRefreshToken, HttpServletRequest request) {
        requestGuard.validateRequest(rawRefreshToken, request);
    }

    @Override
    public void validateCookieOrigin(HttpServletRequest request) {
        requestGuard.validateCookieOrigin(request);
    }

    @Override
    public void revokeCurrent(String accessToken, String refreshToken) {
        Set<String> sessionIds = new LinkedHashSet<>();
        String accessSessionId = AccessTokenClaimsReader.resolveSessionIdQuietly(accessToken);
        if (accessSessionId != null) {
            sessionIds.add(accessSessionId);
        }
        String refreshSessionId = this.findAuthenticatedSessionId(refreshToken);
        if (refreshSessionId != null) {
            sessionIds.add(refreshSessionId);
        }
        sessionIds.forEach(sessionId -> this.revokeSession(sessionId,
            LogoutReasonEnum.LOGOUT));
    }

    @Override
    public void revokeByUser(String accountType, Long userId) {
        if (userId != null) {
            AuthAccountId account = new AuthAccountId(accountType, userId);
            this.invalidateSessions(() -> sessionStore.lockUserPolicy(account),
                () -> sessionStore.incrementUserSecurityVersion(account),
                () -> sessionStore.findByUser(account));
        }
    }

    @Override
    public void revokeByTenant(Long tenantId) {
        if (tenantId != null) {
            this.invalidateSessions(() -> sessionStore.lockTenantPolicyWrite(tenantId),
                () -> sessionStore.incrementTenantSecurityVersion(tenantId),
                () -> sessionStore.findByTenant(tenantId));
        }
    }

    @Override
    public void revokeByClient(String clientId) {
        if (clientId != null) {
            this.invalidateSessions(() -> sessionStore.lockClientPolicyWrite(clientId),
                () -> sessionStore.incrementClientSecurityVersion(clientId),
                () -> sessionStore.findByClient(clientId));
        }
    }

    @Override
    public List<RefreshSession> listSessions(Long tenantId) {
        Set<String> sessionIds = tenantId == null ? sessionStore.findAll()
            : sessionStore.findByTenant(tenantId);
        List<RefreshSession> sessions = new ArrayList<>(sessionIds.size());
        for (String sessionId : sessionIds) {
            RefreshSession session = this.getSession(sessionId);
            if (session != null
                && (tenantId == null || Objects.equals(tenantId, session.getTenantId()))) {
                sessions.add(session);
            }
        }
        sessions.sort(Comparator.comparingLong(RefreshSession::getCreatedAt).reversed()
            .thenComparing(RefreshSession::getSessionId));
        return sessions;
    }

    @Override
    public List<RefreshSession> listSessionsByUser(String accountType, Long userId) {
        if (userId == null) {
            return List.of();
        }
        List<RefreshSession> sessions = this.listActiveSessions(new AuthAccountId(accountType,
            userId));
        sessions.sort(Comparator.comparingLong(RefreshSession::getCreatedAt).reversed()
            .thenComparing(RefreshSession::getSessionId));
        return sessions;
    }

    @Override
    public RefreshSession getSession(String sessionId) {
        if (StrUtil.isBlank(sessionId)) {
            return null;
        }
        RefreshSession session = sessionStore.get(sessionId);
        if (session == null) {
            return null;
        }
        if (session.getExpiresAt() <= System.currentTimeMillis()
            || !sessionStore.isSecurityVersionCurrent(session)) {
            this.revokeSession(sessionId, null);
            return null;
        }
        return session;
    }

    @Override
    public void revokeBySessionId(String sessionId) {
        if (StrUtil.isNotBlank(sessionId)) {
            this.revokeSession(sessionId, LogoutReasonEnum.KICKOUT);
        }
    }

    @Override
    public String getInvalidReason(String accessToken) {
        if (StrUtil.isBlank(accessToken)) {
            return null;
        }
        String claimedSessionId = AccessTokenClaimsReader.resolveSessionIdQuietly(accessToken);
        if (StrUtil.isBlank(claimedSessionId)) {
            return LogoutReasonEnum.LOGOUT.getMessage();
        }
        // 快路径：本地缓存命中「会话有效」，跳过回源校验；撤销经广播失效并由
        // 本地缓存 TTL 兜底，未命中一律回源全量校验，正确性不依赖缓存。
        if (accessSessionCache.isValid(claimedSessionId)) {
            return null;
        }
        RefreshSession session = sessionStore.get(claimedSessionId);
        String loginId = AccessTokenClaimsReader.resolveLoginIdQuietly(accessToken);
        boolean invalid = session == null
            || session.getExpiresAt() <= System.currentTimeMillis()
            || !sessionStore.isSecurityVersionCurrent(session)
            || !Objects.equals(accountOf(session).toLoginId(), loginId);
        if (!invalid) {
            accessSessionCache.markValid(claimedSessionId);
            return null;
        }
        // 只有会话已经失效时才读取撤销原因，健康请求不会因此多一次 Redis 往返。
        LogoutReasonEnum reason = sessionStore.getLogoutReason(claimedSessionId);
        return reason == null ? LogoutReasonEnum.LOGOUT.getMessage() : reason.getMessage();
    }

    @Override
    public void clearCookie(HttpServletResponse response) {
        requestGuard.clearCookie(response);
    }

    /**
     * 根据登录主体、客户端策略与安全版本构造新的 Refresh Session。
     *
     * @param token           新签发的 Refresh Token
     * @param principal       登录主体快照
     * @param client          客户端策略
     * @param securityVersion 新会话固化的安全版本
     * @param expiresAt       会话过期时间戳（毫秒）
     * @return 新会话
     */
    private RefreshSession newSession(IssuedToken token, RefreshSessionPrincipal principal,
        RefreshClientPolicy client, AuthSecurityVersion securityVersion, long expiresAt) {
        long now = System.currentTimeMillis();
        RefreshSession session = new RefreshSession();
        session.setSessionId(token.sessionId());
        AuthAccountId account = new AuthAccountId(principal.getAccountType(),
            principal.getUserId());
        session.setUserId(account.userId());
        session.setAccountType(account.accountType());
        session.setUsername(principal.getUsername());
        session.setNickname(principal.getNickname());
        session.setClientId(client.clientId());
        session.setClientType(client.clientType());
        session.setTenantId(principal.getTenantId());
        session.setMode(client.refreshTokenMode());
        session.setCreatedAt(now);
        session.setLastRefreshAt(now);
        session.setIp(principal.getIp());
        session.setAddress(principal.getAddress());
        session.setBrowser(principal.getBrowser());
        session.setOs(principal.getOs());
        session.setExpiresAt(expiresAt);
        session.setUserSecurityVersion(securityVersion.userVersion());
        session.setClientSecurityVersion(securityVersion.clientVersion());
        session.setTenantSecurityVersion(securityVersion.tenantVersion());
        session.setCurrentTokenFingerprint(token.fingerprint());
        return session;
    }

    /**
     * 获取仍然有效且安全版本最新的会话，失效时按无效令牌处理。
     *
     * @param sessionId Refresh Session ID
     * @return 有效会话
     */
    private RefreshSession requireActiveSession(String sessionId) {
        RefreshSession session = sessionStore.get(sessionId);
        if (session == null || session.getExpiresAt() <= System.currentTimeMillis()) {
            throw this.invalidToken();
        }
        if (!sessionStore.isSecurityVersionCurrent(session)) {
            this.revokeSessionLocked(session, LogoutReasonEnum.KICKOUT);
            throw this.invalidToken();
        }
        return session;
    }

    /**
     * 校验会话未过期且安全版本仍为最新。
     *
     * @param session 当前会话
     */
    private void requireCurrentSecurityVersion(RefreshSession session) {
        if (session.getExpiresAt() <= System.currentTimeMillis()
            || !sessionStore.isSecurityVersionCurrent(session)) {
            throw this.invalidToken();
        }
    }

    /**
     * 校验 Refresh Token 属于当前会话且命中当前代指纹。
     *
     * @param session  当前会话
     * @param rawToken 待校验的 Refresh Token
     */
    private void requireCurrentToken(RefreshSession session, String rawToken) {
        ParsedToken token = tokenCodec.parse(rawToken);
        if (!Objects.equals(session.getSessionId(), token.sessionId())
            || !tokenCodec.matches(token.fingerprint(), session.getCurrentTokenFingerprint())) {
            throw this.invalidToken();
        }
    }

    /**
     * 判断指纹是否匹配会话的当前代或上一代 Refresh Token。
     *
     * @param session     会话，可为 {@code null}
     * @param fingerprint 待判断的令牌指纹
     * @return 命中当前代或上一代返回 {@code true}
     */
    private boolean isKnownToken(RefreshSession session, String fingerprint) {
        return session != null && (tokenCodec.matches(fingerprint,
            session.getCurrentTokenFingerprint())
            || tokenCodec.matches(fingerprint, session.getPreviousTokenFingerprint()));
    }

    /**
     * 解析 Refresh Token 并返回其归属的会话 ID，无法证明持有该会话令牌时返回 {@code null}。
     *
     * @param refreshToken Refresh Token 明文
     * @return 已认证的会话 ID，无法认证返回 {@code null}
     */
    private String findAuthenticatedSessionId(String refreshToken) {
        if (StrUtil.isBlank(refreshToken)) {
            return null;
        }
        ParsedToken token;
        try {
            token = tokenCodec.parse(refreshToken);
        } catch (BusinessException e) {
            return null;
        }
        RefreshSession session = sessionStore.get(token.sessionId());
        return (this.isKnownToken(session, token.fingerprint())
            || session != null && sessionStore.getRotation(token.fingerprint()) != null)
                ? token.sessionId()
                : null;
    }

    /**
     * 在策略写锁内递增安全版本并撤销对应的会话。
     *
     * @param policyLock       策略写锁获取回调
     * @param incrementVersion 安全版本递增动作
     * @param sessionIds       待撤销会话 ID 查询回调
     */
    private void invalidateSessions(Supplier<AuthPolicyLock> policyLock,
        Runnable incrementVersion,
        Supplier<Set<String>> sessionIds) {
        this.executeWithLocks(List.of(policyLock), () -> {
            incrementVersion.run();
            this.revokeSessions(sessionIds.get(), LogoutReasonEnum.KICKOUT);
            return null;
        });
    }

    /**
     * 获取一组固定顺序的分布式锁。若处于数据库事务中，锁延迟到事务完成后释放，保证
     * 其他登录只能看到事务提交前的旧状态或提交后的新状态，不能落入中间窗口。
     *
     * @param <T>           返回结果类型
     * @param lockSuppliers 锁获取回调列表
     * @param action        锁内执行的动作
     * @return 动作执行结果
     */
    private <T> T executeWithLocks(List<Supplier<AuthPolicyLock>> lockSuppliers,
        Supplier<T> action) {
        List<AuthPolicyLock> locks = new ArrayList<>(lockSuppliers.size());
        boolean transactionManaged = false;
        try {
            for (Supplier<AuthPolicyLock> lockSupplier : lockSuppliers) {
                locks.add(lockSupplier.get());
            }
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                    throw new IllegalStateException("当前事务不支持认证策略锁同步");
                }
                TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {

                        @Override
                        public void afterCompletion(int status) {
                            releaseLocks(locks);
                        }
                    });
                transactionManaged = true;
            }
            return action.get();
        } finally {
            if (!transactionManaged) {
                this.releaseLocks(locks);
            }
        }
    }

    /**
     * 按获取的逆序释放策略锁，单个锁释放失败只记录日志。
     *
     * @param locks 已获取的策略锁列表
     */
    private void releaseLocks(List<AuthPolicyLock> locks) {
        for (int i = locks.size() - 1; i >= 0; i--) {
            try {
                locks.get(i).close();
            } catch (RuntimeException e) {
                LOGGER.warn("释放认证策略锁失败", e);
            }
        }
    }

    /**
     * 批量撤销会话并记录失效原因。
     *
     * @param sessionIds 待撤销的 Refresh Session ID
     * @param reason     客户端可见的失效原因，null 表示不记录
     */
    private void revokeSessions(Set<String> sessionIds, LogoutReasonEnum reason) {
        RuntimeException firstFailure = null;
        for (String sessionId : sessionIds) {
            try {
                this.revokeSession(sessionId, reason);
            } catch (RuntimeException e) {
                LOGGER.warn("撤销 Refresh Session [{}] 失败", sessionId, e);
                if (firstFailure == null) {
                    firstFailure = e;
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    /**
     * 加载安全版本仍有效的账号会话，并清理失效记录。
     *
     * @param account 账号标识
     * @return 仍有效的会话列表，按创建时间升序排序
     */
    private List<RefreshSession> listActiveSessions(AuthAccountId account) {
        List<RefreshSession> sessions = new ArrayList<>();
        for (String sessionId : sessionStore.findByUser(account)) {
            RefreshSession session = sessionStore.get(sessionId);
            if (session == null || !account.equals(accountOf(session))) {
                continue;
            }
            boolean expired = session.getExpiresAt() <= System.currentTimeMillis()
                || !sessionStore.isSecurityVersionCurrent(session);
            if (expired) {
                this.revokeSession(sessionId, null);
            } else {
                sessions.add(session);
            }
        }
        sessions.sort(Comparator.comparingLong(RefreshSession::getCreatedAt)
            .thenComparing(RefreshSession::getSessionId));
        return sessions;
    }

    /**
     * 根据会话所属账号类型与用户 ID 构造账号标识。
     *
     * @param session Refresh Session
     * @return 账号标识
     */
    private static AuthAccountId accountOf(RefreshSession session) {
        return new AuthAccountId(session.getAccountType(), session.getUserId());
    }

    /**
     * 为本次新登录预留一个名额，稳定淘汰创建时间最早的 Refresh Session。
     *
     * <p>被淘汰会话看到的提示由客户端配置的注销模式决定：Sa-Token 不再参与并发控制，
     * 这里必须自行把 {@code overflowLogoutMode} 落成失效原因。</p>
     *
     * @param activeSessions     当前活跃会话列表
     * @param maxLoginCount      最大登录数
     * @param overflowLogoutMode 超出登录数限制时的注销方式
     */
    private void evictOverflowSessions(List<RefreshSession> activeSessions, int maxLoginCount,
        LogoutReasonEnum overflowLogoutMode) {
        if (maxLoginCount == -1) {
            return;
        }
        if (maxLoginCount < 1) {
            throw new BusinessException("客户端最大登录数量必须为 -1 或正整数");
        }
        int overflowCount = activeSessions.size() - maxLoginCount + 1;
        if (overflowCount <= 0) {
            return;
        }
        Set<String> sessionIds = new LinkedHashSet<>();
        activeSessions.stream()
            .limit(overflowCount)
            .map(RefreshSession::getSessionId)
            .forEach(sessionIds::add);
        this.revokeSessions(sessionIds,
            overflowLogoutMode == null ? LogoutReasonEnum.REPLACED : overflowLogoutMode);
    }

    /**
     * 在会话串行锁内撤销指定会话。
     *
     * @param sessionId Refresh Session ID
     * @param reason    客户端可见的失效原因，{@code null} 表示不记录
     */
    private void revokeSession(String sessionId, LogoutReasonEnum reason) {
        try (RedisLockUtils ignored = sessionStore.lockSession(sessionId)) {
            RefreshSession session = sessionStore.get(sessionId);
            if (session != null) {
                this.revokeSessionLocked(session, reason);
            }
        }
    }

    /**
     * 在已持有会话锁的前提下删除会话、轮换快照与管理索引，并通知会话撤销。
     *
     * @param session 待撤销会话
     * @param reason  客户端可见的失效原因，{@code null} 表示不记录
     */
    private void revokeSessionLocked(RefreshSession session, LogoutReasonEnum reason) {
        String currentFingerprint = session.getCurrentTokenFingerprint();
        String previousFingerprint = session.getPreviousTokenFingerprint();
        // 先写失效原因再删会话，保证被撤销的客户端下一次请求能读到成立的原因。
        sessionStore.saveLogoutReason(session.getSessionId(), reason);
        sessionStore.delete(session.getSessionId());
        sessionStore.deleteRotation(currentFingerprint);
        sessionStore.deleteRotation(previousFingerprint);
        sessionStore.deleteLatestRotation(session.getSessionId());
        try {
            sessionStore.removeIndexes(session);
        } catch (RuntimeException e) {
            // Session 已删除；索引清理失败只会产生会自动过期的脏数据，不会让 Token 重新有效。
            LOGGER.warn("清理 Refresh Session [{}] 管理索引失败", session.getSessionId(), e);
        }
        this.notifyRevoked(session.getSessionId());
        // 清除热路径本地缓存并广播通知其他节点，撤销即时性由广播与本地 TTL 共同保证。
        accessSessionCache.invalidate(session.getSessionId());
    }

    /**
     * 逐个调用会话撤销回调；单个实现异常只记日志，不影响其余实现与撤销本身。
     *
     * @param sessionId Refresh Session ID
     */
    private void notifyRevoked(String sessionId) {
        for (AuthSessionRevocationNotifier notifier : sessionRevocationNotifiers) {
            try {
                notifier.notifyRevoked(sessionId);
            } catch (Exception e) {
                LOGGER.warn("会话撤销通知失败：sessionId={}，notifier={}", sessionId, notifier
                    .getClass().getSimpleName(), e);
            }
        }
    }

    /**
     * 登录签发失败时执行补偿性会话撤销，撤销失败只记录日志。
     *
     * @param sessionId 待撤销的 Refresh Session ID
     */
    private void revokeAfterFailure(String sessionId) {
        try {
            // 登录签发失败时客户端还没拿到任何凭证，不需要记录失效原因。
            this.revokeSession(sessionId, null);
        } catch (RuntimeException revokeException) {
            LOGGER.error("失败补偿时撤销 Refresh Session [{}] 失败", sessionId, revokeException);
        }
    }

    /**
     * 清理已签发的 Access Token，清理失败只记录日志。
     *
     * @param accessToken Access Token
     */
    private void kickoutQuietly(String accessToken) {
        try {
            StpUtil.kickoutByTokenValue(accessToken);
        } catch (RuntimeException e) {
            LOGGER.warn("刷新失败后清理 Access Token 失败", e);
        }
    }

    /**
     * 构造仅包含新 Refresh Token 密文的待恢复轮换快照。
     *
     * @param newRefreshToken 新 Refresh Token
     * @return 待恢复轮换快照
     */
    private RefreshRotationResult pendingRotation(String newRefreshToken) {
        RefreshRotationResult result = new RefreshRotationResult();
        result.setEncryptedRefreshToken(tokenCodec.encrypt(newRefreshToken));
        return result;
    }

    /**
     * 构造包含 Access Token 与 Refresh Token 密文的完整轮换快照。
     *
     * @param result       Refresh Token 签发结果
     * @param refreshToken 新 Refresh Token
     * @return 完整轮换快照
     */
    private RefreshRotationResult completedRotation(RefreshIssueResult result,
        String refreshToken) {
        RefreshRotationResult snapshot = this.pendingRotation(refreshToken);
        snapshot.setEncryptedAccessToken(tokenCodec.encrypt(result.getAccessToken()));
        snapshot.setExpiresIn(result.getExpiresIn());
        snapshot.setRefreshExpiresIn(result.getRefreshExpiresIn());
        snapshot.setTenantId(result.getTenantId());
        return snapshot;
    }

    /**
     * 判断轮换快照中的 Refresh Token 是否仍为会话当前代。
     *
     * @param session 当前会话
     * @param result  轮换快照
     * @return 仍为当前代返回 {@code true}
     */
    private boolean isCurrentRotationResult(RefreshSession session,
        RefreshRotationResult result) {
        String refreshToken = tokenCodec.decrypt(result.getEncryptedRefreshToken());
        ParsedToken parsedToken = tokenCodec.parse(refreshToken);
        return Objects.equals(session.getSessionId(), parsedToken.sessionId())
            && tokenCodec.matches(parsedToken.fingerprint(),
                session.getCurrentTokenFingerprint());
    }

    /**
     * 保存待恢复的轮换快照，供客户端用旧 Token 重试时继续同一轮换。
     *
     * @param presentedToken  客户端出示的 Refresh Token
     * @param session         当前会话
     * @param newRefreshToken 已生成但尚未完成签发的新 Refresh Token
     */
    private void preservePendingRotation(ParsedToken presentedToken, RefreshSession session,
        String newRefreshToken) {
        RefreshRotationResult pending = this.pendingRotation(newRefreshToken);
        try {
            sessionStore.saveLatestRotation(session.getSessionId(), pending,
                properties.getRotationGracePeriod());
            sessionStore.saveRotation(presentedToken.fingerprint(), pending,
                properties.getRotationPendingPeriod());
        } catch (RuntimeException persistenceException) {
            LOGGER.warn("保存 Refresh Session [{}] 待恢复轮换状态失败", session.getSessionId(),
                persistenceException);
        }
    }

    /**
     * 从完整轮换快照重放签发结果，并按 Token 模式回写 Refresh Token。
     *
     * @param snapshot 完整轮换快照
     * @param mode     Refresh Token 传递模式
     * @param response 当前响应
     * @return 重放的签发结果
     */
    private RefreshIssueResult replayRotation(RefreshRotationResult snapshot,
        RefreshTokenModeEnum mode, HttpServletResponse response) {
        String accessToken = tokenCodec.decrypt(snapshot.getEncryptedAccessToken());
        String refreshToken = tokenCodec.decrypt(snapshot.getEncryptedRefreshToken());
        RefreshIssueResult result = new RefreshIssueResult();
        result.setAccessToken(accessToken);
        result.setTokenType("Bearer");
        result.setExpiresIn(snapshot.getExpiresIn());
        result.setRefreshExpiresIn(snapshot.getRefreshExpiresIn());
        result.setTenantId(snapshot.getTenantId());
        if (RefreshTokenModeEnum.BODY.equals(mode)) {
            result.setRefreshToken(refreshToken);
        } else {
            requestGuard.writeCookie(response, refreshToken, snapshot.getRefreshExpiresIn());
        }
        requestGuard.disableCaching(response);
        return result;
    }

    /**
     * 计算会话过期时间戳，并拦截超出系统支持范围的有效期。
     *
     * @param now            当前时间戳（毫秒）
     * @param timeoutSeconds 有效期（秒）
     * @return 过期时间戳（毫秒）
     */
    private long calculateExpiresAt(long now, long timeoutSeconds) {
        if (timeoutSeconds > (Long.MAX_VALUE - now) / 1000) {
            throw new BusinessException("令牌有效期超出系统支持范围");
        }
        return now + timeoutSeconds * 1000;
    }

    /**
     * 计算给定过期时间戳剩余的有效秒数，不足一秒按一秒向上取整。
     *
     * @param expiresAt 过期时间戳（毫秒）
     * @param now       当前时间戳（毫秒）
     * @return 剩余有效秒数
     */
    private long remainingSeconds(long expiresAt, long now) {
        long remainingMillis = expiresAt - now;
        if (remainingMillis <= 0) {
            return 1;
        }
        return remainingMillis / 1000 + (remainingMillis % 1000 == 0 ? 0 : 1);
    }

    /**
     * 构造登录状态失效的未授权异常。
     *
     * @return Refresh Token 异常
     */
    private RefreshTokenException invalidToken() {
        return RefreshTokenException.unauthorized("登录状态已失效，请重新登录");
    }
}
