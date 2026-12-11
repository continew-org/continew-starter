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

package top.continew.starter.license.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseCreatorParamVO;
import top.continew.starter.license.model.LicenseExtraModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@link LicenseCreateService} 单元测试：单例语义、服务器信息采集与安全证书生成。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class LicenseCreateServiceTest {

    /**
     * getInstance 应返回同一单例实例。
     */
    @Test
    @DisplayName("getInstance 单例")
    void shouldReturnSameSingleton() {
        assertThat(LicenseCreateService.getInstance()).isSameAs(LicenseCreateService.getInstance());
    }

    /**
     * getServerInfo 应采集到服务器信息（IP/MAC 非空；CPU/主板序列号依赖容器权限，
     * CI 环境可能为空串，仅断言非 null）。
     */
    @Test
    @DisplayName("getServerInfo 采集信息")
    void shouldCollectServerInfo() {
        LicenseExtraModel info = LicenseCreateService.getInstance().getServerInfo();

        assertThat(info).isNotNull();
        assertThat(info.getIpAddress()).isNotEmpty();
        assertThat(info.getMacAddress()).isNotEmpty();
        assertThat(info.getCpuSerial()).isNotNull();
        assertThat(info.getMainBoardSerial()).isNotNull();
    }

    /**
     * getServerInfo 重复调用应返回等价快照（IP/MAC 稳定）。
     */
    @Test
    @DisplayName("getServerInfo 重复调用稳定")
    void shouldReturnStableServerInfo() {
        LicenseExtraModel first = LicenseCreateService.getInstance().getServerInfo();
        LicenseExtraModel second = LicenseCreateService.getInstance().getServerInfo();

        assertThat(first.getIpAddress()).isEqualTo(second.getIpAddress());
        assertThat(first.getMacAddress()).isEqualTo(second.getMacAddress());
    }

    @Test
    @DisplayName("generateLicense 应拦截包含路径穿越或控制字符的客户名称")
    void shouldRejectPathTraversalCustomerName(@TempDir Path tempDir) {
        LicenseCreatorParamVO traversal = buildParam("../evil", "pass1234", "pass1234", tempDir);
        assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(traversal))
            .isInstanceOf(LicenseException.class)
            .hasMessageContaining("路径分隔符");

        LicenseCreatorParamVO controlChar = buildParam("acme\nbad", "pass1234", "pass1234",
            tempDir);
        assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(controlChar))
            .isInstanceOf(LicenseException.class)
            .hasMessageContaining("控制字符");
    }

    @Test
    @DisplayName("generateLicense 应拦截空参数与已过期时间且不残留空目录")
    void shouldRejectInvalidParamsAndPastExpireTime(@TempDir Path tempDir) throws Exception {
        assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(null))
            .isInstanceOf(LicenseException.class);

        LicenseCreatorParamVO past = buildParam("acme", "pass1234", "pass1234", tempDir);
        past.setExpireTime(new Date(System.currentTimeMillis() - 60_000L));
        assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(past))
            .isInstanceOf(LicenseException.class)
            .hasMessageContaining("过期时间");

        try (Stream<Path> entries = Files.list(tempDir)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    @DisplayName("generateLicense 使用参数数组与环境变量调用 keytool，不触发 shell 注入且支持无尾斜杠保存路径")
    void shouldGenerateLicenseSafelyWithoutShellInjection(@TempDir Path tempDir) throws Exception {
        Path marker = tempDir.resolve("pwned.txt");
        Path saveRoot = tempDir.resolve("licenses");
        // 密码显式包含字母和数字以满足 TrueLicense 密码策略，同时带 shell 元字符验证无注入
        String storePass = "p@ss1;touch " + marker.toAbsolutePath();
        LicenseCreatorParamVO param = buildParam("acme;id", storePass, storePass, saveRoot);
        param.setLicenseExtraModel(LicenseCreateService.getInstance().getServerInfo());

        LicenseCreateService.getInstance().generateLicense(param);

        assertThat(marker).doesNotExist();
        assertThat(saveRoot).isDirectory();
        try (Stream<Path> dirs = Files.list(saveRoot)) {
            List<Path> customerDirs = dirs.toList();
            assertThat(customerDirs).hasSize(1);
            Path customerDir = customerDirs.get(0);
            assertThat(customerDir.resolve("license.lic")).isRegularFile();
            assertThat(customerDir.resolve("clientLicense.zip")).isRegularFile();
            assertThat(customerDir.resolve("publicCerts.keystore")).isRegularFile();
        }
    }

    private static LicenseCreatorParamVO buildParam(String customerName,
        String storePass,
        String keyPass,
        Path saveDir) {
        LicenseCreatorParamVO param = new LicenseCreatorParamVO();
        param.setCustomerName(customerName);
        param.setStorePass(storePass);
        param.setKeyPass(keyPass);
        param.setExpireTime(new Date(System.currentTimeMillis() + 7L * 24 * 3600 * 1000));
        param.setDescription("unit-test");
        param.setLicenseSavePath(saveDir.toString());
        return param;
    }
}
