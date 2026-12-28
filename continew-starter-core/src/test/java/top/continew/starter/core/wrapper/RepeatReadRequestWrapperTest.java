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

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 可重复读包装器有界构造测试：超限即抛且不读完整个流，未超限与恰等上限时行为正确
 *
 * @author Charles7c
 * @since 3.1.0
 */
class RepeatReadRequestWrapperTest {

    /**
     * 请求体累计超过上限时有界构造立即抛出超限异常（IOException 子类），不读完整个流
     */
    @Test
    void boundedConstructorShouldThrowWhenBodyExceedsMaxBytes() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");
        request.setContentType("application/json");
        request.setContent(new byte[100]);
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 50))
            .isInstanceOf(RequestBodySizeExceededException.class)
            .isInstanceOf(IOException.class);
    }

    /**
     * 流按小块分次到达时，超限即终止读取：未读完全部字节即抛出超限异常
     */
    @Test
    void boundedConstructorShouldStopReadingAsSoonAsLimitIsExceeded() {
        byte[] body = new byte[100];
        CountingInputStream countingStream = new CountingInputStream(body);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test") {

            @Override
            public ServletInputStream getInputStream() {
                return countingStream;
            }
        };
        request.setContentType("application/json");
        assertThatThrownBy(() -> new RepeatReadRequestWrapper(request, 50))
            .isInstanceOf(RequestBodySizeExceededException.class);
        assertThat(countingStream.bytesRead).isLessThan(body.length);
    }

    /**
     * 请求体恰好等于上限时正常缓存，不误判超限
     */
    @Test
    void boundedConstructorShouldAcceptBodyExactlyAtMaxBytes() throws IOException {
        byte[] body = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper wrapped = wrap(body, (long) body.length);

        assertThat(wrapped.getCachedContent().toByteArray()).isEqualTo(body);
    }

    /**
     * 请求体未超限时有界构造与单参构造行为一致：缓存同一份字节且流可重复读取
     */
    @Test
    void boundedConstructorShouldBehaveSameAsUnboundedWithinLimit() throws IOException {
        byte[] body = "{\"amount\":100,\"currency\":\"CNY\"}".getBytes(StandardCharsets.UTF_8);
        RepeatReadRequestWrapper bounded = wrap(body, 1024L);
        RepeatReadRequestWrapper unbounded = wrap(body, null);

        assertThat(bounded.getCachedContent().toByteArray()).isEqualTo(unbounded.getCachedContent()
            .toByteArray());
        assertThat(bounded.getContentAsString()).isEqualTo(unbounded.getContentAsString());
        assertThat(bounded.getInputStream().readAllBytes()).isEqualTo(body);
    }

    /**
     * 以指定上限构造包装器（null 表示走单参无界构造）
     *
     * @param body     请求体字节
     * @param maxBytes 上限（字节），null 表示无界
     * @return 包装后的请求对象
     */
    private RepeatReadRequestWrapper wrap(byte[] body, Long maxBytes) throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");
        request.setContentType("application/json");
        request.setContent(body);
        return maxBytes == null
            ? new RepeatReadRequestWrapper(request)
            : new RepeatReadRequestWrapper(request, maxBytes);
    }

    /**
     * 每次至多返回 10 字节的计数流：模拟网络分块到达并统计已读字节
     */
    private static final class CountingInputStream extends ServletInputStream {

        private final byte[] data;

        private int position;

        private int bytesRead;

        CountingInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            if (position >= data.length) {
                return -1;
            }
            bytesRead++;
            return data[position++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (position >= data.length) {
                return -1;
            }
            int count = Math.min(Math.min(len, 10), data.length - position);
            System.arraycopy(data, position, b, off, count);
            position += count;
            bytesRead += count;
            return count;
        }

        @Override
        public boolean isFinished() {
            return position >= data.length;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // 同步流无监听器回调
        }
    }
}
