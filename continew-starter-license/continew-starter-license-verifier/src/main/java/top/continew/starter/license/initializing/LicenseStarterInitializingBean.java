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

package top.continew.starter.license.initializing;

import org.springframework.beans.factory.InitializingBean;
import top.continew.starter.license.bean.LicenseInstallerBean;

/**
 * 启动校验 License
 *
 * @author loach
 * @since 1.2.0
 */
public class LicenseStarterInitializingBean implements InitializingBean {

    private final LicenseInstallerBean licenseInstallerBean;

    /**
     * 创建证书初始化 Bean
     *
     * @param licenseInstallerBean 证书安装业务类
     */
    public LicenseStarterInitializingBean(LicenseInstallerBean licenseInstallerBean) {
        this.licenseInstallerBean = licenseInstallerBean;
    }

    @Override
    public void afterPropertiesSet() {
        licenseInstallerBean.installLicense();
    }
}
