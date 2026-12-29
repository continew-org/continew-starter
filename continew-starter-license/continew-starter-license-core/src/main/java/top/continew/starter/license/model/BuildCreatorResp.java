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

package top.continew.starter.license.model;

import net.lingala.zip4j.ZipFile;

import java.io.Serial;
import java.io.Serializable;

/**
 * 生成创建者返回参数
 *
 * @author echo
 * @since 2.12.0
 */
public class BuildCreatorResp implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 许可证创建者参数
     */
    private LicenseCreatorParam param;

    /**
     * 客户端 Zip 文件
     */
    private transient ZipFile clientZipFile;

    /**
     * 使用许可证创建者参数和客户端 Zip 文件创建实例
     *
     * @param param         许可证创建者参数
     * @param clientZipFile 客户端 Zip 文件
     */
    public BuildCreatorResp(LicenseCreatorParam param, ZipFile clientZipFile) {
        this.param = param;
        this.clientZipFile = clientZipFile;
    }

    /**
     * 创建空的生成创建者返回参数实例
     */
    public BuildCreatorResp() {
    }

    public LicenseCreatorParam getParam() {
        return param;
    }

    public void setParam(LicenseCreatorParam param) {
        this.param = param;
    }

    public ZipFile getClientZipFile() {
        return clientZipFile;
    }

    public void setClientZipFile(ZipFile clientZipFile) {
        this.clientZipFile = clientZipFile;
    }
}
