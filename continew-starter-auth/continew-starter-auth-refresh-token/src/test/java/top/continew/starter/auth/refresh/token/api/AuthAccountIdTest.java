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

package top.continew.starter.auth.refresh.token.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 账号登录标识的生成与解析测试。
 *
 * @author KAI
 * @since 3.1.0
 */
class AuthAccountIdTest {

    @Test
    void shouldKeepNumericLoginIdForDefaultAccount() {
        AuthAccountId account = AuthAccountId.of(7L);

        assertEquals("7", account.toLoginId());
        assertEquals(account, AuthAccountId.parse("7"));
    }

    @Test
    void shouldTreatBlankAccountTypeAsDefaultAccount() {
        assertEquals(AuthAccountId.of(7L), new AuthAccountId(" ", 7L));
        assertNull(new AuthAccountId("", 7L).accountType());
    }

    @Test
    void shouldRoundTripCompositeLoginId() {
        AuthAccountId account = new AuthAccountId("MEMBER", 12L);

        assertEquals("MEMBER-12", account.toLoginId());
        assertEquals(account, AuthAccountId.parse("MEMBER-12"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"9", "-5", "MEMBER--5", "Partner_2-7"})
    void shouldKeepCanonicalLoginIdUnchangedAfterParsing(String loginId) {
        assertEquals(loginId, AuthAccountId.parse(loginId).toLoginId());
    }

    @Test
    void shouldRejectMissingUserId() {
        assertThrows(NullPointerException.class, () -> new AuthAccountId("MEMBER", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a-b", "a:b", "1abc", "会员"})
    void shouldRejectAccountTypeThatBreaksLoginIdFormat(String accountType) {
        assertThrows(IllegalArgumentException.class, () -> new AuthAccountId(accountType, 1L));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "abc", "MEMBER-abc", "MEMBER-"})
    void shouldRejectMalformedLoginId(String loginId) {
        assertThrows(IllegalArgumentException.class, () -> AuthAccountId.parse(loginId));
    }

    @Test
    void shouldBuildLockTargetKeyFromLoginId() {
        assertEquals("1", AuthPolicyLockTarget.user(1L).key());
        assertEquals("MEMBER-1", AuthPolicyLockTarget.user(new AuthAccountId("MEMBER", 1L))
            .key());
    }
}
