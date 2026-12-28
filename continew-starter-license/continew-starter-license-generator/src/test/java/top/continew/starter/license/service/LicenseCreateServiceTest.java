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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mockStatic;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseCreatorParamVO;
import top.continew.starter.license.model.LicenseExtraModel;
import top.continew.starter.license.util.ExecCmdUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * {@link LicenseCreateService} 单元测试：单例语义、服务器信息采集、参数校验与证书生成安全约束。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class LicenseCreateServiceTest {

    private static final long DAY_MILLIS = 24L * 3600L * 1000L;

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
    @DisplayName("generateLicense 拦截空参数、空白必填项与已过期时间且不创建目录")
    void shouldRejectInvalidParameters(@TempDir Path tempDir) {
        Path saveRoot = tempDir.resolve("licenses");
        assertGenerateFails(null, "证书生成参数不能为空");

        LicenseCreatorParamVO blankCustomer = buildParam("   ", "pass1234", "pass1234", saveRoot);
        assertGenerateFails(blankCustomer, "客户名称不能为空");

        LicenseCreatorParamVO blankStorePass = buildParam("acme", "  ", "pass1234", saveRoot);
        assertGenerateFails(blankStorePass, "密钥库密码不能为空");

        LicenseCreatorParamVO blankKeyPass = buildParam("acme", "pass1234", "", saveRoot);
        assertGenerateFails(blankKeyPass, "私钥密码不能为空");

        LicenseCreatorParamVO nullExpire = buildParam("acme", "pass1234", "pass1234", saveRoot);
        nullExpire.setExpireTime(null);
        assertGenerateFails(nullExpire, "证书过期时间不能为空");

        LicenseCreatorParamVO pastExpire = buildParam("acme", "pass1234", "pass1234", saveRoot);
        pastExpire.setExpireTime(new Date(System.currentTimeMillis() - 60_000L));
        assertGenerateFails(pastExpire, "证书过期时间必须晚于当前时间");

        assertThat(saveRoot).doesNotExist();
    }

    @Test
    @DisplayName("generateLicense 拦截路径穿越、控制字符与非法路径字符的客户名称")
    void shouldRejectUnsafeCustomerNames(@TempDir Path tempDir) {
        Path saveRoot = tempDir.resolve("licenses");
        for (String unsafeName : List.of(".", "..", "../evil", "acme/evil", "acme\\evil",
            "acme..evil")) {
            assertGenerateFails(buildParam(unsafeName, "pass1234", "pass1234", saveRoot),
                "客户名称不能包含路径分隔符或上级目录引用");
        }
        for (String controlName : List.of("acme\nbad", "acme\u0001bad", "acme\u007fbad")) {
            assertGenerateFails(buildParam(controlName, "pass1234", "pass1234", saveRoot),
                "客户名称不能包含控制字符");
        }
        for (String illegalName : List.of("acme:bad", "acme*bad", "acme?bad", "acme\"bad",
            "acme<bad", "acme>bad", "acme|bad")) {
            assertGenerateFails(buildParam(illegalName, "pass1234", "pass1234", saveRoot),
                "客户名称不能包含非法路径字符");
        }
        assertGenerateFails(buildParam("acme.", "pass1234", "pass1234", saveRoot),
            "客户名称不能以点结尾");
        assertGenerateFails(buildParam("-acme", "pass1234", "pass1234", saveRoot),
            "客户名称不能以连字符开头");
        assertThat(saveRoot).doesNotExist();
    }

    @Test
    @DisplayName("generateLicense 保存路径包含非法字符时抛出 LicenseException")
    void shouldRejectInvalidSavePath(@TempDir Path tempDir) {
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", tempDir);
        param.setLicenseSavePath(tempDir.resolve("bad").toString() + "\u0000path");
        assertGenerateFails(param, "证书保存路径不合法");

        LicenseCreatorParamVO controlParam = buildParam("acme", "pass1234", "pass1234", tempDir);
        controlParam.setLicenseSavePath(tempDir.resolve("licenses").toString() + "\nbad");
        assertGenerateFails(controlParam, "证书保存路径不合法");
    }

    @Test
    @DisplayName("generateLicense 以参数数组与环境变量调用 keytool，密码不进入命令行且不受 java.version 字符串影响")
    void shouldInvokeKeytoolWithArgumentsAndEnvironmentSecrets(@TempDir Path tempDir)
        throws Exception {
        String customerName = "Acme 客户;$(id) & echo pwn";
        String storePass = "StorePass;123";
        String keyPass = "KeyPass;456";
        Path saveRoot = tempDir.resolve("licenses");
        LicenseCreatorParamVO param = buildParam("  " + customerName + "  ", storePass, keyPass,
            saveRoot);
        List<List<String>> commands = new ArrayList<>();
        List<Map<String, String>> environments = new ArrayList<>();
        String originalVersion = System.getProperty("java.version");
        System.setProperty("java.version", "1.8.0_999");
        try {
            try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
                mocked.when(() -> ExecCmdUtil.execCommand(anyList(), anyMap()))
                    .thenAnswer(invocation -> {
                        List<String> command = invocation.getArgument(0);
                        Map<String, String> environment = invocation.getArgument(1);
                        commands.add(List.copyOf(command));
                        environments.add(Map.copyOf(environment));
                        if (command.contains("-genkeypair")) {
                            Files.writeString(Path.of(valueAfter(command, "-keystore")), "private");
                        } else if (command.contains("-exportcert")) {
                            Files.writeString(Path.of(valueAfter(command, "-file")), "cert");
                        } else if (command.contains("-import")) {
                            Files.writeString(Path.of(valueAfter(command, "-keystore")), "public");
                        }
                        return "";
                    });
                assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(param))
                    .isInstanceOf(LicenseException.class)
                    .hasMessageContaining("生成证书失败: " + customerName);
            }
        } finally {
            restoreProperty("java.version", originalVersion);
        }
        assertThat(commands).hasSize(3);
        List<String> genKey = commands.get(0);
        assertThat(Path.of(genKey.get(0)).getFileName().toString()).isIn("keytool", "keytool.exe");
        assertThat(genKey).contains("-genkeypair", "-keyalg", "DSA", "-keysize", "1024",
            "-storepass:env", "CONTINEW_LICENSE_STOREPASS", "-keypass:env",
            "CONTINEW_LICENSE_KEYPASS");
        assertThat(valueAfter(genKey, "-alias")).isEqualTo(customerName + "-private-alias");
        assertThat(valueAfter(genKey, "-dname"))
            .isEqualTo("CN=localhost, OU=localhost, O=localhost, L=SH, ST=SH, C=CN");
        assertThat(Integer.parseInt(valueAfter(genKey, "-validity"))).isPositive();
        assertThat(environments.get(0))
            .containsEntry("CONTINEW_LICENSE_STOREPASS", storePass)
            .containsEntry("CONTINEW_LICENSE_KEYPASS", keyPass);

        List<String> exportCert = commands.get(1);
        assertThat(exportCert).contains("-exportcert", "-storepass:env");
        assertThat(valueAfter(exportCert, "-alias")).isEqualTo(customerName + "-private-alias");
        assertThat(valueAfter(exportCert, "-file")).endsWith("certfile.cer");

        List<String> importCert = commands.get(2);
        assertThat(importCert).contains("-noprompt", "-import", "-storepass:env");
        assertThat(valueAfter(importCert, "-alias")).isEqualTo(customerName + "-public-alias");

        for (List<String> command : commands) {
            assertThat(command).noneMatch(arg -> arg.contains(storePass) || arg.contains(keyPass));
            assertThat(command).doesNotContain("/bin/sh", "cmd.exe", "-c");
        }
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @DisplayName("keytool 失败时清理半成品目录并包装为 LicenseException")
    void shouldCleanupPartialDirectoryWhenKeytoolFails(@TempDir Path tempDir) throws Exception {
        Path saveRoot = tempDir.resolve("licenses");
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList(), anyMap()))
                .thenThrow(new IOException("模拟 keytool 失败"));
            assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("生成证书失败")
                .hasCauseInstanceOf(IOException.class);
        }
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @DisplayName("真实 keytool 生成证书：支持特殊字符客户名与密码且不触发 shell 注入")
    void shouldGenerateLicenseEndToEndWithoutShellInjection(@TempDir Path tempDir)
        throws Exception {
        String customerName = "Acme 客户;$(echo x) (test)";
        String password = "p@ss;word $(id) 123";
        Path saveRoot = tempDir.resolve("licenses");
        LicenseCreatorParamVO param = buildParam("  " + customerName + "  ", password, password,
            saveRoot);
        param.setLicenseExtraModel(LicenseCreateService.getInstance().getServerInfo());

        LicenseCreateService.getInstance().generateLicense(param);

        try (Stream<Path> dirs = Files.list(saveRoot)) {
            List<Path> customerDirs = dirs.toList();
            assertThat(customerDirs).hasSize(1);
            Path customerDir = customerDirs.get(0);
            assertThat(customerDir.getFileName().toString()).startsWith(customerName);
            assertThat(customerDir.resolve("license.lic")).isRegularFile();
            assertThat(customerDir.resolve("privateKeys.keystore")).isRegularFile();
            assertThat(customerDir.resolve("publicCerts.keystore")).isRegularFile();
            assertThat(customerDir.resolve("clientLicense.zip")).isRegularFile();
            assertThat(customerDir.resolve("certfile.cer")).doesNotExist();
            if (Files.getFileStore(customerDir).supportsFileAttributeView("posix")) {
                assertThat(
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(customerDir)))
                    .isEqualTo("rwx------");
            }
            try (ZipFile zip = new ZipFile(customerDir.resolve("clientLicense.zip").toFile())) {
                assertThat(zip.getFileHeaders()).extracting(FileHeader::getFileName)
                    .containsExactlyInAnyOrder("clientConfig.json", "publicCerts.keystore",
                        "license.lic");
            }
        }
    }

    private static void assertGenerateFails(LicenseCreatorParamVO param, String message) {
        assertThatThrownBy(() -> LicenseCreateService.getInstance().generateLicense(param))
            .isInstanceOf(LicenseException.class)
            .hasMessage(message);
    }

    private static LicenseCreatorParamVO buildParam(String customerName,
        String storePass,
        String keyPass,
        Path saveDir) {
        LicenseCreatorParamVO param = new LicenseCreatorParamVO();
        param.setCustomerName(customerName);
        param.setStorePass(storePass);
        param.setKeyPass(keyPass);
        param.setExpireTime(new Date(System.currentTimeMillis() + 7L * DAY_MILLIS));
        param.setDescription("unit-test");
        param.setLicenseSavePath(saveDir.toString());
        return param;
    }

    private static String valueAfter(List<String> command, String option) {
        int index = command.indexOf(option);
        assertThat(index).isGreaterThanOrEqualTo(0);
        assertThat(index + 1).isLessThan(command.size());
        return command.get(index + 1);
    }

    private static void assertDirectoryEmpty(Path directory) throws IOException {
        assertThat(directory).isDirectory();
        try (Stream<Path> entries = Files.list(directory)) {
            assertThat(entries).isEmpty();
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
