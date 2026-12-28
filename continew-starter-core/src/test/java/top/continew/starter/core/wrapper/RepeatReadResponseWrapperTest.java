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
        assertThat(RepeatReadResponseWrapper.DEFAULT_MAX_CACHE_BYTES).isEqualTo(1024 * 1024);
        assertThatThrownBy(() -> new RepeatReadResponseWrapper(new MockHttpServletResponse(), -1))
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
        "application/zip", "application/gzip",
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
        writer.flush();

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
        assertThatThrownBy(() -> firstFailureWrapper.getOutputStream()
            .write("payload".getBytes(StandardCharsets.UTF_8)))
            .isInstanceOf(IOException.class);
        assertThat(firstFailureWrapper.getResponseContent()).isNull();

        FailingServletOutputStream secondFailureStream = new FailingServletOutputStream(2);
        MockHttpServletResponse secondFailureResponse =
            failingResponse(secondFailureStream);
        RepeatReadResponseWrapper secondFailureWrapper =
            new RepeatReadResponseWrapper(secondFailureResponse, 1024);
        secondFailureWrapper.setContentType("application/json");
        secondFailureWrapper.getOutputStream().write('a');
        assertThat(secondFailureWrapper.getResponseContent()).isEqualTo("a");
        assertThatThrownBy(() -> secondFailureWrapper.getOutputStream().write('b'))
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

    private MockHttpServletResponse failingResponse(FailingServletOutputStream stream) {
        return new MockHttpServletResponse() {

            @Override
            public ServletOutputStream getOutputStream() {
                return stream;
            }
        };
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
