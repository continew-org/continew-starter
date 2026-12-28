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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseCreatorParamVO;
import top.continew.starter.license.model.LicenseExtraModel;
import top.continew.starter.license.util.ExecCmdUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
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
        for (String controlName : List.of("acme\nbad", "acme\u0001bad", "acme\u007fbad",
            "acme\u0085bad", "acme\u2028bad", "acme\u2029bad", "acme\u202Abad",
            "acme\u202Ebad", "acme\u2066bad", "acme\u2069bad")) {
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
        LicenseCreateService service = LicenseCreateService.getInstance();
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
                assertThatThrownBy(() -> service.generateLicense(param))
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
        LicenseCreateService service = LicenseCreateService.getInstance();
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList(), anyMap()))
                .thenThrow(new IOException("模拟 keytool 失败"));
            assertThatThrownBy(() -> service.generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("生成证书失败")
                .hasCauseInstanceOf(IOException.class);
        }
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @DisplayName("当前 JDK 缺少 keytool 时 fail-closed，不回退 PATH 并清理半成品目录")
    void shouldFailClosedWhenKeytoolMissing(@TempDir Path tempDir) throws Exception {
        Path saveRoot = tempDir.resolve("licenses");
        Path fakeJavaHome = Files.createDirectory(tempDir.resolve("fake-jdk"));
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);
        String originalJavaHome = System.getProperty("java.home");
        LicenseCreateService service = LicenseCreateService.getInstance();
        try {
            System.setProperty("java.home", fakeJavaHome.toString());
            assertThatThrownBy(() -> service.generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("生成证书失败")
                .satisfies(e -> assertThat(e.getCause()).isInstanceOf(IOException.class)
                    .hasMessageContaining("keytool"));
        } finally {
            restoreProperty("java.home", originalJavaHome);
        }
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("保存路径拒绝符号链接目录与其他用户可写目录")
    void shouldRejectUnsafeBaseDirectory(@TempDir Path tempDir) throws Exception {
        Path realBase = Files.createDirectory(tempDir.resolve("real-base"));
        Path linkBase = tempDir.resolve("link-base");
        Files.createSymbolicLink(linkBase, realBase);
        assertGenerateFails(buildParam("acme", "pass1234", "pass1234", linkBase),
            "证书保存路径不能为符号链接");
        assertDirectoryEmpty(realBase);

        Files.setPosixFilePermissions(realBase, PosixFilePermissions.fromString("rwxrwxrwx"));
        assertGenerateFails(buildParam("acme", "pass1234", "pass1234", realBase),
            "证书保存路径不能为其他用户可写目录");

        Files.setAttribute(realBase, "unix:mode", 01777);
        assertGenerateFails(buildParam("acme", "pass1234", "pass1234", realBase),
            "证书保存路径不能为其他用户可写目录");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("失败清理遇到符号链接仅删除链接本身，不删除目标目录内容")
    void shouldDeleteSymlinkWithoutTouchingTargetWhenCleanup(@TempDir Path tempDir)
        throws Exception {
        Path saveRoot = tempDir.resolve("licenses");
        Path targetDir = Files.createDirectory(tempDir.resolve("target"));
        Path sentinel = Files.writeString(targetDir.resolve("sentinel.txt"), "keep");
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList(), anyMap()))
                .thenAnswer(invocation -> {
                    List<String> command = invocation.getArgument(0);
                    if (command.contains("-genkeypair")) {
                        Path keystore = Path.of(valueAfter(command, "-keystore"));
                        Files.writeString(keystore, "private");
                        Files.createSymbolicLink(keystore.getParent().resolve("escape-link"),
                            targetDir);
                        throw new IOException("模拟 keytool 失败");
                    }
                    return "";
                });
            assertGenerateFails(param, "生成证书失败");
        }
        assertThat(sentinel).hasContent("keep");
        assertThat(Files.exists(targetDir.resolve("escape-link"))).isFalse();
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("关键步骤前发现输出目录被替换为符号链接时失败，且清理不删除目标内容")
    void shouldRejectReplacedOutputDirectorySymlink(@TempDir Path tempDir) throws Exception {
        Path saveRoot = tempDir.resolve("licenses");
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside"));
        Path sentinel = Files.writeString(outsideDir.resolve("sentinel.txt"), "keep");
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);
        LicenseCreateService service = LicenseCreateService.getInstance();
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList(), anyMap()))
                .thenAnswer(invocation -> {
                    List<String> command = invocation.getArgument(0);
                    if (command.contains("-genkeypair")) {
                        Path keystore = Path.of(valueAfter(command, "-keystore"));
                        Path customerDir = keystore.getParent();
                        Files.writeString(outsideDir.resolve("privateKeys.keystore"), "private");
                        Files.delete(customerDir);
                        Files.createSymbolicLink(customerDir, outsideDir);
                    }
                    return "";
                });
            assertThatThrownBy(() -> service.generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("证书输出目录异常");
        }
        assertThat(sentinel).hasContent("keep");
        assertThat(outsideDir.resolve("privateKeys.keystore")).exists();
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("保存路径目录所有者与当前运行账户不一致或无法取得运行账户时拒绝")
    void shouldRejectBaseDirectoryOwnedByOtherUser(@TempDir Path tempDir) throws Exception {
        Path saveRoot = Files.createDirectory(tempDir.resolve("licenses"));
        String originalUser = System.getProperty("user.name");
        try {
            System.setProperty("user.name", "continew-other-owner");
            assertGenerateFails(buildParam("acme", "pass1234", "pass1234", saveRoot),
                "证书保存路径必须为当前运行账户所有");
            System.setProperty("user.name", "");
            assertGenerateFails(buildParam("acme", "pass1234", "pass1234", saveRoot),
                "无法校验证书保存路径所有者");
        } finally {
            restoreProperty("user.name", originalUser);
        }
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("保存路径上级目录为非粘滞的其他用户可写目录时拒绝")
    void shouldRejectWritableNonStickyParentDirectory(@TempDir Path tempDir) throws Exception {
        Path sharedParent = Files.createDirectory(tempDir.resolve("shared"));
        Files.setPosixFilePermissions(sharedParent, PosixFilePermissions.fromString("rwxrwxrwx"));
        Path saveRoot = sharedParent.resolve("licenses");
        assertGenerateFails(buildParam("acme", "pass1234", "pass1234", saveRoot),
            "证书保存路径上级目录不能为其他用户可写目录");
        assertThat(saveRoot).doesNotExist();

        Files.createDirectory(saveRoot);
        assertGenerateFails(buildParam("acme", "pass1234", "pass1234", saveRoot),
            "证书保存路径上级目录不能为其他用户可写目录");
        assertDirectoryEmpty(saveRoot);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("保存路径上级目录为粘滞的可写目录时允许")
    void shouldAllowStickyWritableParentDirectory(@TempDir Path tempDir) throws Exception {
        Path stickyParent = Files.createDirectory(tempDir.resolve("sticky"));
        Files.setPosixFilePermissions(stickyParent, PosixFilePermissions.fromString("rwxrwxrwx"));
        Files.setAttribute(stickyParent, "unix:mode", 01777);
        Path saveRoot = Files.createDirectory(stickyParent.resolve("licenses"));
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);

        LicenseCreateService.getInstance().generateLicense(param);

        try (Stream<Path> dirs = Files.list(saveRoot)) {
            assertThat(dirs.toList()).hasSize(1);
        }
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("读取 POSIX 权限发生 I/O 失败时 fail-closed 拒绝保存路径及其上级目录")
    void shouldFailClosedWhenPosixPermissionsReadFails(@TempDir Path tempDir) throws Exception {
        Path saveRoot = Files.createDirectory(tempDir.resolve("licenses"));
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", saveRoot);
        LicenseCreateService service = LicenseCreateService.getInstance();
        try (MockedStatic<Files> mocked = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            mocked.when(() -> Files.getPosixFilePermissions(any(Path.class),
                any(LinkOption[].class))).thenThrow(new IOException("模拟权限读取失败"));
            assertThatThrownBy(() -> service.generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("无法校验证书保存路径权限")
                .hasCauseInstanceOf(IOException.class);
        }
        assertDirectoryEmpty(saveRoot);

        Path missingRoot = tempDir.resolve("missing-parent").resolve("licenses");
        LicenseCreatorParamVO parentParam = buildParam("acme", "pass1234", "pass1234",
            missingRoot);
        try (MockedStatic<Files> mocked = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            mocked.when(() -> Files.getPosixFilePermissions(any(Path.class),
                any(LinkOption[].class))).thenThrow(new IOException("模拟权限读取失败"));
            assertThatThrownBy(() -> service.generateLicense(parentParam))
                .isInstanceOf(LicenseException.class)
                .hasMessage("无法校验证书保存路径上级目录权限")
                .hasCauseInstanceOf(IOException.class);
        }
        assertThat(missingRoot).doesNotExist();
    }

    @Test
    @DisplayName("读取上级目录属性发生 I/O 失败时 fail-closed 拒绝")
    void shouldFailClosedWhenParentAttributesReadFails(@TempDir Path tempDir) {
        Path missingRoot = tempDir.resolve("missing-parent").resolve("licenses");
        LicenseCreatorParamVO param = buildParam("acme", "pass1234", "pass1234", missingRoot);
        LicenseCreateService service = LicenseCreateService.getInstance();
        try (MockedStatic<Files> mocked = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            mocked.when(() -> Files.readAttributes(any(Path.class), eq(BasicFileAttributes.class),
                any(LinkOption[].class))).thenThrow(new IOException("模拟目录属性读取失败"));
            assertThatThrownBy(() -> service.generateLicense(param))
                .isInstanceOf(LicenseException.class)
                .hasMessage("无法校验证书保存路径上级目录权限")
                .hasCauseInstanceOf(IOException.class);
        }
        assertThat(missingRoot).doesNotExist();
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("文件系统不支持 POSIX 权限读取时跳过所有者与权限校验")
    void shouldSkipOwnerAndPermissionCheckWhenPosixUnsupported(@TempDir Path tempDir)
        throws Exception {
        Path saveRoot = Files.createDirectory(tempDir.resolve("licenses"));
        Files.setPosixFilePermissions(saveRoot, PosixFilePermissions.fromString("rwxrwxrwx"));
        String originalUser = System.getProperty("user.name");
        try {
            try (MockedStatic<Files> mocked = mockStatic(Files.class, CALLS_REAL_METHODS)) {
                mocked.when(() -> Files.getPosixFilePermissions(any(Path.class),
                    any(LinkOption[].class)))
                    .thenThrow(new UnsupportedOperationException("模拟非 POSIX 文件系统"));
                System.setProperty("user.name", "continew-other-owner");
                LicenseCreateService.getInstance()
                    .generateLicense(buildParam("acme", "pass1234", "pass1234", saveRoot));
            }
        } finally {
            restoreProperty("user.name", originalUser);
        }
        try (Stream<Path> dirs = Files.list(saveRoot)) {
            assertThat(dirs.toList()).hasSize(1);
        }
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
                for (String fileName : List.of("privateKeys.keystore", "publicCerts.keystore",
                    "clientConfig.json", "clientLicense.zip", "license.lic")) {
                    assertThat(PosixFilePermissions
                        .toString(Files.getPosixFilePermissions(customerDir.resolve(fileName))))
                        .isEqualTo("rw-------");
                }
            }
            try (ZipFile zip = new ZipFile(customerDir.resolve("clientLicense.zip").toFile())) {
                assertThat(zip.getFileHeaders()).extracting(FileHeader::getFileName)
                    .containsExactlyInAnyOrder("clientConfig.json", "publicCerts.keystore",
                        "license.lic");
            }
        }
    }

    private static void assertGenerateFails(LicenseCreatorParamVO param, String message) {
        LicenseCreateService service = LicenseCreateService.getInstance();
        assertThatThrownBy(() -> service.generateLicense(param))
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
