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

package top.continew.starter.openapi.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import top.continew.starter.openapi.constant.OpenApiSignErrorCodes;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

/**
 * 验签异常序列化测试：错误码经 Java 原生序列化往返不丢失
 *
 * @author Charles7c
 * @since 3.1.0
 */
class OpenApiSignExceptionTest {

    /**
     * 序列化往返后错误码与文案保持完整（跨实例传递异常时不退化为无错误码状态）
     */
    @Test
    void errorCodeShouldSurviveJavaSerializationRoundTrip() throws Exception {
        OpenApiSignException original =
            new OpenApiSignException(OpenApiSignErrorCodes.SIGNATURE_MISMATCH);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(buffer)) {
            out.writeObject(original);
        }
        Object restored;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(buffer
            .toByteArray()))) {
            restored = in.readObject();
        }
        assertThat(restored).isInstanceOf(OpenApiSignException.class);
        OpenApiSignException exception = (OpenApiSignException) restored;
        assertThat(exception.getErrorCode()).isEqualTo(OpenApiSignErrorCodes.SIGNATURE_MISMATCH);
        assertThat(exception.getMessage()).isEqualTo(OpenApiSignErrorCodes.SIGNATURE_MISMATCH
            .getMsg());
    }
}
