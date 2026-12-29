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

package top.continew.starter.encrypt.encryptor;

import top.continew.starter.encrypt.context.CryptoContext;

/**
 * 加密器基类
 *
 * @author lishuyan
 * @since 2.13.2
 */
public abstract class AbstractEncryptor implements IEncryptor {

    /**
     * 使用加解密上下文创建加密器
     *
     * @param context 加解密上下文
     */
    protected AbstractEncryptor(CryptoContext context) {
        // 配置校验与配置注入
    }

}
