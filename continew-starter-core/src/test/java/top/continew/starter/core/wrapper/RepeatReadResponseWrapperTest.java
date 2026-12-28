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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 可重复读响应包装器的有界缓存、跳过策略与 Servlet 流语义测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class RepeatReadResponseWrapperTest {

    @Test
    @DisplayName("默认上限常量为 1 MB，负数上限拒绝，单参构造保持无界缓存")
    void defaultLimitAndUnboundedSingleArgShouldBeCompatible() throws Exception {
        int defaultMaxCacheBytes = RepeatReadResponseWrapper.DEFAULT_MAX_CACHE_BYTES;
        assertThat(defaultMaxCacheBytes).isEqualTo(1024 * 1024);
        MockHttpServletResponse negativeResponse = new MockHttpServletResponse();
        assertThatThrownBy(() -> new RepeatReadResponseWrapper(negativeResponse, -1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadResponseWrapper(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RepeatReadResponseWrapper(null, 1024))
            .isInstanceOf(IllegalArgumentException.class);

        byte[] payload = new byte[1024 * 1024 + 16];
        Arrays.fill(payload, (byte) 'a');
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.getOutputStream().write(payload);

        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
        assertThat(wrapper.getResponseContent()).hasSize(payload.length);
    }

    @Test
    @DisplayName("上限为 0 时禁用缓存，原始流仍完整输出")
    void zeroLimitShouldDisableCaching() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 0);
        wrapper.setContentType("application/json");
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(payload);

        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
        assertThat(wrapper.getResponseContent()).isNull();

        MockHttpServletResponse writerResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper writerWrapper = new RepeatReadResponseWrapper(writerResponse, 0);
        writerWrapper.setContentType("application/json");
        writerWrapper.getWriter().print("{\"ok\":true}");
        writerWrapper.flushBuffer();

        assertThat(writerResponse.getContentAsByteArray()).isEqualTo(payload);
        assertThat(writerWrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("达到上限可缓存，超限后丢弃缓存但不截断原始输出")
    void overflowShouldDropCacheAndKeepOriginalOutput() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 10);
        wrapper.setContentType("application/json");

        wrapper.getOutputStream().write("0123456789".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isEqualTo("0123456789");
        assertThat(response.getContentAsByteArray()).hasSize(10);

        wrapper.getOutputStream().write("x".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray())
            .isEqualTo("0123456789x".getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/event-stream", "text/event-stream; charset=UTF-8",
        "image/png", "video/mp4", "audio/mpeg", "application/octet-stream", "application/pdf",
        "application/zip", "application/gzip", "application/x-tar", "application/msword",
        "font/woff2",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"})
    @DisplayName("流式与二进制响应跳过缓存并完整输出原始内容")
    void streamingAndBinaryContentTypesShouldSkipCache(String contentType) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType(contentType);
        byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(payload);

        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
        assertThat(wrapper.getResponseContent()).isNull();
        if (contentType.startsWith("text/event-stream")) {
            assertThat(wrapper.isStreamingResponse()).isTrue();
        }
    }

    @Test
    @DisplayName("包装前已声明二进制或附件响应时不缓存")
    void predeclaredBinaryOrAttachmentShouldSkipCache() throws Exception {
        MockHttpServletResponse binaryResponse = new MockHttpServletResponse();
        binaryResponse.setContentType("image/png");
        RepeatReadResponseWrapper binaryWrapper =
            new RepeatReadResponseWrapper(binaryResponse, 1024);
        byte[] payload = "binary".getBytes(StandardCharsets.UTF_8);
        binaryWrapper.getOutputStream().write(payload);
        assertThat(binaryResponse.getContentAsByteArray()).isEqualTo(payload);
        assertThat(binaryWrapper.getResponseContent()).isNull();

        MockHttpServletResponse attachmentResponse = new MockHttpServletResponse();
        attachmentResponse.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"report.json\"");
        RepeatReadResponseWrapper attachmentWrapper =
            new RepeatReadResponseWrapper(attachmentResponse, 1024);
        attachmentWrapper.getOutputStream().write(payload);
        assertThat(attachmentResponse.getContentAsByteArray()).isEqualTo(payload);
        assertThat(attachmentWrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("动态设置 Content-Type 或 Content-Disposition 时切换跳过策略")
    void dynamicHeadersShouldSwitchSkipStrategy() throws Exception {
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);

        MockHttpServletResponse binaryResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper binaryWrapper =
            new RepeatReadResponseWrapper(binaryResponse, 1024);
        binaryWrapper.setContentType("application/json");
        binaryWrapper.setHeader(HttpHeaders.CONTENT_TYPE, "image/png");
        binaryWrapper.getOutputStream().write(payload);
        assertThat(binaryResponse.getContentAsByteArray()).isEqualTo(payload);
        assertThat(binaryWrapper.getResponseContent()).isNull();

        MockHttpServletResponse streamingResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper streamingWrapper =
            new RepeatReadResponseWrapper(streamingResponse, 1024);
        streamingWrapper.setHeader(HttpHeaders.CONTENT_TYPE, "application/json");
        streamingWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "text/event-stream");
        assertThat(streamingWrapper.isStreamingResponse()).isTrue();
        streamingWrapper.getOutputStream().write(payload);
        assertThat(streamingWrapper.getResponseContent()).isNull();

        MockHttpServletResponse attachmentResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper attachmentWrapper =
            new RepeatReadResponseWrapper(attachmentResponse, 1024);
        attachmentWrapper.setContentType("application/json");
        attachmentWrapper.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"report.json\"");
        attachmentWrapper.getOutputStream().write(payload);
        assertThat(attachmentResponse.getContentAsByteArray()).isEqualTo(payload);
        assertThat(attachmentWrapper.getResponseContent()).isNull();

        MockHttpServletResponse addedAttachmentResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper addedAttachmentWrapper =
            new RepeatReadResponseWrapper(addedAttachmentResponse, 1024);
        addedAttachmentWrapper.setContentType("application/json");
        addedAttachmentWrapper.addHeader(HttpHeaders.CONTENT_DISPOSITION,
            "ATTACHMENT; filename=\"report.json\"");
        addedAttachmentWrapper.getOutputStream().write(payload);
        assertThat(addedAttachmentWrapper.getResponseContent()).isNull();

        MockHttpServletResponse inlineResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper inlineWrapper =
            new RepeatReadResponseWrapper(inlineResponse, 1024);
        inlineWrapper.setContentType("application/json");
        inlineWrapper.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "inline; filename=\"report.json\"");
        inlineWrapper.getOutputStream().write(payload);
        assertThat(inlineWrapper.getResponseContent()).isEqualTo("{\"ok\":true}");

        MockHttpServletResponse appendedBinaryResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper appendedBinaryWrapper =
            new RepeatReadResponseWrapper(appendedBinaryResponse, 1024);
        appendedBinaryWrapper.setContentType("application/json");
        appendedBinaryWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "image/png");
        appendedBinaryWrapper.getOutputStream().write(payload);
        assertThat(appendedBinaryWrapper.getResponseContent()).isNull();

        MockHttpServletResponse appendedInlineResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper appendedInlineWrapper =
            new RepeatReadResponseWrapper(appendedInlineResponse, 1024);
        appendedInlineWrapper.setContentType("application/json");
        appendedInlineWrapper.addHeader(HttpHeaders.CONTENT_DISPOSITION,
            "inline; filename=\"report.json\"");
        appendedInlineWrapper.getOutputStream().write(payload);
        assertThat(appendedInlineWrapper.getResponseContent()).isEqualTo("{\"ok\":true}");
    }

    @Test
    @DisplayName("多值组合 Content-Type 按逗号拆分逐项判定，不丢失 SSE 与二进制标志")
    void combinedContentTypeHeadersShouldKeepSkipFlags() throws Exception {
        MockHttpServletResponse streamingResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper streamingWrapper =
            new RepeatReadResponseWrapper(streamingResponse, 1024);
        streamingWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "text/event-stream");
        streamingWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "application/json");
        assertThat(streamingWrapper.isStreamingResponse()).isTrue();
        streamingWrapper.getOutputStream().write("data: ok\n\n".getBytes(StandardCharsets.UTF_8));
        assertThat(streamingWrapper.getResponseContent()).isNull();

        MockHttpServletResponse binaryResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper binaryWrapper =
            new RepeatReadResponseWrapper(binaryResponse, 1024);
        binaryWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "application/json");
        binaryWrapper.addHeader(HttpHeaders.CONTENT_TYPE, "image/png");
        binaryWrapper.getOutputStream().write("png".getBytes(StandardCharsets.UTF_8));
        assertThat(binaryWrapper.getResponseContent()).isNull();

        MockHttpServletResponse combinedResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper combinedWrapper =
            new RepeatReadResponseWrapper(combinedResponse, 1024);
        combinedWrapper.setHeader(HttpHeaders.CONTENT_TYPE,
            "application/json, text/event-stream; charset=UTF-8");
        assertThat(combinedWrapper.isStreamingResponse()).isTrue();
        combinedWrapper.getOutputStream().write("data: ok\n\n".getBytes(StandardCharsets.UTF_8));
        assertThat(combinedWrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("reset 与 resetBuffer 后旧输出流与 Writer 的写入被忽略")
    void staleStreamsShouldNotWriteAfterReset() throws Exception {
        MockHttpServletResponse resetResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper resetWrapper = new RepeatReadResponseWrapper(resetResponse, 1024);
        resetWrapper.setContentType("application/json");
        ServletOutputStream staleStream = resetWrapper.getOutputStream();
        staleStream.write("old".getBytes(StandardCharsets.UTF_8));
        resetWrapper.reset();
        staleStream.write("stale".getBytes(StandardCharsets.UTF_8));
        staleStream.write('x');
        resetWrapper.setContentType("application/json");
        resetWrapper.getOutputStream().write("new".getBytes(StandardCharsets.UTF_8));
        assertThat(resetResponse.getContentAsByteArray())
            .isEqualTo("new".getBytes(StandardCharsets.UTF_8));
        assertThat(resetWrapper.getResponseContent()).isEqualTo("new");

        MockHttpServletResponse resetBufferResponse = new MockHttpServletResponse();
        resetBufferResponse.setBufferSize(Integer.MAX_VALUE);
        RepeatReadResponseWrapper resetBufferWrapper =
            new RepeatReadResponseWrapper(resetBufferResponse, 1024);
        resetBufferWrapper.setContentType("application/json");
        PrintWriter staleWriter = resetBufferWrapper.getWriter();
        staleWriter.print("old");
        resetBufferWrapper.resetBuffer();
        staleWriter.print("stale");
        staleWriter.flush();
        resetBufferResponse.setBufferSize(Integer.MAX_VALUE);
        resetBufferWrapper.getWriter().print("new");
        resetBufferWrapper.flushBuffer();
        assertThat(resetBufferResponse.getContentAsByteArray())
            .isEqualTo("new".getBytes(StandardCharsets.UTF_8));
        assertThat(resetBufferWrapper.getResponseContent()).isEqualTo("new");
    }

    @Test
    @DisplayName("跳过缓存后切回 JSON 不返回伪空响应内容")
    void switchedBackToJsonAfterSkipShouldNotReturnEmptyString() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("application/json");
        wrapper.setContentType("image/png");
        wrapper.setContentType("application/json");
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(payload);

        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
        assertThat(wrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("流式 Writer 直接委托原始响应且与输出流互斥")
    void streamingWriterShouldDelegateToRawResponse() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("text/event-stream;charset=UTF-8");

        PrintWriter writer = wrapper.getWriter();
        assertThat(writer).isSameAs(response.getWriter());
        writer.write("data: 消息\n\n");
        wrapper.flushBuffer();

        assertThat(response.getContentAsByteArray())
            .isEqualTo("data: 消息\n\n".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isNull();
        assertThatThrownBy(wrapper::getOutputStream).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("先获取 Writer 后切换为 SSE 仅丢弃缓存，已写出内容仍送达原始响应")
    void switchingToStreamingAfterWriterShouldKeepOutputAndDropCache() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("application/json");
        PrintWriter writer = wrapper.getWriter();
        writer.print("{\"ok\":true}");
        wrapper.setContentType("text/event-stream");
        writer.print("\ndata: tail\n\n");
        writer.flush();

        assertThat(wrapper.isStreamingResponse()).isTrue();
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(response.getContentAsByteArray())
            .isEqualTo("{\"ok\":true}\ndata: tail\n\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("流式 InputStream 输出直接转发并阻止后续 Writer")
    void streamingOutputStreamShouldDelegateAndBlockWriter() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("text/event-stream");
        byte[] payload = "data: hello\n\n".getBytes(StandardCharsets.UTF_8);

        ServletOutputStream outputStream = wrapper.getOutputStream();
        outputStream.write(payload);
        outputStream.flush();

        assertThat(response.getContentAsByteArray()).isEqualTo(payload);
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(wrapper.getOutputStream()).isSameAs(outputStream);
        assertThatThrownBy(wrapper::getWriter).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Writer 与 OutputStream 获取互斥且同类型可重复获取")
    void writerAndOutputStreamShouldBeMutuallyExclusive() throws Exception {
        RepeatReadResponseWrapper writerWrapper =
            new RepeatReadResponseWrapper(new MockHttpServletResponse(), 1024);
        writerWrapper.setContentType("application/json");
        PrintWriter writer = writerWrapper.getWriter();
        assertThat(writerWrapper.getWriter()).isSameAs(writer);
        assertThatThrownBy(writerWrapper::getOutputStream)
            .isInstanceOf(IllegalStateException.class);

        RepeatReadResponseWrapper streamWrapper =
            new RepeatReadResponseWrapper(new MockHttpServletResponse(), 1024);
        streamWrapper.setContentType("application/json");
        ServletOutputStream stream = streamWrapper.getOutputStream();
        assertThat(streamWrapper.getOutputStream()).isSameAs(stream);
        assertThatThrownBy(streamWrapper::getWriter).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("resetBuffer 重新启用缓存并重置 Writer 内容，但仍遵守流类型互斥")
    void resetBufferShouldReenableCachingAndKeepMutualExclusion() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setBufferSize(Integer.MAX_VALUE);
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("application/json");
        PrintWriter writer = wrapper.getWriter();
        writer.print("x".repeat(10_000));

        wrapper.resetBuffer();
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(wrapper.getResponseContent()).isEmpty();
        assertThatThrownBy(wrapper::getOutputStream).isInstanceOf(IllegalStateException.class);

        wrapper.getWriter().print("second");
        wrapper.flushBuffer();
        assertThat(response.getContentAsByteArray())
            .isEqualTo("second".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isEqualTo("second");
    }

    @Test
    @DisplayName("resetBuffer 可恢复超限后丢弃的缓存")
    void resetBufferShouldRestoreCacheAfterOverflow() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 5);
        wrapper.setContentType("application/json");
        ServletOutputStream stream = wrapper.getOutputStream();
        stream.write("0123456789".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isNull();

        wrapper.resetBuffer();
        ServletOutputStream newStream = wrapper.getOutputStream();
        newStream.write("ok".getBytes(StandardCharsets.UTF_8));
        assertThat(newStream).isNotSameAs(stream);
        assertThat(response.getContentAsByteArray())
            .isEqualTo("ok".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.getResponseContent()).isEqualTo("ok");

        MockHttpServletResponse writerResponse = new MockHttpServletResponse();
        writerResponse.setBufferSize(Integer.MAX_VALUE);
        RepeatReadResponseWrapper writerWrapper = new RepeatReadResponseWrapper(writerResponse, 5);
        writerWrapper.setContentType("application/json");
        PrintWriter oldWriter = writerWrapper.getWriter();
        oldWriter.write("x".repeat(10_000));
        assertThat(writerResponse.getContentAsByteArray()).isNotEmpty();

        writerWrapper.resetBuffer();
        PrintWriter newWriter = writerWrapper.getWriter();
        newWriter.write("ok");
        writerWrapper.flushBuffer();
        assertThat(newWriter).isNotSameAs(oldWriter);
        assertThat(writerResponse.getContentAsByteArray())
            .isEqualTo("ok".getBytes(StandardCharsets.UTF_8));
        assertThat(writerWrapper.getResponseContent()).isEqualTo("ok");
    }

    @Test
    @DisplayName("reset 重置缓冲、响应头与流状态，允许重新选择 Writer 或 OutputStream")
    void resetShouldResetStateAndAllowSwitchingStreamType() throws Exception {
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper firstWrapper = new RepeatReadResponseWrapper(firstResponse, 1024);
        firstWrapper.setContentType("application/json");
        firstWrapper.getWriter().print("first");
        firstWrapper.reset();
        assertThat(firstResponse.getContentAsByteArray()).isEmpty();
        firstWrapper.setContentType("application/json");
        firstWrapper.getOutputStream().write("second".getBytes(StandardCharsets.UTF_8));

        assertThat(firstResponse.getContentAsByteArray())
            .isEqualTo("second".getBytes(StandardCharsets.UTF_8));
        assertThat(firstWrapper.getResponseContent()).isEqualTo("second");

        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper secondWrapper =
            new RepeatReadResponseWrapper(secondResponse, 1024);
        secondWrapper.setContentType("application/json");
        secondWrapper.getOutputStream().write("first".getBytes(StandardCharsets.UTF_8));
        secondWrapper.reset();
        assertThat(secondResponse.getContentAsByteArray()).isEmpty();
        secondWrapper.setContentType("application/json");
        secondWrapper.getWriter().print("second");
        secondWrapper.flushBuffer();

        assertThat(secondResponse.getContentAsByteArray())
            .isEqualTo("second".getBytes(StandardCharsets.UTF_8));
        assertThat(secondWrapper.getResponseContent()).isEqualTo("second");
    }

    @Test
    @DisplayName("flushBuffer 会刷新 Writer 缓冲内容到原始响应")
    void flushBufferShouldFlushWriterContent() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("application/json");
        wrapper.getWriter().print("{\"ok\":true}");

        wrapper.flushBuffer();

        assertThat(response.getContentAsByteArray())
            .isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        assertThat(response.isCommitted()).isTrue();
        assertThat(wrapper.getResponseContent()).isEqualTo("{\"ok\":true}");
    }

    @Test
    @DisplayName("正常空响应返回空串而非 null")
    void emptyResponseShouldReturnEmptyString() throws Exception {
        RepeatReadResponseWrapper untouched =
            new RepeatReadResponseWrapper(new MockHttpServletResponse(), 1024);
        assertThat(untouched.getResponseContent()).isEmpty();

        RepeatReadResponseWrapper streamOpened =
            new RepeatReadResponseWrapper(new MockHttpServletResponse(), 1024);
        streamOpened.setContentType("application/json");
        streamOpened.getOutputStream();
        assertThat(streamOpened.getResponseContent()).isEmpty();

        RepeatReadResponseWrapper writerOpened =
            new RepeatReadResponseWrapper(new MockHttpServletResponse(), 1024);
        writerOpened.setContentType("application/json");
        writerOpened.getWriter();
        assertThat(writerOpened.getResponseContent()).isEmpty();
    }

    @Test
    @DisplayName("原始流写入失败时不保留脏缓存并向上抛出异常")
    void originalStreamFailureShouldDropCache() throws Exception {
        FailingServletOutputStream firstFailureStream = new FailingServletOutputStream(1);
        MockHttpServletResponse firstFailureResponse =
            failingResponse(firstFailureStream);
        RepeatReadResponseWrapper firstFailureWrapper =
            new RepeatReadResponseWrapper(firstFailureResponse, 1024);
        firstFailureWrapper.setContentType("application/json");
        ServletOutputStream firstFailureOutput = firstFailureWrapper.getOutputStream();
        byte[] firstPayload = "payload".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> firstFailureOutput.write(firstPayload))
            .isInstanceOf(IOException.class);
        assertThat(firstFailureWrapper.getResponseContent()).isNull();

        FailingServletOutputStream secondFailureStream = new FailingServletOutputStream(2);
        MockHttpServletResponse secondFailureResponse =
            failingResponse(secondFailureStream);
        RepeatReadResponseWrapper secondFailureWrapper =
            new RepeatReadResponseWrapper(secondFailureResponse, 1024);
        secondFailureWrapper.setContentType("application/json");
        ServletOutputStream secondFailureOutput = secondFailureWrapper.getOutputStream();
        secondFailureOutput.write('a');
        assertThat(secondFailureWrapper.getResponseContent()).isEqualTo("a");
        assertThatThrownBy(() -> secondFailureOutput.write('b'))
            .isInstanceOf(IOException.class);
        assertThat(secondFailureWrapper.getResponseContent()).isNull();
        assertThat(secondFailureStream.received.toString(StandardCharsets.UTF_8)).isEqualTo("a");
    }

    @Test
    @DisplayName("响应字符集非法时 Writer 与读取均回退 UTF-8")
    void invalidCharacterEncodingShouldFallbackUtf8() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse() {

            @Override
            public String getCharacterEncoding() {
                return "not-a-real-charset";
            }
        };
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("text/plain");
        wrapper.getWriter().print("中文");
        wrapper.getWriter().flush();

        assertThat(wrapper.getResponseContent()).isEqualTo("中文");
        assertThat(response.getContentAsByteArray())
            .isEqualTo("中文".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("缓存输出流支持就绪状态、写监听器、零长度写入与单字节溢出丢弃缓存")
    void outputStreamShouldHandleWriteListenerAndSingleByteOverflow() throws Exception {
        ToggleFailingServletOutputStream delegate = new ToggleFailingServletOutputStream();
        RepeatReadResponseWrapper wrapper =
            new RepeatReadResponseWrapper(failingResponse(delegate), 2);
        wrapper.setContentType("application/json");
        ServletOutputStream stream = wrapper.getOutputStream();

        assertThat(stream.isReady()).isTrue();
        WriteListener writeListener = new WriteListener() {

            @Override
            public void onWritePossible() {
                // 同步测试流不回调写事件
            }

            @Override
            public void onError(Throwable throwable) {
                // 同步测试流不回调错误事件
            }
        };
        stream.setWriteListener(writeListener);
        assertThat(delegate.writeListener).isSameAs(writeListener);
        stream.write('a');
        stream.write('b');
        stream.write(new byte[0]);
        assertThat(wrapper.getResponseContent()).isEqualTo("ab");

        stream.write('c');
        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(delegate.received.toString(StandardCharsets.UTF_8)).isEqualTo("abc");
    }

    @Test
    @DisplayName("JSON 与 +json 响应未声明字符集时按 UTF-8 解码，非法或缺失字符集安全回退")
    void responseCharsetResolutionShouldCoverJsonAndInvalidCases() throws Exception {
        byte[] chinese = "中文".getBytes(StandardCharsets.UTF_8);

        MockHttpServletResponse plusJsonResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper plusJsonWrapper =
            new RepeatReadResponseWrapper(plusJsonResponse, 1024);
        plusJsonWrapper.setContentType("application/problem+json");
        plusJsonWrapper.getOutputStream().write(chinese);
        assertThat(plusJsonWrapper.getResponseContent()).isEqualTo("中文");

        MockHttpServletResponse noContentTypeResponse = new MockHttpServletResponse();
        noContentTypeResponse.setCharacterEncoding("UTF-8");
        RepeatReadResponseWrapper noContentTypeWrapper =
            new RepeatReadResponseWrapper(noContentTypeResponse, 1024);
        noContentTypeWrapper.getOutputStream().write(chinese);
        assertThat(noContentTypeWrapper.getResponseContent()).isEqualTo("中文");

        MockHttpServletResponse invalidContentTypeResponse = new MockHttpServletResponse();
        invalidContentTypeResponse.setCharacterEncoding("UTF-8");
        RepeatReadResponseWrapper invalidContentTypeWrapper =
            new RepeatReadResponseWrapper(invalidContentTypeResponse, 1024);
        invalidContentTypeWrapper.setContentType("invalid");
        invalidContentTypeWrapper.getOutputStream().write(chinese);
        assertThat(invalidContentTypeWrapper.getResponseContent()).isEqualTo("中文");

        MockHttpServletResponse declaredCharsetResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper declaredCharsetWrapper =
            new RepeatReadResponseWrapper(declaredCharsetResponse, 1024);
        declaredCharsetWrapper.setContentType("application/json;charset=UTF-8");
        declaredCharsetWrapper.getOutputStream().write(chinese);
        assertThat(declaredCharsetWrapper.getResponseContent()).isEqualTo("中文");

        MockHttpServletResponse emptyEncodingResponse = new MockHttpServletResponse() {

            @Override
            public String getCharacterEncoding() {
                return "";
            }
        };
        RepeatReadResponseWrapper emptyEncodingWrapper =
            new RepeatReadResponseWrapper(emptyEncodingResponse, 1024);
        emptyEncodingWrapper.setContentType("text/plain");
        emptyEncodingWrapper.getOutputStream().write(chinese);
        assertThat(emptyEncodingWrapper.getResponseContent()).isEqualTo("中文");
    }

    @Test
    @DisplayName("原始流 flush 或 close 失败时丢弃缓存并向上抛出异常")
    void originalStreamFlushAndCloseFailureShouldDropCache() throws Exception {
        ToggleFailingServletOutputStream flushFailureStream =
            new ToggleFailingServletOutputStream();
        flushFailureStream.failFlush = true;
        RepeatReadResponseWrapper flushFailureWrapper =
            new RepeatReadResponseWrapper(failingResponse(flushFailureStream), 1024);
        flushFailureWrapper.setContentType("application/json");
        ServletOutputStream flushFailureOutput = flushFailureWrapper.getOutputStream();
        flushFailureOutput.write("abc".getBytes(StandardCharsets.UTF_8));
        assertThat(flushFailureWrapper.getResponseContent()).isEqualTo("abc");
        assertThatThrownBy(flushFailureOutput::flush).isInstanceOf(IOException.class);
        assertThat(flushFailureWrapper.getResponseContent()).isNull();

        ToggleFailingServletOutputStream closeFailureStream =
            new ToggleFailingServletOutputStream();
        closeFailureStream.failClose = true;
        RepeatReadResponseWrapper closeFailureWrapper =
            new RepeatReadResponseWrapper(failingResponse(closeFailureStream), 1024);
        closeFailureWrapper.setContentType("application/json");
        ServletOutputStream closeFailureOutput = closeFailureWrapper.getOutputStream();
        closeFailureOutput.write("abc".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(closeFailureOutput::close).isInstanceOf(IOException.class);
        assertThat(closeFailureWrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("原始流抛出运行时异常时同样丢弃缓存并原样抛出")
    void originalStreamRuntimeFailureShouldDropCache() throws Exception {
        MockHttpServletResponse response = failingResponse(new ServletOutputStream() {

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {
                // 同步测试流不支持异步监听器
            }

            @Override
            public void write(int b) {
                throw new IllegalStateException("runtime failure");
            }
        });
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response, 1024);
        wrapper.setContentType("application/json");
        ServletOutputStream output = wrapper.getOutputStream();

        assertThatThrownBy(() -> output.write('a')).isInstanceOf(IllegalStateException.class);
        assertThat(wrapper.getResponseContent()).isNull();
    }

    @Test
    @DisplayName("Writer 写入或刷新失败时丢弃缓存，关闭后已写入内容保留")
    void writerFailureAndCloseShouldControlCache() throws Exception {
        ToggleFailingServletOutputStream writeFailureStream =
            new ToggleFailingServletOutputStream();
        writeFailureStream.failWrite = true;
        RepeatReadResponseWrapper writeFailureWrapper =
            new RepeatReadResponseWrapper(failingResponse(writeFailureStream), 1024);
        writeFailureWrapper.setContentType("application/json");
        writeFailureWrapper.getWriter().print("abc");
        writeFailureWrapper.getWriter().flush();
        assertThat(writeFailureWrapper.getResponseContent()).isNull();

        ToggleFailingServletOutputStream flushFailureStream =
            new ToggleFailingServletOutputStream();
        flushFailureStream.failFlush = true;
        RepeatReadResponseWrapper flushFailureWrapper =
            new RepeatReadResponseWrapper(failingResponse(flushFailureStream), 1024);
        flushFailureWrapper.setContentType("application/json");
        flushFailureWrapper.getWriter().print("abc");
        flushFailureWrapper.getWriter().flush();
        assertThat(flushFailureWrapper.getResponseContent()).isNull();

        MockHttpServletResponse closeResponse = new MockHttpServletResponse();
        RepeatReadResponseWrapper closeWrapper =
            new RepeatReadResponseWrapper(closeResponse, 1024);
        closeWrapper.setContentType("application/json");
        PrintWriter writer = closeWrapper.getWriter();
        writer.print("abc");
        writer.close();
        assertThat(closeWrapper.getResponseContent()).isEqualTo("abc");
    }

    private MockHttpServletResponse failingResponse(ServletOutputStream stream) {
        return new MockHttpServletResponse() {

            @Override
            public ServletOutputStream getOutputStream() {
                return stream;
            }
        };
    }

    private static final class ToggleFailingServletOutputStream extends ServletOutputStream {

        private final ByteArrayOutputStream received = new ByteArrayOutputStream();

        private boolean failWrite;

        private boolean failFlush;

        private boolean failClose;

        private WriteListener writeListener;

        @Override
        public void write(int b) throws IOException {
            if (this.failWrite) {
                throw new IOException("original stream write failure");
            }
            this.received.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (this.failWrite) {
                throw new IOException("original stream write failure");
            }
            this.received.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            if (this.failFlush) {
                throw new IOException("original stream flush failure");
            }
        }

        @Override
        public void close() throws IOException {
            if (this.failClose) {
                throw new IOException("original stream close failure");
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            this.writeListener = writeListener;
        }
    }

    private static final class FailingServletOutputStream extends ServletOutputStream {

        private final int failOnWriteCall;

        private final ByteArrayOutputStream received = new ByteArrayOutputStream();

        private int writeCalls;

        FailingServletOutputStream(int failOnWriteCall) {
            this.failOnWriteCall = failOnWriteCall;
        }

        @Override
        public void write(int b) throws IOException {
            this.writeCalls++;
            if (this.writeCalls == this.failOnWriteCall) {
                throw new IOException("original stream failure");
            }
            this.received.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            this.writeCalls++;
            if (this.writeCalls == this.failOnWriteCall) {
                throw new IOException("original stream failure");
            }
            this.received.write(b, off, len);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            // 同步测试流不支持异步监听器
        }
    }
}
