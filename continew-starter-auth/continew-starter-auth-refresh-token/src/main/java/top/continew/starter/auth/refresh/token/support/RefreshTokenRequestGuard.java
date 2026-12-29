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

package top.continew.starter.auth.refresh.token.support;

import cn.hutool.core.util.StrUtil;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import top.continew.starter.auth.refresh.token.autoconfigure.RefreshTokenProperties;
import top.continew.starter.auth.refresh.token.enums.RefreshTokenModeEnum;
import top.continew.starter.auth.refresh.token.exception.RefreshTokenException;
import top.continew.starter.auth.refresh.token.model.RefreshSession;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Refresh Token HTTP 请求守卫。
 *
 * <p>集中负责 Cookie/BODY 传输边界、Cookie 来源校验、刷新限流和禁止缓存响应，
 * 避免这些安全规则散落在令牌轮换流程中。</p>
 *
 * @author luoqiz
 * @since 2.17.0
 */
public class RefreshTokenRequestGuard {

    private static final String RATE_LIMIT_PREFIX = "AUTH:REFRESH:V1:RATE_LIMIT:";
    private static final String UNKNOWN_CLIENT = "unknown";
    private static final String HTTPS = "https";
    private static final String HTTP = "http";

    private final RefreshTokenProperties properties;
    private final RefreshTokenCodec tokenCodec;
    private final RefreshSessionStore sessionStore;
    private final List<Pattern> cookieAllowedOriginMatchers;

    /**
     * 创建 Refresh Token HTTP 请求守卫，并预编译 Cookie 来源白名单匹配器。
     *
     * @param properties   Refresh Token 配置
     * @param tokenCodec   Refresh Token 编解码器
     * @param sessionStore Refresh Session 存储
     */
    public RefreshTokenRequestGuard(RefreshTokenProperties properties, RefreshTokenCodec tokenCodec,
        RefreshSessionStore sessionStore) {
        this.properties = properties;
        this.tokenCodec = tokenCodec;
        this.sessionStore = sessionStore;
        this.cookieAllowedOriginMatchers = properties.getCookieAllowedOrigins().stream()
            .map(this::compileAllowedOriginMatcher)
            .toList();
    }

    /**
     * 从 Cookie 或 BODY 中读取 Refresh Token；同时出现两种来源时拒绝请求。
     *
     * @param bodyRefreshToken BODY 模式提交的明文 Refresh Token，可为空
     * @param request          当前请求，用于读取 Cookie
     * @return 提取到的明文 Refresh Token，两种来源均不存在时返回 {@code null}
     */
    public String resolve(String bodyRefreshToken, HttpServletRequest request) {
        String bodyToken = StrUtil.trim(bodyRefreshToken);
        String cookieToken = this.readCookie(request);
        if (StrUtil.isNotBlank(bodyToken) && StrUtil.isNotBlank(cookieToken)) {
            throw RefreshTokenException.forbidden("Refresh Token 来源冲突，请重新登录");
        }
        return StrUtil.isNotBlank(bodyToken) ? bodyToken : cookieToken;
    }

    /**
     * 在解析不可信 Token 之前按客户端地址执行刷新限流。
     *
     * @param request 当前请求
     */
    public void checkRequestRateLimit(HttpServletRequest request) {
        int ipLimit = properties.getIpRateLimit();
        if (ipLimit <= 0) {
            return;
        }
        String clientIp = request == null ? UNKNOWN_CLIENT : this.resolveClientIp(request);
        clientIp = StrUtil.blankToDefault(clientIp, UNKNOWN_CLIENT);
        this.requireRateLimit("IP:" + tokenCodec.fingerprint(clientIp), ipLimit);
    }

    /**
     * 对真正产生新令牌的一次 Session 轮换执行限流；0 表示交由网关限流。
     *
     * @param sessionId 会话 ID
     */
    public void checkSessionRateLimit(String sessionId) {
        int sessionLimit = properties.getSessionRateLimit();
        if (sessionLimit <= 0) {
            return;
        }
        this.requireRateLimit("SESSION:" + sessionId, sessionLimit,
            Duration.ofSeconds(properties.getSessionRateLimitPeriod()));
    }

    /**
     * 校验已识别 Refresh Session 的令牌传输方式和 Cookie 请求来源。
     *
     * @param rawRefreshToken 客户端提交的明文 Refresh Token
     * @param request         当前请求
     */
    public void validateRequest(String rawRefreshToken, HttpServletRequest request) {
        if (StrUtil.isBlank(rawRefreshToken) || request == null) {
            return;
        }
        RefreshTokenCodec.ParsedToken token = tokenCodec.parse(rawRefreshToken);
        RefreshSession session = sessionStore.get(token.sessionId());
        // 已轮换多次的旧 Token 可能不再是 current/previous，但仍可在极短宽限期内命中
        // 幂等快照。此类请求同样必须执行 Cookie 来源校验，不能因走重放快照而绕过 CSRF。
        if (session == null || !this.isKnownToken(session, token.fingerprint())
            && sessionStore.getRotation(token.fingerprint()) == null) {
            return;
        }
        String cookieToken = this.readCookie(request);
        if (RefreshTokenModeEnum.COOKIE.equals(session.getMode())) {
            if (!Objects.equals(rawRefreshToken, cookieToken) || !this.isTrustedOrigin(request)) {
                throw RefreshTokenException.forbidden("请求来源不合法，请重新登录");
            }
            return;
        }
        if (StrUtil.isNotBlank(cookieToken)) {
            throw RefreshTokenException.forbidden("Refresh Token 传输方式不合法，请重新登录");
        }
    }

