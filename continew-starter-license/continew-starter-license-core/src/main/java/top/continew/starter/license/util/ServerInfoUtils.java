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

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.io.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.core.util.CollUtils;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseExtraModel;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 服务器信息工具类
 *
 * @author Rong.Jia
 * @since 2.12.0
 */
public class ServerInfoUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerInfoUtils.class);

    private static final String CPU_SERIAL_VBS = """
        Set objWMIService = GetObject("winmgmts:\\\\.\\root\\cimv2")
        Set colItems = objWMIService.ExecQuery("Select * from Win32_Processor")

        For Each objItem In colItems
            WScript.Echo objItem.ProcessorId
            Exit For ' do the first cpu only!
        Next
        """;

    private static final String MAIN_BOARD_SERIAL_VBS = """
        Set objWMIService = GetObject("winmgmts:\\\\.\\root\\cimv2")
        Set colItems = objWMIService.ExecQuery _
           ("Select * from Win32_BaseBoard")
        For Each objItem in colItems
            Wscript.Echo objItem.SerialNumber
            exit for  ' do the first cpu only!
        Next
        """;

    /**
     * 服务器硬件信息不可变快照
     *
     * @param ipAddress       IP 地址集合
     * @param macAddress      MAC 地址集合
     * @param cpuSerial       CPU 序列号
     * @param mainBoardSerial 主板序列号
     */
    private record ServerInfoSnapshot(Set<String> ipAddress, Set<String> macAddress,
        String cpuSerial,
        String mainBoardSerial) {
    }

    /**
     * 服务器信息容器
     */
    private static class ServerInfosContainer {

        private static final AtomicReference<ServerInfoSnapshot> SNAPSHOT = new AtomicReference<>();
    }

    /**
     * 禁止实例化（工具类）
     */
    private ServerInfoUtils() {
    }

    /**
     * 清空服务器硬件信息缓存
     */
    static void clearCache() {
        ServerInfosContainer.SNAPSHOT.set(null);
    }

    /**
     * 组装需要额外校验的License参数
     *
     * @return {@link LicenseExtraModel }
     */
    public static LicenseExtraModel getServerInfos() {
        LicenseExtraModel result = new LicenseExtraModel();
        try {
            ServerInfoSnapshot snapshot = getOrInitSnapshot();
            result.setIpAddress(snapshot.ipAddress());
            result.setMacAddress(snapshot.macAddress());
            result.setCpuSerial(snapshot.cpuSerial());
            result.setMainBoardSerial(snapshot.mainBoardSerial());
        } catch (Exception e) {
            LOGGER.error("获取服务器硬件信息异常", e);
            throw new LicenseException("获取服务器硬件信息异常", e);
        }
        return result;
    }

    /**
     * 线程安全初始化并缓存服务器硬件信息快照
     *
     * @return 服务器硬件信息不可变快照
     * @throws SocketException 获取网络接口信息失败
     */
    private static ServerInfoSnapshot getOrInitSnapshot() throws SocketException {
        ServerInfoSnapshot current = ServerInfosContainer.SNAPSHOT.get();
        if (current != null) {
            return current;
        }
        synchronized (ServerInfosContainer.class) {
            current = ServerInfosContainer.SNAPSHOT.get();
            if (current == null) {
                Set<String> ipAddress = Collections.unmodifiableSet(getIpAddress());
                Set<String> macAddress = Collections.unmodifiableSet(getMacAddress());
                current = new ServerInfoSnapshot(ipAddress, macAddress, getCpuSerial(),
                    getMainBoardSerial());
                ServerInfosContainer.SNAPSHOT.set(current);
            }
            return current;
        }
    }

    /**
     * 获取服务器临时磁盘位置
     *
     * @return {@link String}
     */
    public static String getServerTempPath() {
        return System.getProperty("user.dir");
    }

    /**
     * 在仅当前用户可访问的私有临时目录中创建脚本文件，避免共享临时目录下的脚本被其他用户篡改
     *
     * @param suffix  脚本文件后缀
     * @param content 脚本内容
     * @return 脚本文件路径（调用方须在 finally 中连同其父目录一并删除）
     * @throws IOException 创建或写入文件失败
     */
    private static Path createPrivateTempScript(String suffix, String content) throws IOException {
        Path tempDir = createPrivateTempDirectory();
        try {
            Path script = createPrivateTempFile(tempDir, suffix);
            Files.writeString(script, content, StandardCharsets.UTF_8);
            return script;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tempDir, e);
            throw e;
        }
    }

    /**
     * 尽力删除临时路径，失败时挂到主异常或记录警告日志
     *
     * @param path    待删除路径
     * @param primary 主异常，可为 {@code null}
     */
    private static void deleteQuietly(Path path, Throwable primary) {
        if (path == null) {
            return;
        }
        try {
            FileUtil.del(path);
        } catch (RuntimeException ex) {
            if (primary != null) {
                primary.addSuppressed(ex);
            } else {
                LOGGER.warn("清理临时目录失败: {}", path, ex);
            }
        }
    }

    /**
     * 在给定目录中创建临时脚本文件：POSIX 系统在创建时即限定属主可读写（rw-------），
     * 非 POSIX 系统退回默认权限（文件位于属主独占目录内，同样受保护）
     *
     * @param dir    目录
     * @param suffix 文件后缀
     * @return 临时文件路径
     * @throws IOException 创建失败时抛出
     */
    private static Path createPrivateTempFile(Path dir, String suffix) throws IOException {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE);
            return Files.createTempFile(dir, "hw-info", suffix,
                PosixFilePermissions.asFileAttribute(perms));
        } catch (UnsupportedOperationException e) {
            return Files.createTempFile(dir, "hw-info", suffix);
        }
    }

    /**
     * 创建仅当前用户可访问（rwx------）的私有临时目录，避免共享临时目录下的脚本被其他用户读写
     *
     * @return 私有临时目录
     * @throws IOException 创建失败时抛出
     */
    // S5443 针对 POSIX 世界可写临时目录：POSIX 分支已显式限定 rwx------；
    // 非 POSIX 分支使用系统临时目录按用户 ACL 隔离，不存在世界可写问题
    @SuppressWarnings("java:S5443")
    private static Path createPrivateTempDirectory() throws IOException {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
            return Files.createTempDirectory("continew-license-",
                PosixFilePermissions.asFileAttribute(perms));
        } catch (UnsupportedOperationException e) {
            return Files.createTempDirectory("continew-license-");
        }
    }

    /**
     * 获取 Windows 脚本宿主 cscript 的绝对路径，避免依赖可被篡改的 PATH 环境变量
     *
     * @return cscript 可执行文件路径
     */
    private static String getWindowsCscriptPath() {
        String systemRoot = System.getenv("SystemRoot");
        if (!isSafeWindowsRoot(systemRoot)) {
            systemRoot = "C:\\Windows";
        }
        return systemRoot + "\\System32\\cscript.exe";
    }

    /**
     * 校验 Windows 系统根目录格式：仅接受盘符根路径，拒绝控制字符、路径分隔符与上级目录引用
     *
     * @param systemRoot 环境变量 SystemRoot 取值
     * @return 格式合法时返回 true
     */
    private static boolean isSafeWindowsRoot(String systemRoot) {
        if (systemRoot == null || systemRoot.length() < 3 || !Character
            .isLetter(systemRoot.charAt(0)) || systemRoot.charAt(1) != ':' || systemRoot
                .charAt(2) != '\\') {
            return false;
        }
        if (systemRoot.contains("..")) {
            return false;
        }
        for (int i = 0; i < systemRoot.length(); i++) {
            char ch = systemRoot.charAt(i);
            if (ch < 0x20 || ch == 0x7F || "\"<>|?*".indexOf(ch) >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 通过私有临时脚本执行 Windows WMI 查询，并确保脚本及其父目录在成功或失败后均被清理
     *
     * @param scriptContent VBS 脚本内容
     * @return 命令输出（去除首尾空白）
     * @throws IOException 脚本创建或命令执行失败时抛出
     */
    static String queryWindowsScript(String scriptContent) throws IOException {
        Path script = createPrivateTempScript(".vbs", scriptContent);
        try {
            List<String> command = List.of(getWindowsCscriptPath(), "//NoLogo", script.toString());
            return ExecCmdUtil.execCommand(command).trim();
        } finally {
            deleteQuietly(script.getParent(), null);
        }
    }

    /**
     * 获取CPU序列号
     *
     * @return String CPU 序列号
     */
    public static String getCpuSerial() {
        return FileUtil.isWindows() ? getWindowCpuSerial() : getLinuxCpuSerial();
    }

    /**
     * 获取主板序列号
     *
     * @return String 主板序列号
     */
    public static String getMainBoardSerial() {
        return FileUtil.isWindows() ? getWindowMainBoardSerial() : getLinuxMainBoardSerial();
    }

    /**
     * 获取linux cpu 序列号
     *
     * @return {@link String}
     */
    private static String getLinuxCpuSerial() {
        try {
            return parseCpuSerial(ExecCmdUtil.execCommand("dmidecode"));
        } catch (IOException e) {
            LOGGER.error("获取 Linux CPU 序列号失败: {}", e.getMessage());
            return StringConstants.EMPTY;
        }
    }

    /**
     * 从 dmidecode 输出中解析 CPU UUID 序列号
     *
     * @param dmidecodeOutput dmidecode 标准输出
     * @return CPU 序列号，未匹配时返回空字符串
     */
    static String parseCpuSerial(String dmidecodeOutput) {
        if (dmidecodeOutput == null || dmidecodeOutput.isEmpty()) {
            return StringConstants.EMPTY;
        }
        for (String line : dmidecodeOutput.split("\\R")) {
            int index = line.toLowerCase(Locale.ROOT).indexOf("uuid");
            if (index >= 0) {
                String value = line.substring(index + "uuid".length());
                int colonIndex = value.indexOf(':');
                if (colonIndex >= 0) {
                    value = value.substring(colonIndex + 1);
                }
                value = value.trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return StringConstants.EMPTY;
    }

    /**
     * 获取Window cpu 序列号
     *
     * @return {@link String}
     */
    private static String getWindowCpuSerial() {
        try {
            return queryWindowsScript(CPU_SERIAL_VBS).trim();
        } catch (Exception e) {
            LOGGER.error("获取 window CPU 序列号失败, {}", e.getMessage());
            return StringConstants.EMPTY;
        }
    }

    /**
     * 获取Linux主板序列号
     *
     * @return {@link String}
     */
    private static String getLinuxMainBoardSerial() {
        try {
            return parseMainBoardSerial(ExecCmdUtil.execCommand("dmidecode"));
        } catch (IOException e) {
            LOGGER.error("获取 Linux 主板序列号失败: {}", e.getMessage());
            return StringConstants.EMPTY;
        }
    }

    /**
     * 从 dmidecode 输出中解析主板序列号（取最后一条 Serial Number 行的第三列）
     *
     * @param dmidecodeOutput dmidecode 标准输出
     * @return 主板序列号，未匹配时返回空字符串
     */
    static String parseMainBoardSerial(String dmidecodeOutput) {
        if (dmidecodeOutput == null || dmidecodeOutput.isEmpty()) {
            return StringConstants.EMPTY;
        }
        String result = StringConstants.EMPTY;
        for (String line : dmidecodeOutput.split("\\R")) {
            if (line.contains("Serial Number")) {
                String[] fields = line.trim().split("\\s+");
                result = fields.length >= 3 ? fields[2] : StringConstants.EMPTY;
            }
        }
        return result;
    }

    /**
     * 获取window主板序列号
     *
     * @return {@link String}
     */
    private static String getWindowMainBoardSerial() {
        try {
            return queryWindowsScript(MAIN_BOARD_SERIAL_VBS).trim();
        } catch (Exception e) {
            LOGGER.error("获取 Window 主板序列号失败, {}", e.getMessage());
            return StringConstants.EMPTY;
        }
    }

    /**
     * <p>获取Mac地址</p>
     * <p>硬件地址不可用的网卡（返回 null/空）不进入结果集合，不产生 null 元素</p>
     *
     * @return List&lt;String&gt; Mac地址
     * @throws SocketException 获取网络接口信息失败
     */
    public static Set<String> getMacAddress() throws SocketException {
        // 获取所有网络接口
        Set<InetAddress> inetAddresses = getLocalAllInetAddress();
        if (CollectionUtil.isNotEmpty(inetAddresses)) {
            // mapToSet 默认过滤 null 元素，硬件地址不可用的网卡在此处被跳过
            return CollUtils.mapToSet(inetAddresses, ServerInfoUtils::getMacByInetAddress);
        }
        return Collections.emptySet();
    }

    /**
     * <p>获取IP地址</p>
     *
     * @return List&lt;String&gt; IP地址
     * @throws SocketException 获取网络接口信息失败
     */
    public static Set<String> getIpAddress() throws SocketException {
        // 获取所有网络接口
        Set<InetAddress> inetAddresses = getLocalAllInetAddress();
        if (CollectionUtil.isNotEmpty(inetAddresses)) {
            return CollUtils.mapToSet(inetAddresses, InetAddress::getHostAddress);
        }
        return Collections.emptySet();
    }

    /**
     * <p>获取某个网络地址对应的Mac地址</p>
     *
     * @param inetAddr 网络地址
     * @return String Mac地址
     */
    private static String getMacByInetAddress(InetAddress inetAddr) {
        try {
            NetworkInterface networkInterface = NetworkInterface.getByInetAddress(inetAddr);
            // 虚拟网卡或不可达网卡可能拿不到硬件地址，跳过而不是抛 NPE
            if (networkInterface == null) {
                return null;
            }
            byte[] mac = networkInterface.getHardwareAddress();
            // 硬件地址不可用（返回 null）或不适用于 MAC 采集（空数组）时跳过
            if (mac == null || mac.length == 0) {
                return null;
            }
            StringBuilder stringBuilder = new StringBuilder();
            for (int i = 0; i < mac.length; i++) {
                if (i != 0) {
                    stringBuilder.append("-");
                }
                // 将十六进制byte转化为字符串
                String temp = Integer.toHexString(mac[i] & 0xff);
                if (temp.length() == 1) {
                    stringBuilder.append("0").append(temp);
                } else {
                    stringBuilder.append(temp);
                }
            }
            return stringBuilder.toString().toUpperCase();
        } catch (SocketException e) {
            LOGGER.error("getMacByInetAddress {}", e.getMessage());
        }
        return null;
    }

    /**
     * <p>获取当前服务器所有符合条件的网络地址</p>
     *
     * @return List&lt;InetAddress&gt; 网络地址列表
     * @throws SocketException 获取网络接口信息失败
     */
    private static Set<InetAddress> getLocalAllInetAddress() throws SocketException {
        Set<InetAddress> result = CollUtil.newHashSet();
        // 遍历所有的网络接口
        for (Enumeration<NetworkInterface> networkInterfaces = NetworkInterface
            .getNetworkInterfaces(); networkInterfaces.hasMoreElements();) {
            NetworkInterface ni = networkInterfaces.nextElement();
            // 在所有的接口下再遍历IP
            for (Enumeration<InetAddress> addresses = ni.getInetAddresses(); addresses
                .hasMoreElements();) {
                InetAddress address = addresses.nextElement();
                // 排除LoopbackAddress、SiteLocalAddress、LinkLocalAddress、MulticastAddress类型的IP地址
                if (!address.isLoopbackAddress() && !address.isLinkLocalAddress()
                    && !address.isMulticastAddress()) {
                    result.add(address);
                }
            }
        }
        return result;
    }
}
