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

package top.continew.starter.license.exception;

import top.continew.starter.core.exception.BaseException;

import java.io.Serial;

/**
 * 自定义证书认证异常
 *
 * @author loach
 * @author echo
 * @since 2.12.0
 */
public class LicenseException extends BaseException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建证书认证异常实例
     */
    public LicenseException() {
    }

    /**
     * 使用异常消息创建证书认证异常实例
     *
     * @param message 异常消息
     */
    public LicenseException(String message) {
        super(message);
    }

    /**
     * 使用异常原因创建证书认证异常实例
     *
     * @param cause 异常原因
     */
    public LicenseException(Throwable cause) {
        super(cause);
    }

    /**
     * 使用异常消息和异常原因创建证书认证异常实例
     *
     * @param message 异常消息
     * @param cause   异常原因
     */
    public LicenseException(String message, Throwable cause) {
        super(message, cause);
    }
}
