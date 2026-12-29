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

package top.continew.starter.encrypt.enums;

import top.continew.starter.encrypt.encryptor.AesEncryptor;
import top.continew.starter.encrypt.encryptor.Base64Encryptor;
import top.continew.starter.encrypt.encryptor.DesEncryptor;
import top.continew.starter.encrypt.encryptor.IEncryptor;
import top.continew.starter.encrypt.encryptor.PbeWithMd5AndDesEncryptor;
import top.continew.starter.encrypt.encryptor.RsaEncryptor;

/**
 * 加密算法枚举
 *
 * @author Charles7c
 * @author lishuyan
 * @since 1.4.0
 */
public enum Algorithm {

    /**
     * 默认使用配置属性的算法
     */
    DEFAULT(null),

    /**
     * AES
     */
    AES(AesEncryptor.class),

    /**
     * DES
     */
    DES(DesEncryptor.class),

    /**
     * PBE With MD5 And DES
     */
    PBE_WITH_MD5_AND_DES(PbeWithMd5AndDesEncryptor.class),

    /**
     * RSA
     */
    RSA(RsaEncryptor.class),

    /**
     * Base64
     */
    BASE64(Base64Encryptor.class);

    /**
     * 加密/解密处理器
     */
    private final Class<? extends IEncryptor> encryptor;

    /**
     * 使用加密器类型创建算法枚举项
     *
     * @param encryptor 加密器类型
     */
    Algorithm(Class<? extends IEncryptor> encryptor) {
        this.encryptor = encryptor;
    }

    public Class<? extends IEncryptor> getEncryptor() {
        return encryptor;
    }
}
