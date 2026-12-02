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

package top.continew.starter.log.http.servlet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import top.continew.starter.core.wrapper.RepeatReadResponseWrapper;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Servlet 响应体日志字符集测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ServletResponseBodyCharsetTest {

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

        assertThat(new RecordableServletHttpResponse(wrapper).getBody()).isEqualTo(body);
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE)).isEqualTo(contentType);
    }

    @Test
    @DisplayName("通过 Writer 输出的 JSON 保留响应字符集")
    void shouldKeepWriterEncodingForJson() throws IOException {
        RepeatReadResponseWrapper wrapper = wrapResponse(MediaType.APPLICATION_JSON_VALUE);
        String body = "{\"msg\":\"café\"}";
        wrapper.getWriter().print(body);

        assertThat(new RecordableServletHttpResponse(wrapper).getBody()).isEqualTo(body);
        assertThat(response.getContentAsByteArray())
            .isEqualTo(body.getBytes(StandardCharsets.ISO_8859_1));
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE))
            .isEqualTo(MediaType.APPLICATION_JSON_VALUE);
    }

    @Test
    @DisplayName("SSE 字节直接发送给客户端，不缓存正文")
    void shouldLeaveStreamingResponseUncached() throws IOException {
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        byte[] bytes = "data: 消息\n\n".getBytes(StandardCharsets.UTF_8);
        wrapper.getOutputStream().write(bytes);

        assertThat(wrapper.getResponseContent()).isNull();
        assertThat(new RecordableServletHttpResponse(wrapper).getBody()).isNull();
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE))
            .isEqualTo(MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    private RepeatReadResponseWrapper wrapResponse(String contentType) {
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.setContentType(contentType);
        // MockHttpServletResponse 为 JSON 默认选择 UTF-8；Tomcat 未收到显式字符集时返回 ISO-8859-1。
        response.setDefaultCharacterEncoding(StandardCharsets.ISO_8859_1.name());
        return wrapper;
    }
}
