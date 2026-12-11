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

package top.continew.starter.core.wrapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Servlet 响应体日志字符集与缓存行为测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class RepeatReadResponseWrapperCharsetTest {

    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @ParameterizedTest
    @DisplayName("读取字节流日志时仅对未声明字符集的 JSON 使用 UTF-8")
    @CsvSource(textBlock = """
        application/json, UTF-8, 第三方平台无效
        Application/Vnd.Example+JSON; profile="example;charset=ISO-8859-1", UTF-8, 正常中文
        application/json;charset=UTF-16BE, UTF-16BE, 第三方平台无效
        application/problem+json;CHARSET="GB18030", GB18030, 正常中文
        text/plain, ISO-8859-1, café
        text/example+json, ISO-8859-1, café
        application/json-seq, ISO-8859-1, café
        application/*+json, ISO-8859-1, café
        invalid-type, ISO-8859-1, café
        , ISO-8859-1, café
        """)
    void shouldDecodeCachedResponseBytes(String contentType, String charset, String message)
        throws IOException {
        RepeatReadResponseWrapper wrapper = wrapResponse(contentType);
        String body = "{\"msg\":\"" + message + "\"}";
        byte[] bytes = body.getBytes(Charset.forName(charset));
        wrapper.getOutputStream().write(bytes);

        assertThat(wrapper.getResponseContent()).isEqualTo(body);
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE)).isEqualTo(contentType);
    }

    @Test
    @DisplayName("通过 Writer 输出的 JSON 保留响应字符集")
    void shouldKeepWriterEncodingForJson() throws IOException {
        RepeatReadResponseWrapper wrapper = wrapResponse(MediaType.APPLICATION_JSON_VALUE);
        String body = "{\"msg\":\"café\"}";
        wrapper.getWriter().print(body);

        assertThat(wrapper.getResponseContent()).isEqualTo(body);
        assertThat(response.getContentAsByteArray())
            .isEqualTo(body.getBytes(StandardCharsets.ISO_8859_1));
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE))
            .isEqualTo(MediaType.APPLICATION_JSON_VALUE);
    }

    @Test
    @DisplayName("包装前已声明 SSE 的响应直接发送字节，不缓存正文")
    void shouldLeavePredeclaredStreamingResponseUncached() throws IOException {
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        byte[] bytes = "data: 消息\n\n".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(bytes);

        assertThat(wrapper.isStreamingResponse()).isTrue();
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE))
            .isEqualTo(MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    @Test
    @DisplayName("包装后通过 setContentType 或 setHeader 声明 SSE 时动态跳过缓存")
    void shouldSkipCacheWhenStreamingContentTypeSetAfterConstruction() throws IOException {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.setHeader(HttpHeaders.CONTENT_TYPE, "TEXT/EVENT-STREAM; charset=UTF-8");
        byte[] bytes = "data: event\n\n".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(bytes);

        assertThat(wrapper.isStreamingResponse()).isTrue();
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
    }

    @ParameterizedTest
    @DisplayName("二进制媒体类型不缓存响应正文")
    @ValueSource(strings = {"application/octet-stream", "IMAGE/PNG", "video/mp4",
        "application/pdf", "application/zip",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"})
    void shouldSkipCacheForBinaryMediaTypes(String contentType) throws IOException {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.setContentType(contentType);
        byte[] payload = "binary-payload".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(payload);

        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
    }

    @Test
    @DisplayName("Content-Disposition 仅在 disposition-type 为 attachment 时跳过缓存")
    void shouldSkipCacheOnlyForAttachmentDisposition() throws IOException {
        RepeatReadResponseWrapper attachmentWrapper = new RepeatReadResponseWrapper(response);
        attachmentWrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        attachmentWrapper.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=data.json");
        attachmentWrapper.getOutputStream().write("{\"k\":1}".getBytes(StandardCharsets.UTF_8));
        assertThat(attachmentWrapper.getResponseContent()).isNull();

        MockHttpServletResponse inlineResp = new MockHttpServletResponse();
        RepeatReadResponseWrapper inlineWrapper = new RepeatReadResponseWrapper(inlineResp);
        inlineWrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        inlineWrapper.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "inline; filename=attachment.json");
        inlineWrapper.getOutputStream().write("{\"k\":2}".getBytes(StandardCharsets.UTF_8));
        assertThat(inlineWrapper.getResponseContent()).isEqualTo("{\"k\":2}");
    }

    @Test
    @DisplayName("响应体超过最大缓存字节数后丢弃缓存但完整写出原始响应")
    void shouldDropCacheWhenResponseExceedsMaxCacheBytes() throws IOException {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 8);
        wrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        byte[] part1 = "12345".getBytes(StandardCharsets.UTF_8);
        byte[] part2 = "67890".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(part1);
        wrapper.getOutputStream().write(part2);

        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsString()).isEqualTo("1234567890");
    }

    @Test
    @DisplayName("通过 Writer 写入超限时 flush 后正确丢弃缓存")
    void shouldDropCacheWhenWriterExceedsMaxCacheBytes() throws IOException {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 5);
        wrapper.setContentType(MediaType.TEXT_PLAIN_VALUE);
        wrapper.getWriter().print("123456789");

        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsString()).isEqualTo("123456789");
    }

    @Test
    @DisplayName("正常空响应返回空串，maxCacheBytes=0 返回 null，负数抛出异常")
    void shouldHandleEmptyResponseAndMaxCacheBounds() {
        RepeatReadResponseWrapper emptyWrapper = new RepeatReadResponseWrapper(response);
        assertThat(emptyWrapper.getResponseContent()).isEmpty();

        RepeatReadResponseWrapper disabledWrapper = new RepeatReadResponseWrapper(response, 0);
        assertThat(disabledWrapper.getResponseContent()).isNull();

        assertThatThrownBy(() -> new RepeatReadResponseWrapper(response, -1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("resetBuffer 与 reset 清理既有缓存并恢复可缓存状态")
    void shouldClearCacheOnResetBufferAndReset() throws IOException {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 8);
        wrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        wrapper.getOutputStream().write("1234567890".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isNull();

        wrapper.resetBuffer();
        wrapper.getOutputStream().write("{\"e\":1}".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isEqualTo("{\"e\":1}");

        wrapper.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=a.txt");
        assertThat(wrapper.getResponseContent()).isNull();

        wrapper.reset();
        wrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        wrapper.getWriter().print("{\"ok\":1}");
        assertThat(wrapper.getResponseContent()).isEqualTo("{\"ok\":1}");
    }

    @Test
    @DisplayName("非法字符集名称回退到 UTF-8 而不抛出异常")
    void shouldFallbackToUtf8OnInvalidCharset() throws IOException {
        response.setCharacterEncoding("bad charset!");
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.getOutputStream().write("正常中文".getBytes(StandardCharsets.UTF_8));

        assertThat(wrapper.getResponseContent()).isEqualTo("正常中文");
    }

    @Test
    @DisplayName("getWriter 后再修改响应字符集不影响已锁定写入器的缓存解码")
    void shouldUseLockedWriterCharsetWhenEncodingChangesAfterGetWriter() throws IOException {
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.getWriter().print("中文内容");
        wrapper.setCharacterEncoding(StandardCharsets.ISO_8859_1.name());

        assertThat(wrapper.getResponseContent()).isEqualTo("中文内容");
    }

    private RepeatReadResponseWrapper wrapResponse(String contentType) {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.setContentType(contentType);
        // MockHttpServletResponse 为 JSON 默认选择 UTF-8；Tomcat 未收到显式字符集时返回 ISO-8859-1。
        response.setDefaultCharacterEncoding(StandardCharsets.ISO_8859_1.name());
        return wrapper;
    }
}
