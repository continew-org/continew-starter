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

import java.util.Arrays;
import java.util.List;

/**
 * {@link AuthAccountId} 单元测试。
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

    @Test
    void shouldRejectAccountTypeThatBreaksLoginIdFormat() {
        for (String accountType : List.of("a-b", "a:b", "1abc", "会员")) {
            assertThrows(IllegalArgumentException.class,
                () -> new AuthAccountId(accountType, 1L));
        }
    }

    @Test
    void shouldRejectMalformedLoginId() {
        for (String loginId : Arrays.asList(null, "", " ", "abc", "MEMBER-abc", "MEMBER-")) {
            assertThrows(IllegalArgumentException.class, () -> AuthAccountId.parse(loginId));
        }
    }

    @Test
    void shouldBuildLockTargetKeyFromLoginId() {
        assertEquals("1", AuthPolicyLockTarget.user(1L).key());
        assertEquals("MEMBER-1", AuthPolicyLockTarget.user(new AuthAccountId("MEMBER", 1L))
            .key());
    }
}
