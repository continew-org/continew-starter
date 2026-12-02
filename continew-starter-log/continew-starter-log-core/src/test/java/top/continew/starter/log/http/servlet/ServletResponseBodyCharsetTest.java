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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import top.continew.starter.core.wrapper.RepeatReadResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Servlet 响应体日志字符集测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ServletResponseBodyCharsetTest {

    @Test
    @DisplayName("日志适配器保留未声明字符集的 JSON 正文中的中文")
    void shouldRecordJsonBodyWithoutCharset() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RepeatReadResponseWrapper wrapper = new RepeatReadResponseWrapper(response);
        wrapper.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setDefaultCharacterEncoding(StandardCharsets.ISO_8859_1.name());
        String body = "{\"msg\":\"第三方平台无效\"}";
        wrapper.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));

        assertThat(new RecordableServletHttpResponse(wrapper).getBody()).isEqualTo(body);
    }
}
