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

package top.continew.starter.openapi.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.StreamUtils;
import top.continew.starter.core.wrapper.RepeatReadRequestWrapper;
import top.continew.starter.openapi.audit.OpenApiSignAuditEvent;
import top.continew.starter.openapi.audit.OpenApiSignAuditSink;
import top.continew.starter.openapi.autoconfigure.OpenApiSignProperties;
import top.continew.starter.openapi.constant.OpenApiSignErrorCodes;
import top.continew.starter.openapi.context.OpenAppContext;
import top.continew.starter.openapi.context.OpenAppContextHolder;
import top.continew.starter.openapi.model.OpenApiCredential;
import top.continew.starter.openapi.protocol.ContentDigest;
import top.continew.starter.openapi.protocol.OpenApiSignProtocol;
import top.continew.starter.openapi.protocol.QueryCanonicalizer;
import top.continew.starter.openapi.protocol.SignatureVerifier;
import top.continew.starter.openapi.protocol.StringToSign;
import top.continew.starter.openapi.spi.AuthorizationChecker;
import top.continew.starter.openapi.spi.DefaultReplayGuard;
import top.continew.starter.openapi.spi.ReplayGuard;
import top.continew.starter.security.xss.autoconfigure.XssProperties;
import top.continew.starter.security.xss.filter.XssFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 开放接口验签过滤器测试：覆盖 12 个错误码出口、放行路径与过滤器协作契约
 *
 * @author Charles7c
 * @since 3.1.0
 */
class OpenApiSignFilterTest {

    /**
     * 测试密钥（与模块文档测试向量披露的字面量一致，仅用于测试）
     */
    private static final String TEST_SECRET_KEY = "{{SECRET_c0c4usr9}}";

    private static final String ACCESS_KEY = "ak_example_0001";

    private static final String HOST = "api.example.com";

    private static final String PATH = "/open/api/order/create";

    private static final String NONCE = "aB3cD5eF7gH9jK2m000000";

    private final List<OpenApiSignAuditEvent> auditEvents = new ArrayList<>();

    /**
     * 放行路径：合法签名 + 授权允许，请求进入业务链，开放应用上下文在业务内可见且结束后清理
     */
    @Test
    void validRequestShouldPassThrough() throws Exception {
        OpenApiSignFilter filter =
            newFilter(new OpenApiCredential(1001L, TEST_SECRET_KEY, false, null), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<OpenAppContext> contextInChain = new AtomicReference<>();
        AtomicReference<HttpServletRequest> requestInChain = new AtomicReference<>();
        FilterChain chain = (req, res) -> {
            contextInChain.set(OpenAppContextHolder.getContext());
            requestInChain.set((HttpServletRequest) req);
        };
        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(contextInChain.get()).isNotNull();
        assertThat(contextInChain.get().getAppId()).isEqualTo(1001L);
        assertThat(contextInChain.get().getAuthorizedApi()).isEqualTo("POST:" + PATH);
        assertThat(OpenAppContextHolder.getContext()).isNull();
        // 业务层读到的请求为可重复读包装器，且拿到同一份缓存字节
        assertThat(requestInChain.get()).isInstanceOf(RepeatReadRequestWrapper.class);
        RepeatReadRequestWrapper wrapper = (RepeatReadRequestWrapper) requestInChain.get();
        assertThat(wrapper.getCachedContent().toByteArray()).isEqualTo(body());
        // 验签读流后业务层仍可完整重读同一份 body（getInputStream 重置缓存指针）
        assertThat(StreamUtils.copyToString(wrapper.getInputStream(), StandardCharsets.UTF_8))
            .isEqualTo("{\"amount\":100,\"currency\":\"CNY\"}");
        assertThat(auditEvents).hasSize(1);
        assertThat(auditEvents.get(0).getEventType()).isEqualTo(OpenApiSignAuditEvent.SIGN_SUCCESS);
        assertThat(auditEvents.get(0).getAccessKey()).isEqualTo("ak_exa****0001");
        assertThat(auditEvents.get(0).getAppId()).isEqualTo(1001L);
    }

    /**
     * 头缺失（无 Authorization）按 E400 拒绝，业务链不被调用
     */
    @Test
    void missingAuthorizationShouldRejectWithHeaderInvalid() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.removeHeader(OpenApiSignProtocol.AUTHORIZATION_HEADER);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.SIGN_HEADER_INVALID.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 重复 Authorization 头按 E400 拒绝，不取第一个
     */
    @Test
    void duplicatedAuthorizationHeaderShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.addHeader(OpenApiSignProtocol.AUTHORIZATION_HEADER,
            "OCN1-HMAC-SHA256 Credential=x");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
    }