    /**
     * 请求携带 Refresh Token Cookie 时，在解析 Cookie 前校验请求来源。
     *
     * @param request 当前请求
     */
    public void validateCookieOrigin(HttpServletRequest request) {
        if (this.hasRefreshTokenCookie(request) && !this.isTrustedOrigin(request)) {
            throw RefreshTokenException.forbidden("请求来源不合法，请重新登录");
        }
    }

    /**
     * 写入浏览器 HttpOnly Refresh Token Cookie。
     *
     * @param response   当前响应
     * @param rawToken   明文 Refresh Token
     * @param ttlSeconds Cookie 有效期（秒）
     */
    public void writeCookie(HttpServletResponse response, String rawToken, long ttlSeconds) {
        ResponseCookie cookie = ResponseCookie.from(properties.getCookieName(), rawToken)
            .httpOnly(true)
            .secure(properties.isCookieSecure())
            .sameSite(properties.getCookieSameSite())
            .path(properties.getCookiePath())
            .maxAge(Duration.ofSeconds(ttlSeconds))
            .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /**
     * 清理浏览器 Refresh Token Cookie。
     *
     * @param response 当前响应
     */
    public void clearCookie(HttpServletResponse response) {
        this.disableCaching(response);
        ResponseCookie cookie = ResponseCookie.from(properties.getCookieName(), "")
            .httpOnly(true)
            .secure(properties.isCookieSecure())
            .sameSite(properties.getCookieSameSite())
            .path(properties.getCookiePath())
            .maxAge(Duration.ZERO)
            .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /**
     * 禁止浏览器和中间代理缓存认证响应。
     *
     * @param response 当前响应
     */
    public void disableCaching(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
    }

    /**
     * 读取请求中指定名称的 Refresh Token Cookie，出现多个同名 Cookie 时拒绝请求。
     *
     * @param request 当前请求
     * @return Cookie 值，不存在返回 {@code null}
     */
    private String readCookie(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        String value = null;
        for (Cookie cookie : request.getCookies()) {
            if (!properties.getCookieName().equals(cookie.getName())) {
                continue;
            }
            if (value != null) {
                throw RefreshTokenException.forbidden("Refresh Token Cookie 重复，请重新登录");
            }
            value = cookie.getValue();
        }
        return value;
    }

    /**
     * 判断请求是否携带 Refresh Token Cookie。
     *
     * @param request 当前请求
     * @return 携带 Refresh Token Cookie 返回 {@code true}
     */
    private boolean hasRefreshTokenCookie(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) {
            return false;
        }
        for (Cookie cookie : request.getCookies()) {
            if (properties.getCookieName().equals(cookie.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断指纹是否匹配会话的当前代或上一代 Refresh Token。
     *
     * @param session     会话
     * @param fingerprint 待判断的令牌指纹
     * @return 命中当前代或上一代返回 {@code true}
     */
    private boolean isKnownToken(RefreshSession session, String fingerprint) {
        return tokenCodec.matches(fingerprint, session.getCurrentTokenFingerprint())
            || tokenCodec.matches(fingerprint, session.getPreviousTokenFingerprint());
    }

    /**
     * 使用 IP 限流窗口执行限流校验。
     *
     * @param keySuffix 限流键后缀
     * @param limit     窗口内允许的最大请求数
     */
    private void requireRateLimit(String keySuffix, int limit) {
        this.requireRateLimit(keySuffix, limit,
            Duration.ofSeconds(properties.getIpRateLimitPeriod()));
    }

    /**
     * 在指定窗口内执行限流校验，超过允许次数时抛出刷新过于频繁异常。
     *
     * @param keySuffix 限流键后缀
     * @param limit     窗口内允许的最大请求数
     * @param period    限流窗口
     */
    private void requireRateLimit(String keySuffix, int limit, Duration period) {
        boolean allowed = sessionStore.tryAcquireRateLimit(RATE_LIMIT_PREFIX + keySuffix, limit,
            period);
        if (!allowed) {
            throw RefreshTokenException.tooManyRequests("刷新请求过于频繁，请稍后重试");
        }
    }

    /**
     * 校验请求来源是否可信，优先使用 Origin 头，缺失时回退到 Referer 头。
     *
     * @param request 当前请求
     * @return 来源可信返回 {@code true}
     */
    private boolean isTrustedOrigin(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (StrUtil.isNotBlank(origin)) {
            return this.isAllowedOrigin(origin, request);
        }
        String referer = request.getHeader(HttpHeaders.REFERER);
        if (StrUtil.isBlank(referer)) {
            return false;
        }
        try {
            URI refererUri = URI.create(referer);
            String scheme = refererUri.getScheme();
            String host = refererUri.getHost();
            if (StrUtil.isBlank(scheme) || StrUtil.isBlank(host)
                || !HTTP.equalsIgnoreCase(scheme) && !HTTPS.equalsIgnoreCase(scheme)) {
                return false;
            }
            int port = refererUri.getPort();
            String refererOrigin = scheme + "://" + host + (port < 0 ? "" : ":" + port);
            return this.isAllowedOrigin(refererOrigin, request);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 解析客户端 IP，仅当直连地址属于受信任代理时按配置跳数从 X-Forwarded-For 取值。
     *
     * @param request 当前请求
     * @return 客户端 IP，无法解析时返回 {@code unknown}
     */
    private String resolveClientIp(HttpServletRequest request) {
        String remoteAddress = StrUtil.blankToDefault(request.getRemoteAddr(), UNKNOWN_CLIENT);
        int trustedProxyHops = properties.getTrustedProxyHops();
        if (trustedProxyHops <= 0
            || !properties.getTrustedProxyAddresses().contains(remoteAddress)) {
            return remoteAddress;
        }
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (StrUtil.isBlank(forwardedFor)) {
            return remoteAddress;
        }
        List<String> addresses = StrUtil.splitTrim(forwardedFor, ',')
            .stream()
            .filter(StrUtil::isNotBlank)
            .toList();
        int clientIndex = addresses.size() - trustedProxyHops;
        return clientIndex < 0 ? remoteAddress : addresses.get(clientIndex);
    }

    /**
     * 判断来源是否命中配置白名单或与当前请求同源。
     *
     * @param origin  待校验来源
     * @param request 当前请求
     * @return 允许访问返回 {@code true}
     */
    private boolean isAllowedOrigin(String origin, HttpServletRequest request) {
        URI originUri = this.parseOrigin(origin);
        if (originUri == null) {
            return false;
        }
        String normalizedOrigin = this.normalizeOrigin(originUri);
        if (cookieAllowedOriginMatchers.stream()
            .anyMatch(pattern -> pattern.matcher(normalizedOrigin).matches())) {
            return true;
        }
        return request.getScheme().equalsIgnoreCase(originUri.getScheme())
            && request.getServerName().equalsIgnoreCase(originUri.getHost())
            && this.normalizePort(request.getScheme(), request.getServerPort()) == this
                .normalizePort(originUri.getScheme(), originUri.getPort());
    }

    /**
     * 将来源字符串解析为 URI，非法来源返回 {@code null}。
     *
     * @param value 来源字符串
     * @return 来源 URI，非法来源返回 {@code null}
     */
    private URI parseOrigin(String value) {
        // 与配置属性的来源白名单校验共用同一份语义，避免两份校验漂移。
        if (StrUtil.isBlank(value) || !OriginUtils.isValidOrigin(value)) {
            return null;
        }
        try {
            return URI.create(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 将配置的允许来源编译为大小写不敏感匹配器，含通配符时按单级子域规则展开。
     *
     * @param allowedOrigin 配置的允许来源
     * @return 来源匹配器
     */
    private Pattern compileAllowedOriginMatcher(String allowedOrigin) {
        URI allowedUri = this.parseOrigin(allowedOrigin);
        if (allowedUri != null) {
            return Pattern.compile(Pattern.quote(this.normalizeOrigin(allowedUri)),
                Pattern.CASE_INSENSITIVE);
        }
        int wildcardIndex = allowedOrigin.indexOf('*');
        String expression = Pattern.quote(allowedOrigin.substring(0, wildcardIndex))
            + "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
            + Pattern.quote(allowedOrigin.substring(wildcardIndex + 1));
        return Pattern.compile(expression, Pattern.CASE_INSENSITIVE);
    }

    /**
     * 规范化来源格式为协议、主机与端口，省略协议默认端口。
     *
     * @param uri 来源 URI
     * @return 规范化后的来源
     */
    private String normalizeOrigin(URI uri) {
        String scheme = uri.getScheme();
        int port = this.normalizePort(scheme, uri.getPort());
        boolean defaultPort = HTTPS.equalsIgnoreCase(scheme) ? port == 443 : port == 80;
        return scheme + "://" + uri.getHost() + (defaultPort ? "" : ":" + port);
    }

    /**
     * 将缺省端口按协议替换为 80 或 443。
     *
     * @param scheme 协议
     * @param port   端口，小于 0 表示未指定
     * @return 规范化后的端口
     */
    private int normalizePort(String scheme, int port) {
        if (port >= 0) {
            return port;
        }
        return HTTPS.equalsIgnoreCase(scheme) ? 443 : 80;
    }
}
