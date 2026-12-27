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
 * 审计事件脱敏测试：任何长度下掩码都不泄露完整密钥
 *
 * @author Charles7c
 * @since 3.1.0
 */
class OpenApiSignAuditEventTest {

    /**
     * 长度 10 的密钥按前 3 位 + **** + 后 3 位掩码，任何长度下展示的片段都短于密钥总长，
     * 不泄露完整密钥
     */
    @Test
    void maskShouldNotExposeCompleteKeyOfLength10() {
        String key = "abcdefghij";
        String masked = OpenApiSignAuditEvent.maskAccessKey(key);
        assertThat(masked).isEqualTo("abc****hij");
        assertThat(masked).doesNotContain(key);
    }

    /**
     * 长度 11 的密钥按前 3 位 + **** + 后 3 位掩码，不泄露完整密钥
     */
    @Test
    void maskShouldNotExposeAlmostCompleteKeyOfLength11() {
        String key = "abcdefghijk";
        String masked = OpenApiSignAuditEvent.maskAccessKey(key);
        assertThat(masked).isEqualTo("abc****ijk");
        assertThat(masked).doesNotContain(key);
    }

    /**
     * 常规长度密钥维持前 6 位 + **** + 后 4 位惯例
     */
    @Test
    void maskShouldKeepConventionForRegularKeys() {
        assertThat(OpenApiSignAuditEvent.maskAccessKey("ak_example_0001"))
            .isEqualTo("ak_exa****0001");
    }

    /**
     * 空值与短密钥整体掩码，不展示局部字符
     */
    @Test
    void maskShouldHideNullOrShortKeys() {
        assertThat(OpenApiSignAuditEvent.maskAccessKey(null)).isEmpty();
        assertThat(OpenApiSignAuditEvent.maskAccessKey("")).isEmpty();
        assertThat(OpenApiSignAuditEvent.maskAccessKey("ab")).isEqualTo("****");
        assertThat(OpenApiSignAuditEvent.maskAccessKey("abcdefg")).isEqualTo("****");
    }

    /**
     * 8 至 32 位全长度枚举：掩码结果均不含完整密钥
     */
    @Test
    void maskShouldNeverRevealFullKeyForAnyLength() {
        for (int length = 8; length <= 32; length++) {
            String key = "k".repeat(length);
            String masked = OpenApiSignAuditEvent.maskAccessKey(key);
            assertThat(masked).contains("****");
            assertThat(masked).doesNotContain(key);
        }
    }
}
