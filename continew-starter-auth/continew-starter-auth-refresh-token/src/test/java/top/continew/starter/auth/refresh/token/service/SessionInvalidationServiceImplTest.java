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

package top.continew.starter.auth.refresh.token.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import top.continew.starter.auth.refresh.token.service.impl.SessionInvalidationServiceImpl;

/**
 * 认证会话按账号撤销的事务时机测试。
 *
 * @author KAI
 * @since 3.1.0
 */
class SessionInvalidationServiceImplTest {

    private final RefreshTokenService refreshTokenService = mock(RefreshTokenService.class);
    private final SessionInvalidationServiceImpl service = new SessionInvalidationServiceImpl(
        refreshTokenService);

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void shouldRejectIllegalAccountTypeBeforeTransactionCommits() {
        assertThrows(IllegalArgumentException.class, () -> service.invalidateUser("bad-type", 1L));

        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void shouldRevokeTargetAccountAfterTransactionCommits() {
        service.invalidateUser("MEMBER", 1L);

        verify(refreshTokenService, never()).revokeByUser("MEMBER", 1L);
        TransactionSynchronizationManager.getSynchronizations()
            .forEach(TransactionSynchronization::afterCommit);
        verify(refreshTokenService).revokeByUser("MEMBER", 1L);
    }
}
