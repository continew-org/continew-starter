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

package top.continew.starter.openapi.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 审计事件脱敏测试：掩码分段边界与「任何长度下不泄露完整密钥」不变量
 *
 * @author Charles7c
 * @since 3.1.0
 */
class OpenApiSignAuditEventTest {

    /**
     * 8 至 11 位密钥按前 3 位 + **** + 后 3 位掩码（8 位为下边界）
     */
    @Test
    void maskShouldKeepFirst3AndLast3ForKeysOf8To11() {
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefgh")).isEqualTo("abc****fgh");
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefghij")).isEqualTo("abc****hij");
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefghijk")).isEqualTo("abc****ijk");
    }

    /**
     * 12 位及以上密钥按前 6 位 + **** + 后 4 位掩码（12 位为上段边界）
     */
    @Test
    void maskShouldKeepFirst6AndLast4ForKeysOf12OrMore() {
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefghijkl"))
            .isEqualTo("abcdef****ijkl");
        assertThat(OpenApiSignAuditEvent.maskAccessKey("ak_example_0001"))
            .isEqualTo("ak_exa****0001");
    }

    /**
     * 空值与 7 位以内短密钥整体掩码，不展示局部字符
     */
    @Test
    void maskShouldHideNullOrShortKeys() {
        assertThat(OpenApiSignAuditEvent.maskAccessKey(null)).isEmpty();
        assertThat(OpenApiSignAuditEvent.maskAccessKey("")).isEmpty();
        assertThat(OpenApiSignAuditEvent.maskAccessKey("ab")).isEqualTo("****");
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefg")).isEqualTo("****");
    }

    /**
     * 8 至 32 位全长度枚举：掩码结果均含掩码段且不含完整密钥
     */
    @Test
    void maskShouldNeverRevealFullKeyForAnyLength() {
        for (int length = 8; length <= 32; length++) {
            String key = "k".repeat(length);
            assertThat(OpenApiSignAuditEvent.maskAccessKey(key)).contains("****")
                .doesNotContain(key);
        }
    }

    /**
     * 构建器统一脱敏：accessKey 原值传入后事件持有掩码值（不变量由事件对象自身保证）
     */
    @Test
    void builderShouldMaskAccessKey() {
        String rawKey = "ak_example_0001";
        OpenApiSignAuditEvent event = OpenApiSignAuditEvent.builder().accessKey(rawKey).build();
        assertThat(event.getAccessKey()).isEqualTo("ak_exa****0001").doesNotContain(rawKey);
    }
}
