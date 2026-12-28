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

package top.continew.starter.license.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.mockito.MockedStatic;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseExtraModel;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link ServerInfoUtils} 服务器信息采集测试，断言不绑定具体平台与网络环境特征。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ServerInfoUtilsTest {

    @Test
    @DisplayName("getServerTempPath 返回当前工作目录")
    void shouldReturnWorkingDirectoryAsTempPath() {
        assertThat(ServerInfoUtils.getServerTempPath()).isEqualTo(System.getProperty("user.dir"));
    }

    @Test
    @DisplayName("getIpAddress 返回非 null 集合，元素非空白")
    void shouldCollectIpAddressSet() throws Exception {
        Set<String> ipAddresses = ServerInfoUtils.getIpAddress();
        assertThat(ipAddresses).isNotNull();
        for (String ipAddress : ipAddresses) {
            assertThat(ipAddress).isNotBlank();
        }
    }

    @Test
    @DisplayName("getMacAddress 正常返回 MAC 格式集合，硬件地址不可用的网卡被跳过")
    void shouldCollectMacAddressSet() throws Exception {
        Set<String> macAddresses = ServerInfoUtils.getMacAddress();
        assertThat(macAddresses).isNotNull().doesNotContainNull();
        for (String macAddress : macAddresses) {
            assertThat(macAddress).matches("([0-9A-F]{2}-){5}[0-9A-F]{2}");
        }
    }

    @Test
    @DisplayName("按地址未找到网卡时跳过，不抛 NPE 也不进入集合")
    void shouldSkipWhenNicNotFoundByInetAddress() throws Exception {
        try (MockedStatic<NetworkInterface> mocked = mockStatic(NetworkInterface.class)) {
            InetAddress address = InetAddress.getByName("192.168.1.10");
            NetworkInterface nic = mock(NetworkInterface.class);
            when(nic.getInetAddresses()).thenReturn(Collections.enumeration(Collections
                .singletonList(address)));
            mocked.when(NetworkInterface::getNetworkInterfaces)
                .thenReturn(Collections.enumeration(Collections.singletonList(nic)));
            mocked.when(() -> NetworkInterface.getByInetAddress(any())).thenReturn(null);

            Set<String> macAddresses = ServerInfoUtils.getMacAddress();

            assertThat(macAddresses).isNotNull();
            assertThat(macAddresses).isEmpty();
        }
    }

    @Test
    @DisplayName("网卡 getHardwareAddress 返回 null 时跳过该网卡，不抛 NPE 也不进入集合")
    void shouldSkipNicWithNullHardwareAddress() throws Exception {
        try (MockedStatic<NetworkInterface> mocked = mockStatic(NetworkInterface.class)) {
            InetAddress address = InetAddress.getByName("192.168.1.10");
            NetworkInterface nic = mock(NetworkInterface.class);
            when(nic.getInetAddresses()).thenReturn(Collections.enumeration(Collections
                .singletonList(address)));
            when(nic.getHardwareAddress()).thenReturn(null);
            mocked.when(NetworkInterface::getNetworkInterfaces)
                .thenReturn(Collections.enumeration(Collections.singletonList(nic)));
            mocked.when(() -> NetworkInterface.getByInetAddress(any())).thenReturn(nic);

            Set<String> macAddresses = ServerInfoUtils.getMacAddress();

            assertThat(macAddresses).isNotNull();
            assertThat(macAddresses).isEmpty();
        }
    }

    @Test
    @DisplayName("网卡 getHardwareAddress 返回空数组时跳过该网卡，不产生空串元素")
    void shouldSkipNicWithEmptyHardwareAddress() throws Exception {
        try (MockedStatic<NetworkInterface> mocked = mockStatic(NetworkInterface.class)) {
            InetAddress address = InetAddress.getByName("192.168.1.10");
            NetworkInterface nic = mock(NetworkInterface.class);
            when(nic.getInetAddresses()).thenReturn(Collections.enumeration(Collections
                .singletonList(address)));
            when(nic.getHardwareAddress()).thenReturn(new byte[0]);
            mocked.when(NetworkInterface::getNetworkInterfaces)
                .thenReturn(Collections.enumeration(Collections.singletonList(nic)));
            mocked.when(() -> NetworkInterface.getByInetAddress(any())).thenReturn(nic);

            Set<String> macAddresses = ServerInfoUtils.getMacAddress();

            assertThat(macAddresses).isNotNull();
            assertThat(macAddresses).isEmpty();
        }
    }

    @Test
    @DisplayName("网卡 getHardwareAddress 抛 SocketException 时跳过该网卡，整体采集不失败")
    void shouldSkipNicThrowingSocketException() throws Exception {
        try (MockedStatic<NetworkInterface> mocked = mockStatic(NetworkInterface.class)) {
            InetAddress address = InetAddress.getByName("192.168.1.10");
            NetworkInterface nic = mock(NetworkInterface.class);
            when(nic.getInetAddresses()).thenReturn(Collections.enumeration(Collections
                .singletonList(address)));
            when(nic.getHardwareAddress()).thenThrow(new SocketException("模拟网卡硬件地址不可用"));
            mocked.when(NetworkInterface::getNetworkInterfaces)
                .thenReturn(Collections.enumeration(Collections.singletonList(nic)));
            mocked.when(() -> NetworkInterface.getByInetAddress(any())).thenReturn(nic);

            Set<String> macAddresses = ServerInfoUtils.getMacAddress();

            assertThat(macAddresses).isNotNull();
            assertThat(macAddresses).isEmpty();
        }
    }

    @Test
    @DisplayName("getCpuSerial 采集失败时返回空串而非 null")
    void shouldReturnNonNullCpuSerial() {
        assertThat(ServerInfoUtils.getCpuSerial()).isNotNull();
    }

    @Test
    @DisplayName("getMainBoardSerial 采集失败时返回空串而非 null")
    void shouldReturnNonNullMainBoardSerial() {
        assertThat(ServerInfoUtils.getMainBoardSerial()).isNotNull();
    }

    @Test
    @DisplayName("getServerInfos 正常组装全部校验信息且 MAC 集合无 null 元素")
    void shouldAssembleLicenseExtraModel() {
        LicenseExtraModel serverInfos = ServerInfoUtils.getServerInfos();
        assertThat(serverInfos).isNotNull();
        assertThat(serverInfos.getIpAddress()).isNotNull();
        assertThat(serverInfos.getMacAddress()).isNotNull();
        assertThat(serverInfos.getMacAddress()).doesNotContainNull();
        assertThat(serverInfos.getCpuSerial()).isNotNull();
        assertThat(serverInfos.getMainBoardSerial()).isNotNull();
    }

    @Test
    @DisplayName("getServerInfos 二次调用命中静态缓存，各校验信息集合为同一引用")
    void shouldReuseCachedServerInfos() {
        LicenseExtraModel first = ServerInfoUtils.getServerInfos();
        LicenseExtraModel second = ServerInfoUtils.getServerInfos();
        assertThat(second).isNotNull();
        assertThat(second.getIpAddress()).isSameAs(first.getIpAddress());
        assertThat(second.getMacAddress()).isSameAs(first.getMacAddress());
        assertThat(second.getCpuSerial()).isSameAs(first.getCpuSerial());
        assertThat(second.getMainBoardSerial()).isSameAs(first.getMainBoardSerial());
    }

    @Test
    @DisplayName("queryWindowsScript 通过参数数组调用 cscript 并在成功后删除脚本及父目录")
    void shouldQueryWindowsScriptAndCleanupOnSuccess() throws Exception {
        String scriptContent = "WScript.Echo \"CPU-123\"\r\n";
        AtomicReference<String> capturedContent = new AtomicReference<>();
        AtomicReference<List<String>> capturedCommand = new AtomicReference<>();
        String result;
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList())).thenAnswer(invocation -> {
                List<String> command = invocation.getArgument(0);
                capturedCommand.set(command);
                capturedContent.set(Files.readString(Path.of(command.get(2))));
                return "  CPU-123  ";
            });
            result = ServerInfoUtils.queryWindowsScript(scriptContent);
        }
        assertThat(result).isEqualTo("CPU-123");
        assertThat(capturedContent.get()).isEqualTo(scriptContent);
        List<String> command = capturedCommand.get();
        assertThat(command).hasSize(3);
        assertThat(command.get(0)).endsWith("cscript.exe");
        assertThat(command.get(1)).isEqualTo("//NoLogo");
        Path script = Path.of(command.get(2));
        assertThat(script).doesNotExist();
        assertThat(script.getParent()).doesNotExist();
    }

    @Test
    @DisplayName("queryWindowsScript 命令执行失败时仍删除脚本及父目录")
    void shouldCleanupWindowsScriptOnFailure() {
        AtomicReference<Path> scriptPath = new AtomicReference<>();
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand(anyList())).thenAnswer(invocation -> {
                List<String> command = invocation.getArgument(0);
                scriptPath.set(Path.of(command.get(2)));
                throw new IOException("命令执行失败");
            });
            assertThatThrownBy(() -> ServerInfoUtils.queryWindowsScript("WScript.Echo 1"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("命令执行失败");
        }
        assertThat(scriptPath.get()).doesNotExist();
        assertThat(scriptPath.get().getParent()).doesNotExist();
    }

    @Test
    @DisplayName("parseCpuSerial 解析 dmidecode UUID 行并跳过空值")
    void shouldParseCpuSerialFromDmidecodeOutput() {
        assertThat(ServerInfoUtils.parseCpuSerial(null)).isEmpty();
        assertThat(ServerInfoUtils.parseCpuSerial("")).isEmpty();
        assertThat(ServerInfoUtils.parseCpuSerial("""
            Handle 0x0004, DMI type 4, 48 bytes
            Processor Information
            \tUUID:
            \tuuid: CPU-0001
            """)).isEqualTo("CPU-0001");
        assertThat(ServerInfoUtils.parseCpuSerial("\tUUID ABC-999")).isEqualTo("ABC-999");
        assertThat(ServerInfoUtils.parseCpuSerial("Serial Number: none")).isEmpty();
    }

    @Test
    @DisplayName("parseMainBoardSerial 解析 dmidecode 主板序列号，取最后一条 Serial Number 行")
    void shouldParseMainBoardSerialFromDmidecodeOutput() {
        assertThat(ServerInfoUtils.parseMainBoardSerial(null)).isEmpty();
        assertThat(ServerInfoUtils.parseMainBoardSerial("")).isEmpty();
        assertThat(ServerInfoUtils.parseMainBoardSerial("""
            Handle 0x0002, DMI type 2, 15 bytes
            Base Board Information
            \tSerial Number: /BOARD-0001/
            \tManufacturer: Example
            \tSerial Number: /BOARD-0002/
            """)).isEqualTo("/BOARD-0002/");
        assertThat(ServerInfoUtils.parseMainBoardSerial("\tSerial Number:")).isEmpty();
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @DisplayName("Linux 下直接执行 dmidecode 解析 CPU 与主板序列号")
    void shouldExecuteDmidecodeAndParseSerialsOnLinux() throws Exception {
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand("dmidecode")).thenReturn("""
                Handle 0x0004, DMI type 4
                Processor Information
                \tUUID: CPU-0001
                Handle 0x0002, DMI type 2
                \tSerial Number: /BOARD-0001/
                """);
            assertThat(ServerInfoUtils.getCpuSerial()).isEqualTo("CPU-0001");
            assertThat(ServerInfoUtils.getMainBoardSerial()).isEqualTo("/BOARD-0001/");
            mocked.verify(() -> ExecCmdUtil.execCommand("dmidecode"), times(2));
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @DisplayName("Linux 下 dmidecode 执行失败时序列号返回空串")
    void shouldReturnEmptySerialWhenDmidecodeFailsOnLinux() throws Exception {
        try (MockedStatic<ExecCmdUtil> mocked = mockStatic(ExecCmdUtil.class)) {
            mocked.when(() -> ExecCmdUtil.execCommand("dmidecode"))
                .thenThrow(new IOException("dmidecode not found"));
            assertThat(ServerInfoUtils.getCpuSerial()).isEmpty();
            assertThat(ServerInfoUtils.getMainBoardSerial()).isEmpty();
        }
    }

    @Test
    @DisplayName("清空缓存后重新采集服务器信息")
    void shouldRecollectAfterCacheCleared() {
        ServerInfoUtils.clearCache();
        try {
            LicenseExtraModel first = ServerInfoUtils.getServerInfos();
            ServerInfoUtils.clearCache();
            LicenseExtraModel second = ServerInfoUtils.getServerInfos();
            assertThat(second.getIpAddress()).isNotSameAs(first.getIpAddress());
            assertThat(second.getMacAddress()).isNotSameAs(first.getMacAddress());
        } finally {
            ServerInfoUtils.clearCache();
        }
    }

    @Test
    @DisplayName("getServerInfos 采集网络接口异常时抛出 LicenseException 并保留原因")
    void shouldWrapServerInfoCollectionFailure() {
        ServerInfoUtils.clearCache();
        try (MockedStatic<NetworkInterface> mocked = mockStatic(NetworkInterface.class)) {
            mocked.when(NetworkInterface::getNetworkInterfaces)
                .thenThrow(new SocketException("模拟网卡枚举失败"));
            assertThatThrownBy(ServerInfoUtils::getServerInfos)
                .isInstanceOf(LicenseException.class)
                .hasMessage("获取服务器硬件信息异常")
                .hasCauseInstanceOf(SocketException.class);
        } finally {
            ServerInfoUtils.clearCache();
        }
    }
}