    /**
     * Authorization 字段格式错（键名错误）按 E400 拒绝
     */
    @Test
    void malformedAuthorizationShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.removeHeader(OpenApiSignProtocol.AUTHORIZATION_HEADER);
        request.addHeader(OpenApiSignProtocol.AUTHORIZATION_HEADER,
            "OCN1-HMAC-SHA256 Credential=" + ACCESS_KEY
                + ", SignedHeaders=host;x-ocn-content-digest, Timestamp=1730000000, Nonce=" + NONCE
                + ", Sign=broken");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
    }

    /**
     * query 携带旧协议签名公共参数按 E400 拒绝（协议混用）
     */
    @Test
    void legacySignParamInQueryShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), "sign=abc",
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
    }

    /**
     * 请求字符编码非 UTF-8 按 E400 拒绝
     */
    @Test
    void nonUtf8CharsetShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.setCharacterEncoding("GBK");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
    }

    /**
     * multipart 请求按 E415 拒绝
     */
    @Test
    void multipartRequestShouldRejectWithUnsupported() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.setContentType("multipart/form-data; boundary=----boundary");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(415);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.MULTIPART_UNSUPPORTED.getCode());
    }

    /**
     * form 表单请求按 E415 FORM_UNSUPPORTED 拒绝（容器会重新编码表单，摘要契约无法成立）
     */
    @Test
    void formRequestShouldRejectWithUnsupported() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.setContentType("application/x-www-form-urlencoded");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(415);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.FORM_UNSUPPORTED.getCode());
    }

    /**
     * body 超过大小上限按 E413 拒绝
     */
    @Test
    void oversizedBodyShouldRejectWithTooLarge() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        byte[] oversizedBody = new byte[1048577];
        MockHttpServletRequest request = signedRequest("POST", PATH, oversizedBody, null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.BODY_TOO_LARGE.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * chunked（Content-Length 缺失）body 超过上限按 E413 拒绝：有界拷贝兜底保护
     */
    @Test
    void chunkedOversizedBodyShouldRejectWithTooLarge() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        byte[] oversizedBody = new byte[1048577];
        MockHttpServletRequest original = signedRequest("POST", PATH, oversizedBody, null,
            System.currentTimeMillis() / 1000, NONCE);
        HttpServletRequest chunked = new HttpServletRequestWrapper(original) {

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(chunked, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.BODY_TOO_LARGE.getCode());
    }

    /**
     * 上游已包装为可重复读的请求复用同一实例（早返回分支），不二次包装
     */
    @Test
    void preWrappedRequestShouldBeReusedByFilter() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(original);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> requestInChain = new AtomicReference<>();
        filter.doFilter(preWrapped, response, (req, res) -> requestInChain
            .set((HttpServletRequest) req));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(requestInChain.get()).isSameAs(preWrapped);
    }

    /**
     * 上游软跳过（已知长度超过日志缓存上限）的预包装请求必须按验签上限严格重新包装，
     * 从透传流读取完整正文并通过合法摘要验签
     */
    @Test
    void preWrappedSoftSkippedRequestWithValidDigestShouldBeRewrappedAndPass() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(original, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> requestInChain = new AtomicReference<>();
        filter.doFilter(preWrapped, response, (req, res) -> requestInChain
            .set((HttpServletRequest) req));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(requestInChain.get()).isNotSameAs(preWrapped);
        RepeatReadRequestWrapper rewrapped = (RepeatReadRequestWrapper) requestInChain.get();
        assertThat(rewrapped.isBodyCached()).isTrue();
        assertThat(rewrapped.getCachedContent().toByteArray()).isEqualTo(body());
        assertThat(StreamUtils.copyToString(rewrapped.getInputStream(), StandardCharsets.UTF_8))
            .isEqualTo("{\"amount\":100,\"currency\":\"CNY\"}");
    }

    /**
     * 上游未知长度（chunked）软溢出的预包装请求必须严格重新包装，
     * 通过无损透传流读取完整正文并成功验签
     */
    @Test
    void preWrappedSoftOverflowChunkedRequestWithValidDigestShouldBeRewrappedAndPass()
        throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        HttpServletRequest chunked = new HttpServletRequestWrapper(original) {

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(chunked, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        assertThat(preWrapped.getContentAsString()).isNull();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> requestInChain = new AtomicReference<>();
        filter.doFilter(preWrapped, response, (req, res) -> requestInChain
            .set((HttpServletRequest) req));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(requestInChain.get()).isNotSameAs(preWrapped);
        RepeatReadRequestWrapper rewrapped = (RepeatReadRequestWrapper) requestInChain.get();
        assertThat(rewrapped.isBodyCached()).isTrue();
        assertThat(rewrapped.getCachedContent().toByteArray()).isEqualTo(body());
        assertThat(StreamUtils.copyToString(rewrapped.getInputStream(), StandardCharsets.UTF_8))
            .isEqualTo("{\"amount\":100,\"currency\":\"CNY\"}");
    }

    /**
     * 上游因 octet-stream 软跳过的预包装请求必须严格重新包装并成功验签
     */
    @Test
    void preWrappedSoftSkippedOctetStreamRequestWithValidDigestShouldBeRewrappedAndPass()
        throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        original.setContentType("application/octet-stream");
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(original, 1024L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> requestInChain = new AtomicReference<>();
        filter.doFilter(preWrapped, response, (req, res) -> requestInChain
            .set((HttpServletRequest) req));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(requestInChain.get()).isNotSameAs(preWrapped);
        RepeatReadRequestWrapper rewrapped = (RepeatReadRequestWrapper) requestInChain.get();
        assertThat(rewrapped.isBodyCached()).isTrue();
        assertThat(rewrapped.getCachedContent().toByteArray()).isEqualTo(body());
    }

    /**
     * 软跳过的预包装请求携带空正文摘要与签名、实际正文非空时，严格重包装后按摘要不匹配拒绝，
     * 不得复用空缓存导致空摘要绕过验签
     */
    @Test
    void preWrappedSoftSkippedRequestWithEmptyDigestAttackShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, new byte[0], null,
            System.currentTimeMillis() / 1000, NONCE);
        original.setContent(body());
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(original, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(preWrapped, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.BODY_DIGEST_MISMATCH.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 软跳过的预包装请求携带非法摘要头时拒绝
     */
    @Test
    void preWrappedSoftSkippedRequestWithInvalidDigestHeaderShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest original = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        original.removeHeader(OpenApiSignProtocol.CONTENT_DIGEST_HEADER);
        original.addHeader(OpenApiSignProtocol.CONTENT_DIGEST_HEADER,
            OpenApiSignProtocol.DIGEST_ALGORITHM_PREFIX);
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(original, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(preWrapped, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.SIGN_HEADER_INVALID.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 软跳过的未知长度预包装请求实际正文超过验签上限时，严格重包装按 E413 拒绝，
     * 不得因复用空缓存而通过长度与摘要校验
     */
    @Test
    void preWrappedSoftSkippedOversizedChunkedRequestShouldRejectWithTooLarge()
        throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest signed = signedRequest("POST", PATH, new byte[0], null,
            System.currentTimeMillis() / 1000, NONCE);
        signed.setContent(new byte[1048577]);
        HttpServletRequest chunked = new HttpServletRequestWrapper(signed) {

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        RepeatReadRequestWrapper preWrapped = new RepeatReadRequestWrapper(chunked, 10L,
            RepeatReadRequestWrapper.OverflowPolicy.PASSTHROUGH);
        assertThat(preWrapped.isBodyCached()).isFalse();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(preWrapped, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.BODY_TOO_LARGE.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * body 被篡改而摘要头未改，按 E403 BODY_DIGEST_MISMATCH 拒绝
     */
    @Test
    void tamperedBodyShouldRejectWithDigestMismatch() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        // 构造签名用原始 body，请求携带篡改后的 body，摘要头仍是原始 body 的摘要
        request
            .setContent("{\"amount\":999,\"currency\":\"CNY\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.BODY_DIGEST_MISMATCH.getCode());
    }

    /**
     * timestamp 超出窗口按 E401 SIGN_EXPIRED 拒绝
     */
    @Test
    void expiredTimestampShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000 - 1300, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.SIGN_EXPIRED.getCode());
    }

    /**
     * 同一 nonce 第二次请求按 E409 NONCE_REPLAY 拒绝，且审计记录该拒绝、业务链不被调用
     */
    @Test
    void replayedNonceShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        long timestampSeconds = System.currentTimeMillis() / 1000;
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            firstResponse,
            new MockFilterChain());
        assertThat(firstResponse.getStatus()).isEqualTo(200);

        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            secondResponse, recordingChain(chainInvoked));
        assertThat(secondResponse.getStatus()).isEqualTo(409);
        assertThat(secondResponse.getContentAsString())
            .contains(OpenApiSignErrorCodes.NONCE_REPLAY.getCode());
        assertThat(auditEvents.get(1).getEventType()).isEqualTo(OpenApiSignAuditEvent.SIGN_DENIED);
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 占位失败的请求不触发释放：同一 nonce 重放两次均拒绝，首个合法请求的占位不被误删
     */
    @Test
    void replayedNonceShouldNotReleasePlaceholder() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        long timestampSeconds = System.currentTimeMillis() / 1000;
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            firstResponse, new MockFilterChain());
        assertThat(firstResponse.getStatus()).isEqualTo(200);

        // 第二次重放按占位失败拒绝；若释放条件误判，此处会误删首个合法请求的占位
        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            secondResponse, new MockFilterChain());
        assertThat(secondResponse.getStatus()).isEqualTo(409);

        // 第三次仍拒绝，证明占位未被第二次请求删除
        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            thirdResponse, new MockFilterChain());
        assertThat(thirdResponse.getStatus()).isEqualTo(409);
        assertThat(thirdResponse.getContentAsString())
            .contains(OpenApiSignErrorCodes.NONCE_REPLAY.getCode());
    }

    /**
     * 业务链抛异常后 nonce 不被释放（同 nonce 重放仍 409），异常原样上抛不被包装为验签失败
     */
    @Test
    void businessChainExceptionShouldNotReleaseNonceNorMisattribute() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        long timestampSeconds = System.currentTimeMillis() / 1000;
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            timestampSeconds, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw new ServletException("business boom");
        })).isInstanceOf(ServletException.class)
            .hasMessage("business boom")
            .hasNoCause();

        // 业务异常未触发 nonce 释放，同一 nonce 重放仍按 409 拒绝（而非再次进入业务链）
        MockHttpServletResponse replayResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            replayResponse, new MockFilterChain());
        assertThat(replayResponse.getStatus()).isEqualTo(409);
        assertThat(replayResponse.getContentAsString())
            .contains(OpenApiSignErrorCodes.NONCE_REPLAY.getCode());
    }

    /**
     * 占位成功但后续验签失败时释放占位，同一 nonce 换正确密钥重发可最终通过
     */
    @Test
    void failedVerificationShouldReleaseNonceForRetry() throws Exception {
        DefaultReplayGuard sharedGuard = new DefaultReplayGuard();
        long timestampSeconds = System.currentTimeMillis() / 1000;
        // 服务端密钥与签名密钥不一致：占位成功后 HMAC 验算失败，catch 释放占位
        OpenApiSignFilter wrongKeyFilter =
            newFilter(new OpenApiCredential(1001L, "another-secret-key", false, null), true,
                sharedGuard);
        MockHttpServletResponse failedResponse = new MockHttpServletResponse();
        wrongKeyFilter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            failedResponse, new MockFilterChain());
        assertThat(failedResponse.getStatus()).isEqualTo(401);

        // 同一 nonce 携带正确签名重发：占位已被释放，可再次占位并通过验签
        OpenApiSignFilter correctFilter = newFilter(credential(), true, sharedGuard);
        MockHttpServletResponse retryResponse = new MockHttpServletResponse();
        correctFilter.doFilter(signedRequest("POST", PATH, body(), null, timestampSeconds, NONCE),
            retryResponse, new MockFilterChain());
        assertThat(retryResponse.getStatus()).isEqualTo(200);
    }

    /**
     * accessKey 查不到凭证按 E401 CREDENTIAL_INVALID 拒绝
     */
    @Test
    void unknownAccessKeyShouldRejectWithCredentialInvalid() throws Exception {
        OpenApiSignFilter filter = newFilter(null, true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.CREDENTIAL_INVALID.getCode());
    }

    /**
     * 凭证的应用 ID 缺失（null）按 E401 CREDENTIAL_INVALID 拒绝：授权判定拆箱前拦截，
     * 空值不流入授权判定与上下文
     */
    @Test
    void nullAppIdCredentialShouldRejectWithCredentialInvalid() throws Exception {
        OpenApiSignFilter filter =
            newFilter(new OpenApiCredential(null, TEST_SECRET_KEY, false, null), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.CREDENTIAL_INVALID.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 应用禁用按 E403 APP_DISABLED 拒绝
     */
    @Test
    void disabledAppShouldReject() throws Exception {
        OpenApiSignFilter filter =
            newFilter(new OpenApiCredential(1001L, TEST_SECRET_KEY, true, null), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.APP_DISABLED.getCode());
    }

    /**
     * 应用过期按 E403 APP_EXPIRED 拒绝
     */
    @Test
    void expiredAppShouldReject() throws Exception {
        OpenApiSignFilter filter =
            newFilter(new OpenApiCredential(1001L, TEST_SECRET_KEY, false, Instant.now()
                .minus(Duration.ofDays(1))), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.APP_EXPIRED.getCode());
    }

    /**
     * 服务端密钥与签名密钥不一致按 E401 SIGNATURE_MISMATCH 拒绝，业务链不被调用
     */
    @Test
    void wrongSignatureShouldRejectWithMismatch() throws Exception {
        OpenApiSignFilter filter =
            newFilter(new OpenApiCredential(1001L, "another-secret-key", false, null),
                true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.SIGNATURE_MISMATCH.getCode());
        assertThat(chainInvoked).isFalse();
    }

    /**
     * 接口不在应用清单按 E403 APP_NO_PERMISSION 拒绝，审计事件类型为 APP_DENIED、业务链不被调用
     */
    @Test
    void unauthorizedApiShouldRejectWithNoPermission() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), false);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.APP_NO_PERMISSION.getCode());
        assertThat(auditEvents.get(0).getEventType()).isEqualTo(OpenApiSignAuditEvent.APP_DENIED);
        assertThat(chainInvoked).isFalse();
    }

    /**
     * requestURI 含百分号编码时两条路径口径分离：待签串与审计仍按原始 requestURI 验签，
     * 授权判定与上下文按容器解码后的路由路径决策，编码差异不产生判定绕过
     */
    @Test
    void encodedRequestUriShouldUseDecodedPathForAuthorizationAndRawUriForAudit()
        throws Exception {
        String rawUri = "/open/api/%6Frder/create";
        String decodedPath = "/open/api/order/create";
        AtomicReference<String> checkedApi = new AtomicReference<>();
        OpenApiSignFilter filter = newFilter(credential(), (appId, method, path) -> {
            checkedApi.set(method + ":" + path);
            return true;
        });
        MockHttpServletRequest request = signedRequest("POST", rawUri, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.setServletPath(decodedPath);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<OpenAppContext> contextInChain = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> contextInChain
            .set(OpenAppContextHolder.getContext()));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(checkedApi.get()).isEqualTo("POST:" + decodedPath);
        assertThat(contextInChain.get().getAuthorizedApi()).isEqualTo("POST:" + decodedPath);
        assertThat(auditEvents.get(0).getPath()).isEqualTo(rawUri);
    }

    /**
     * requestURI 含路径参数（;xxx）时授权判定与上下文按容器剥离后的路由路径决策，
     * 待签串与审计仍按原始 requestURI
     */
    @Test
    void pathParameterInRequestUriShouldNotLeakIntoAuthorizationPath() throws Exception {
        String rawUri = "/open/api/order/create;v=1";
        String routedPath = "/open/api/order/create";
        AtomicReference<String> checkedApi = new AtomicReference<>();
        OpenApiSignFilter filter = newFilter(credential(), (appId, method, path) -> {
            checkedApi.set(method + ":" + path);
            return true;
        });
        MockHttpServletRequest request = signedRequest("POST", rawUri, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.setServletPath(routedPath);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(checkedApi.get()).isEqualTo("POST:" + routedPath);
        assertThat(auditEvents.get(0).getPath()).isEqualTo(rawUri);
    }

    /**
     * 摘要头缺失按 E400 拒绝
     */
    @Test
    void missingContentDigestHeaderShouldReject() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true);
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        request.removeHeader(OpenApiSignProtocol.CONTENT_DIGEST_HEADER);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
    }

    /**
     * 与 XSS 组合时验签按原始传输字节通过：body/query 含 HTML 标签样式内容不改变签名比对，
     * XSS 清洗在验签之后作用于业务层读到的内容
     */
    @Test
    void signatureShouldVerifyOriginalBytesBeforeXssSanitization() throws Exception {
        OpenApiSignFilter openApiSignFilter = newFilter(credential(), true);
        XssFilter xssFilter = new XssFilter(new XssProperties());
        byte[] bodyWithTags = "{\"note\":\"<script>alert(1)</script>\"}"
            .getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signedRequest("POST", PATH, bodyWithTags,
            "q=<b>x</b>&page=1", System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> businessBody = new AtomicReference<>();
        AtomicReference<String> businessQuery = new AtomicReference<>();
        FilterChain chain = (req, res) -> xssFilter.doFilter(req, res, (r2, s2) -> {
            HttpServletRequest xssRequest = (HttpServletRequest) r2;
            businessBody.set(StreamUtils.copyToString(xssRequest.getInputStream(),
                StandardCharsets.UTF_8));
            businessQuery.set(xssRequest.getQueryString());
        });
        openApiSignFilter.doFilter(request, response, chain);

        // 摘要与签名均按原始内容（含标签）计算，验签通过
        assertThat(response.getStatus()).isEqualTo(200);
        // 业务层读到的是 XSS 清洗后的内容，验签与清洗互不干扰
        assertThat(businessBody.get()).isEqualTo("{\"note\":\"alert(1)\"}");
        assertThat(businessQuery.get()).isEqualTo("q=x&page=1");
    }

    /**
     * 土耳其语默认 Locale 下验签不受大小写转换影响（内部一律 Locale.ROOT）
     */
    @Test
    void signatureShouldBeLocaleInsensitive() throws Exception {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            OpenApiSignFilter filter = newFilter(credential(), true);
            MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
                System.currentTimeMillis() / 1000, NONCE);
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());

            assertThat(response.getStatus()).isEqualTo(200);
        } finally {
            Locale.setDefault(original);
        }
    }

    /**
     * 审计接收方抛异常不阻断成功路径：请求照常放行进入业务链
     */
    @Test
    void auditSinkFailureShouldNotBlockSuccessPath() throws Exception {
        OpenApiSignFilter filter = newFilter(credential(), true, event -> {
            throw new IllegalStateException("sink down");
        });
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainInvoked = new AtomicBoolean();
        filter.doFilter(request, response, recordingChain(chainInvoked));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chainInvoked).isTrue();
    }

    /**
     * 审计接收方抛异常不破坏失败路径的既定结构化响应（仍按验签错误码返回，不变成容器 500）
     */
    @Test
    void auditSinkFailureShouldNotBreakErrorResponse() throws Exception {
        OpenApiSignFilter filter = newFilter(
            new OpenApiCredential(1001L, "another-secret-key", false, null), true, event -> {
                throw new IllegalStateException("sink down");
            });
        MockHttpServletRequest request = signedRequest("POST", PATH, body(), null,
            System.currentTimeMillis() / 1000, NONCE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
            .contains(OpenApiSignErrorCodes.SIGNATURE_MISMATCH.getCode());
    }

    /**
     * 自定义 ReplayGuard 接管占位与释放：失败路径释放的租约即本次占位获得的租约
     */
    @Test
    void customReplayGuardShouldBeDelegatedTo() throws Exception {
        RecordingGuard guard = new RecordingGuard();
        OpenApiSignFilter filter = newFilter(credential(), true, guard);
        MockHttpServletResponse successResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest("POST", PATH, body(), null, System.currentTimeMillis()
            / 1000, NONCE), successResponse, new MockFilterChain());
        assertThat(successResponse.getStatus()).isEqualTo(200);
        assertThat(guard.acquiredKeys).containsExactly(OpenApiSignProtocol.NONCE_KEY_PREFIX
            + ACCESS_KEY + ":" + NONCE);
        // 成功路径不释放
        assertThat(guard.releasedLeases).isEmpty();

        OpenApiSignFilter wrongKeyFilter =
            newFilter(new OpenApiCredential(1001L, "another-secret-key", false, null), true,
                guard);
        MockHttpServletResponse failedResponse = new MockHttpServletResponse();
        wrongKeyFilter.doFilter(signedRequest("POST", PATH, body(), null, System
            .currentTimeMillis() / 1000, "a1B2c3D4e5F6g7H8"), failedResponse,
            new MockFilterChain());
        assertThat(failedResponse.getStatus()).isEqualTo(401);
        // 失败路径释放的租约即本次占位获得的租约（同一实例）
        assertThat(guard.releasedLeases).hasSize(1);
        assertThat(guard.releasedLeases.get(0)).isSameAs(guard.issuedLeases.get(1));
    }

    private OpenApiCredential credential() {
        return new OpenApiCredential(1001L, TEST_SECRET_KEY, false, null);
    }

    private OpenApiSignFilter newFilter(OpenApiCredential credential,
        AuthorizationChecker authorizationChecker) {
        OpenApiSignProperties properties = new OpenApiSignProperties();
        return new OpenApiSignFilter(properties, accessKey -> Optional.ofNullable(credential),
            authorizationChecker, new DefaultReplayGuard(), auditEvents::add);
    }

    private OpenApiSignFilter newFilter(OpenApiCredential credential, boolean authorized) {
        return newFilter(credential, authorized, new DefaultReplayGuard(), auditEvents::add);
    }

    private OpenApiSignFilter newFilter(OpenApiCredential credential, boolean authorized,
        ReplayGuard replayGuard) {
        return newFilter(credential, authorized, replayGuard, auditEvents::add);
    }

    private OpenApiSignFilter newFilter(OpenApiCredential credential, boolean authorized,
        OpenApiSignAuditSink auditSink) {
        return newFilter(credential, authorized, new DefaultReplayGuard(), auditSink);
    }

    private OpenApiSignFilter newFilter(OpenApiCredential credential, boolean authorized,
        ReplayGuard replayGuard, OpenApiSignAuditSink auditSink) {
        OpenApiSignProperties properties = new OpenApiSignProperties();
        return new OpenApiSignFilter(properties, accessKey -> Optional.ofNullable(credential),
            (appId, method, path) -> authorized, replayGuard, auditSink);
    }

    /**
     * 记录业务链是否被调用的断言链（任何调用即置位标志）
     *
     * @param chainInvoked 调用标志
     * @return 断言链
     */
    private FilterChain recordingChain(AtomicBoolean chainInvoked) {
        return (req, res) -> chainInvoked.set(true);
    }

    private byte[] body() {
        return "{\"amount\":100,\"currency\":\"CNY\"}".getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 构造携带完整签名头的请求（按协议动态签名）
     *
     * @param method           HTTP 方法
     * @param uri              请求路径
     * @param body             请求体（null 视为空）
     * @param queryString      原始 query（可为 null）
     * @param timestampSeconds 签名时间戳（Unix 秒）
     * @param nonce            随机串
     * @return 携带签名头的请求对象
     */
    private MockHttpServletRequest signedRequest(String method, String uri, byte[] body,
        String queryString,
        long timestampSeconds, String nonce) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setMethod(method);
        request.setRequestURI(uri);
        // 模拟容器已解码的路由路径（默认为未编码 uri，编码场景由用例覆写为解码值）
        request.setServletPath(uri);
        if (queryString != null) {
            request.setQueryString(queryString);
        }
        request.setContentType("application/json");
        byte[] bodyBytes = body == null ? new byte[0] : body;
        request.setContent(bodyBytes);
        String digest = ContentDigest.sha256Hex(bodyBytes);
        request.addHeader(OpenApiSignProtocol.HOST_HEADER, HOST);
        request.addHeader(OpenApiSignProtocol.CONTENT_DIGEST_HEADER,
            OpenApiSignProtocol.DIGEST_ALGORITHM_PREFIX
                + digest);
        String stringToSign = StringToSign.build(method, uri, canonicalQuery(queryString), HOST,
            OpenApiSignProtocol.DIGEST_ALGORITHM_PREFIX + digest, String.valueOf(timestampSeconds),
            nonce);
        String signature =
            HexFormat.of().formatHex(SignatureVerifier.hmacSha256(TEST_SECRET_KEY, stringToSign));
        request.addHeader(OpenApiSignProtocol.AUTHORIZATION_HEADER,
            "OCN1-HMAC-SHA256 Credential=" + ACCESS_KEY
                + ", SignedHeaders=" + OpenApiSignProtocol.SIGNED_HEADERS + ", Timestamp="
                + timestampSeconds
                + ", Nonce=" + nonce + ", Signature=" + signature);
        return request;
    }

    /**
     * 计算规范化 query；含旧协议公共参数等非法 query 时以空串签名（服务端会在规范化步骤先拒绝）
     *
     * @param queryString 原始 query
     * @return 规范化 query
     */
    private String canonicalQuery(String queryString) {
        try {
            return QueryCanonicalizer.canonicalize(queryString);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 记录型 ReplayGuard：固定占位成功并记录占位键、签发租约与释放调用
     */
    private static final class RecordingGuard implements ReplayGuard {

        private final List<String> acquiredKeys = new ArrayList<>();

        private final List<Lease> issuedLeases = new ArrayList<>();

        private final List<Lease> releasedLeases = new ArrayList<>();

        @Override
        public Lease tryAcquire(String nonceKey, Duration ttl) {
            acquiredKeys.add(nonceKey);
            Lease lease = new Lease() {
            };
            issuedLeases.add(lease);
            return lease;
        }

        @Override
        public boolean release(Lease lease) {
            releasedLeases.add(lease);
            return true;
        }
    }
}
