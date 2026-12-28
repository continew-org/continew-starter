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

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import de.schlichtherle.license.CipherParam;
import de.schlichtherle.license.DefaultCipherParam;
import de.schlichtherle.license.DefaultLicenseParam;
import de.schlichtherle.license.KeyStoreParam;
import de.schlichtherle.license.LicenseContent;
import de.schlichtherle.license.LicenseManager;
import de.schlichtherle.license.LicenseParam;
import net.lingala.zip4j.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.manager.ServerLicenseManager;
import top.continew.starter.license.model.BuildCreatorResp;
import top.continew.starter.license.model.ConfigParam;
import top.continew.starter.license.model.CustomKeyStoreParam;
import top.continew.starter.license.model.LicenseCreatorParam;
import top.continew.starter.license.model.LicenseCreatorParamVO;
import top.continew.starter.license.model.LicenseExtraModel;
import top.continew.starter.license.util.ExecCmdUtil;
import top.continew.starter.license.util.ServerInfoUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.security.auth.x500.X500Principal;

/**
 * 证书生成接口 实现类
 *
 * @author loach
 * @since 2.12.0
 */
// java.util.Date 为 truelicense LicenseContent API 与对外参数模型（签发/过期时间）的数据边界，无法整体迁移 java.time（S2143 已在 Sonar 分析配置中按文件排除）
public class LicenseCreateService {

    private static final Logger LOGGER = LoggerFactory.getLogger(LicenseCreateService.class);

    private static final String DEFAULT_DNAME =
        "CN=localhost, OU=localhost, O=localhost, L=SH, ST=SH, C=CN";

    private static final X500Principal DEFAULT_HOLDER_ISSUER = new X500Principal(DEFAULT_DNAME);

    private static final String KEYTOOL_STOREPASS_ENV = "CONTINEW_LICENSE_STOREPASS";

    private static final String KEYTOOL_KEYPASS_ENV = "CONTINEW_LICENSE_KEYPASS";

    private static final String KEYTOOL_OPTION_ALIAS = "-alias";

    private static final String KEYTOOL_OPTION_KEYSTORE = "-keystore";

    private static final String KEYTOOL_OPTION_STOREPASS_ENV = "-storepass:env";

    private static final String KEYTOOL_OPTION_KEYPASS_ENV = "-keypass:env";

    private static final String INVALID_CUSTOMER_NAME_CHARS = "/\\:*?\"<>|";

    private static final long DAY_MILLIS = 24L * 3600L * 1000L;

    private static final int STICKY_MODE_BIT = 1 << 9;

    private static final Set<PosixFilePermission> PRIVATE_DIR_PERMISSIONS =
        PosixFilePermissions.fromString("rwx------");

    private static final Set<PosixFilePermission> PRIVATE_FILE_PERMISSIONS =
        PosixFilePermissions.fromString("rw-------");

    private LicenseCreateService() {
    }

    /**
     * 获取实例
     *
     * @return {@link LicenseCreateService }
     */
    public static LicenseCreateService getInstance() {
        return Holder.INSTANCE;
    }

    /**
     * 单例持有者：由 JVM 类加载机制保证线程安全与懒加载，无需 volatile 与同步
     */
    private static class Holder {

        private static final LicenseCreateService INSTANCE = new LicenseCreateService();
    }

    /**
     * 获取服务器信息
     *
     * @return {@link LicenseExtraModel }
     */
    public LicenseExtraModel getServerInfo() {
        return ServerInfoUtils.getServerInfos();
    }

    /**
     * 生成一个证书
     *
     * @param paramVO param vo
     * @throws Exception 例外
     */
    public void generateLicense(LicenseCreatorParamVO paramVO) throws Exception {
        BuildCreatorResp buildCreatorResp;
        try {
            buildCreatorResp = buildCreator(paramVO);
        } catch (LicenseException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new LicenseException("生成证书失败", e);
        }
        LicenseCreatorParam param = buildCreatorResp.getParam();
        Path licensePath = Paths.get(param.getLicensePath());
        Path customerDirPath = licensePath.getParent();
        Path baseDirPath = customerDirPath == null ? null : customerDirPath.getParent();
        boolean completed = false;
        try {
            try (ZipFile clientZipFile = buildCreatorResp.getClientZipFile()) {
                verifyCustomerDirectory(customerDirPath, baseDirPath);
                LicenseParam licenseParam = initLicenseParam(param);
                LicenseManager licenseManager = new ServerLicenseManager(licenseParam);
                LicenseContent licenseContent = initLicenseContent(param);
                licenseManager.store(licenseContent, new File(param.getLicensePath()));
                verifyCustomerDirectory(customerDirPath, baseDirPath);
                restrictFilePermissions(licensePath);
                LOGGER.info("{} 证书生成成功 路径: {}", param.getSubject(), param.getLicensePath());
                clientZipFile.addFile(param.getLicensePath());
            }
            completed = true;
        } catch (Exception e) {
            throw new LicenseException("生成证书失败: " + param.getSubject(), e);
        } finally {
            if (!completed) {
                deleteQuietly(customerDirPath, null);
            }
        }
    }

    /**
     * 构建 License 创建者对象及客户端配置压缩包
     *
     * @param paramVO 创建参数封装对象，包含客户名、密码、描述、扩展信息等
     * @return {@link BuildCreatorResp} 包含 LicenseCreatorParam 和生成的客户端 Zip 文件
     * @throws IOException 命令执行或文件操作过程中出现异常
     */
    private BuildCreatorResp buildCreator(LicenseCreatorParamVO paramVO) throws IOException {
        String customerName = validateCreateParam(paramVO);
        LicenseCreatorParam param = new LicenseCreatorParam();
        int validity = getValidity(param.getIssuedTime(), paramVO.getExpireTime());
        if (validity <= 0) {
            throw new LicenseException("证书过期时间必须晚于当前时间");
        }
        Path baseDir = resolveBaseDir(paramVO);
        createBaseDirectory(baseDir);
        Path customerDirPath = baseDir.resolve(customerName + IdUtil.fastSimpleUUID()).normalize();
        if (!customerDirPath.startsWith(baseDir) || customerDirPath.equals(baseDir)) {
            throw new LicenseException("客户名称不能包含路径分隔符或上级目录引用");
        }
        boolean customerDirCreated = false;
        try {
            createPrivateDirectory(customerDirPath);
            customerDirCreated = true;
            verifyCustomerDirectory(customerDirPath, baseDir);
            String privateAlias = customerName + "-private-alias";
            String publicAlias = customerName + "-public-alias";
            String privateKeystore = customerDirPath.resolve("privateKeys.keystore").toString();
            param.setSubject(customerName);
            param.setPrivateAlias(privateAlias);
            param.setKeyPass(paramVO.getKeyPass());
            param.setStorePass(paramVO.getStorePass());
            param.setLicensePath(customerDirPath.resolve("license.lic").toString());
            param.setPrivateKeysStorePath(privateKeystore);
            param.setExpiryTime(paramVO.getExpireTime());
            param.setDescription(paramVO.getDescription());
            param.setLicenseExtraModel(paramVO.getLicenseExtraModel());

            generateKeystores(customerDirPath, baseDir, param, publicAlias, validity);
            ZipFile clientZipFile = generateClientConfig(param, customerDirPath, baseDir,
                publicAlias);
            return new BuildCreatorResp(param, clientZipFile);
        } catch (IOException | RuntimeException e) {
            if (customerDirCreated) {
                deleteQuietly(customerDirPath, e);
            }
            throw e;
        }
    }

    private String validateCreateParam(LicenseCreatorParamVO paramVO) {
        if (paramVO == null) {
            throw new LicenseException("证书生成参数不能为空");
        }
        String customerName = StrUtil.trim(paramVO.getCustomerName());
        if (StrUtil.isBlank(customerName)) {
            throw new LicenseException("客户名称不能为空");
        }
        if (StrUtil.isBlank(paramVO.getStorePass())) {
            throw new LicenseException("密钥库密码不能为空");
        }
        if (StrUtil.isBlank(paramVO.getKeyPass())) {
            throw new LicenseException("私钥密码不能为空");
        }
        Date expireTime = paramVO.getExpireTime();
        if (expireTime == null) {
            throw new LicenseException("证书过期时间不能为空");
        }
        if (!expireTime.after(new Date())) {
            throw new LicenseException("证书过期时间必须晚于当前时间");
        }
        validateCustomerName(customerName);
        return customerName;
    }

    private void validateCustomerName(String customerName) {
        for (int i = 0; i < customerName.length(); i++) {
            if (isDisallowedCustomerNameChar(customerName.charAt(i))) {
                throw new LicenseException("客户名称不能包含控制字符");
            }
        }
        if (".".equals(customerName) || "..".equals(customerName) || customerName.contains("..")
            || customerName.indexOf('/') >= 0 || customerName.indexOf('\\') >= 0) {
            throw new LicenseException("客户名称不能包含路径分隔符或上级目录引用");
        }
        if (customerName.charAt(0) == '-') {
            throw new LicenseException("客户名称不能以连字符开头");
        }
        for (int i = 0; i < customerName.length(); i++) {
            if (INVALID_CUSTOMER_NAME_CHARS.indexOf(customerName.charAt(i)) >= 0) {
                throw new LicenseException("客户名称不能包含非法路径字符");
            }
        }
        if (customerName.endsWith(".")) {
            throw new LicenseException("客户名称不能以点结尾");
        }
    }

    private static boolean isDisallowedCustomerNameChar(char ch) {
        return Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029'
            || (ch >= '\u202A' && ch <= '\u202E') || (ch >= '\u2066' && ch <= '\u2069');
    }

    private Path resolveBaseDir(LicenseCreatorParamVO paramVO) {
        String savePath = relativePath(paramVO);
        for (int i = 0; i < savePath.length(); i++) {
            char ch = savePath.charAt(i);
            if (Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029') {
                throw new LicenseException("证书保存路径不合法");
            }
        }
        Path baseDir;
        try {
            baseDir = Paths.get(savePath).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new LicenseException("证书保存路径不合法", e);
        }
        verifyBaseDirectory(baseDir);
        return baseDir;
    }

    private void verifyBaseDirectory(Path baseDir) {
        if (baseDir == null) {
            throw new LicenseException("证书保存路径不合法");
        }
        if (Files.isSymbolicLink(baseDir)) {
            throw new LicenseException("证书保存路径不能为符号链接");
        }
        if (Files.exists(baseDir, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(baseDir, LinkOption.NOFOLLOW_LINKS)) {
                throw new LicenseException("证书保存路径必须为目录");
            }
            verifyOwnedAndNotWritableByOthers(baseDir);
        }
        verifyParentDirectories(baseDir.getParent());
    }

    private void verifyOwnedAndNotWritableByOthers(Path directory) {
        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException e) {
            // 非 POSIX 文件系统（如 Windows）不校验目录所有者与权限
            LOGGER.debug("当前文件系统不支持 POSIX 权限，跳过所有者与权限校验: {}", directory, e);
            return;
        } catch (IOException e) {
            // I/O 读取失败按失败关闭拒绝
            LOGGER.debug("读取目录 POSIX 权限失败: {}", directory, e);
            throw new LicenseException("无法校验证书保存路径权限", e);
        }
        verifyDirectoryOwner(directory);
        if (isWritableByOthers(permissions)) {
            throw new LicenseException("证书保存路径不能为其他用户可写目录");
        }
    }

    private void verifyDirectoryOwner(Path directory) {
        String currentUser = System.getProperty("user.name");
        if (StrUtil.isBlank(currentUser)) {
            throw new LicenseException("无法校验证书保存路径所有者");
        }
        UserPrincipal owner;
        try {
            owner = Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException e) {
            LOGGER.debug("当前平台不支持读取目录所有者，跳过所有者校验: {}", directory, e);
            return;
        } catch (IOException e) {
            LOGGER.debug("读取目录所有者失败: {}", directory, e);
            throw new LicenseException("无法校验证书保存路径所有者", e);
        }
        if (!currentUser.equals(owner.getName())) {
            throw new LicenseException("证书保存路径必须为当前运行账户所有");
        }
    }

    private void verifyParentDirectories(Path parent) {
        Path current = parent;
        while (current != null) {
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(current, BasicFileAttributes.class);
            } catch (NoSuchFileException e) {
                LOGGER.debug("上级目录不存在，继续向上校验: {}", current, e);
                current = current.getParent();
                continue;
            } catch (IOException e) {
                LOGGER.debug("读取上级目录属性失败: {}", current, e);
                throw new LicenseException("无法校验证书保存路径上级目录权限", e);
            }
            if (attributes.isDirectory()) {
                verifyParentDirectoryPermissions(current);
            }
            current = current.getParent();
        }
    }

    private void verifyParentDirectoryPermissions(Path directory) {
        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(directory);
        } catch (UnsupportedOperationException e) {
            LOGGER.debug("当前文件系统不支持 POSIX 权限，跳过上级目录权限校验: {}", directory, e);
            return;
        } catch (IOException e) {
            LOGGER.debug("读取上级目录 POSIX 权限失败: {}", directory, e);
            throw new LicenseException("无法校验证书保存路径上级目录权限", e);
        }
        if (isWritableByOthers(permissions) && !isStickyDirectory(directory)) {
            throw new LicenseException("证书保存路径上级目录不能为其他用户可写目录");
        }
    }

    private static boolean isWritableByOthers(Set<PosixFilePermission> permissions) {
        return permissions.contains(PosixFilePermission.GROUP_WRITE)
            || permissions.contains(PosixFilePermission.OTHERS_WRITE);
    }

    private static boolean isStickyDirectory(Path directory) {
        try {
            Object mode = Files.getAttribute(directory, "unix:mode");
            return mode instanceof Integer value && (value & STICKY_MODE_BIT) != 0;
        } catch (IOException | UnsupportedOperationException e) {
            LOGGER.debug("无法读取目录粘滞位，按非粘滞目录处理: {}", directory, e);
            return false;
        }
    }

    private void createBaseDirectory(Path baseDir) throws IOException {
        if (Files.isDirectory(baseDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.createDirectories(baseDir, privateDirAttribute());
        } catch (UnsupportedOperationException e) {
            Files.createDirectories(baseDir);
        }
        verifyBaseDirectory(baseDir);
    }

    private void createPrivateDirectory(Path directory) throws IOException {
        try {
            Files.createDirectory(directory, privateDirAttribute());
        } catch (UnsupportedOperationException e) {
            try {
                Files.createDirectory(directory);
            } catch (FileAlreadyExistsException existsException) {
                throw new IOException("证书输出目录已存在: " + directory, existsException);
            }
        } catch (FileAlreadyExistsException e) {
            throw new IOException("证书输出目录已存在: " + directory, e);
        }
    }

    private FileAttribute<Set<PosixFilePermission>> privateDirAttribute() {
        return PosixFilePermissions.asFileAttribute(PRIVATE_DIR_PERMISSIONS);
    }

    private void restrictFilePermissions(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PRIVATE_FILE_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // 非 POSIX 文件系统沿用平台默认权限
        }
    }

    private void verifyCustomerDirectory(Path customerDirPath, Path baseDirPath)
        throws IOException {
        verifyBaseDirectory(baseDirPath);
        if (customerDirPath == null || Files.isSymbolicLink(customerDirPath)
            || !Files.isDirectory(customerDirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new LicenseException("证书输出目录异常");
        }
        Path realBasePath = baseDirPath.toRealPath();
        Path realCustomerPath = customerDirPath.toRealPath();
        if (!realCustomerPath.startsWith(realBasePath) || realCustomerPath
            .equals(realBasePath)) {
            throw new LicenseException("证书输出目录越界");
        }
    }

    private void deleteQuietly(Path dir, Throwable primary) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<IOException> failures = new ArrayList<>();
        try {
            // 不跟随符号链接：链接本身按文件删除，不会进入链接目标
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    deleteEntry(file, failures);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    failures.add(exc);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException exc) {
                    if (exc != null) {
                        failures.add(exc);
                    }
                    deleteEntry(directory, failures);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof IOException ioException) {
                failures.add(ioException);
            } else if (primary != null) {
                primary.addSuppressed(ex);
            } else {
                LOGGER.warn("清理失败的证书目录异常: {}", dir, ex);
            }
        }
        if (!failures.isEmpty()) {
            if (primary != null) {
                failures.forEach(primary::addSuppressed);
            } else {
                failures.forEach(ex -> LOGGER.warn("清理失败的证书目录异常: {}", dir, ex));
            }
        }
    }

    private void deleteEntry(Path entry, List<IOException> failures) {
        try {
            Files.deleteIfExists(entry);
        } catch (IOException e) {
            failures.add(e);
        }
    }

    private void generateKeystores(Path customerDirPath,
        Path baseDirPath,
        LicenseCreatorParam param,
        String publicAlias,
        int validity) throws IOException {
        String keytool = resolveKeytoolExecutable();
        String privateAlias = param.getPrivateAlias();
        String privateKeystore = param.getPrivateKeysStorePath();
        // 密码经环境变量传给 keytool（-storepass:env/-keypass:env），不进入进程命令行
        Map<String, String> keytoolEnv = Map.of(KEYTOOL_STOREPASS_ENV, param.getStorePass(),
            KEYTOOL_KEYPASS_ENV, param.getKeyPass());

        List<String> genKeyCmd = new ArrayList<>();
        genKeyCmd.add(keytool);
        genKeyCmd.add("-genkeypair");
        if (checkJavaVersion()) {
            genKeyCmd.add("-keyalg");
            genKeyCmd.add("DSA");
        }
        genKeyCmd.addAll(List.of("-keysize", "1024", "-validity", String.valueOf(validity),
            KEYTOOL_OPTION_ALIAS, privateAlias, KEYTOOL_OPTION_KEYSTORE, privateKeystore,
            KEYTOOL_OPTION_STOREPASS_ENV, KEYTOOL_STOREPASS_ENV, KEYTOOL_OPTION_KEYPASS_ENV,
            KEYTOOL_KEYPASS_ENV, "-dname", DEFAULT_DNAME));
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        ExecCmdUtil.execCommand(genKeyCmd, keytoolEnv);
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        restrictFilePermissions(Path.of(privateKeystore));

        Path certPath = customerDirPath.resolve("certfile.cer");
        List<String> exportCertCmd = List.of(keytool, "-exportcert", KEYTOOL_OPTION_ALIAS,
            privateAlias, KEYTOOL_OPTION_KEYSTORE, privateKeystore, KEYTOOL_OPTION_STOREPASS_ENV,
            KEYTOOL_STOREPASS_ENV, "-file", certPath.toString());
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        ExecCmdUtil.execCommand(exportCertCmd, keytoolEnv);
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        restrictFilePermissions(certPath);

        String publicKeystore = customerDirPath.resolve("publicCerts.keystore").toString();
        List<String> importCertCmd = List.of(keytool, "-noprompt", "-import", KEYTOOL_OPTION_ALIAS,
            publicAlias, "-file", certPath.toString(), KEYTOOL_OPTION_KEYSTORE, publicKeystore,
            KEYTOOL_OPTION_STOREPASS_ENV, KEYTOOL_STOREPASS_ENV);
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        ExecCmdUtil.execCommand(importCertCmd, keytoolEnv);
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        restrictFilePermissions(Path.of(publicKeystore));
        Files.deleteIfExists(certPath);
    }

    private String resolveKeytoolExecutable() throws IOException {
        String javaHome = System.getProperty("java.home");
        if (StrUtil.isBlank(javaHome)) {
            throw new IOException("未找到可执行的 keytool: java.home 未设置");
        }
        try {
            Path keytoolPath =
                Paths.get(javaHome, "bin", isWindows() ? "keytool.exe" : "keytool");
            if (Files.isRegularFile(keytoolPath) && Files.isExecutable(keytoolPath)) {
                return keytoolPath.toAbsolutePath().toString();
            }
        } catch (InvalidPathException e) {
            throw new IOException("未找到可执行的 keytool", e);
        }
        throw new IOException("未找到可执行的 keytool，请确认当前 JDK 提供 java.home/bin/keytool");
    }

    /**
     * 校验JDK版本
     *
     * @return boolean true 表示 JDK >= 17，false 表示低于 17
     */
    private boolean checkJavaVersion() {
        return Runtime.version().feature() >= 17;
    }

    private ZipFile generateClientConfig(LicenseCreatorParam param,
        Path customerDirPath,
        Path baseDirPath,
        String publicAlias) throws IOException {
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        Path config = customerDirPath.resolve("clientConfig.json");
        ConfigParam configParam = new ConfigParam();
        configParam.setPublicAlias(publicAlias);
        configParam.setStorePass(param.getStorePass());
        configParam.setSubject(param.getSubject());
        JsonMapper mapper = new JsonMapper();
        String json = mapper.writeValueAsString(configParam);
        try {
            createPrivateFile(config);
            Files.writeString(config, json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new LicenseException("密钥文件生成失败", e);
        }
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        restrictFilePermissions(config);
        List<File> files = new ArrayList<>();
        files.add(config.toFile());
        files.add(customerDirPath.resolve("publicCerts.keystore").toFile());
        Path zipPath = customerDirPath.resolve("clientLicense.zip");
        verifyCustomerDirectory(customerDirPath, baseDirPath);
        // ZipFile 持有文件句柄：成功返回后交由调用方 try-with-resources 关闭；
        // 若 addFiles 抛异常则立即关闭并保留主异常，避免句柄泄漏与异常被吞
        ZipFile clientLicense = new ZipFile(zipPath.toFile());
        try {
            clientLicense.addFiles(files);
            verifyCustomerDirectory(customerDirPath, baseDirPath);
            restrictFilePermissions(zipPath);
            return clientLicense;
        } catch (IOException | RuntimeException e) {
            try {
                clientLicense.close();
            } catch (IOException closeEx) {
                e.addSuppressed(closeEx);
            }
            throw e;
        }
    }

    private void createPrivateFile(Path file) throws IOException {
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PRIVATE_FILE_PERMISSIONS));
        } catch (UnsupportedOperationException e) {
            Files.createFile(file);
        }
    }

    /**
     * 将有效时间转换成天
     *
     * @param issuedTime 签发时间
     * @param expireTime 过期时间
     * @return int
     */
    private int getValidity(Date issuedTime, Date expireTime) {
        long issued = issuedTime.getTime();
        long expire = expireTime.getTime();
        long differ = expire - issued;
        if (differ <= 0) {
            return 0;
        }
        long remaining = differ % DAY_MILLIS;
        long validity = differ / DAY_MILLIS;
        if (remaining > 0) {
            validity++;
        }
        return (int) Math.min(validity, Integer.MAX_VALUE);
    }

    /**
     * 是否是 Windows
     *
     * @return boolean
     */
    private boolean isWindows() {
        return FileUtil.isWindows();
    }

    /**
     * 证书生成路径
     *
     * @param paramVO param vo
     * @return {@link String }
     */
    private String relativePath(LicenseCreatorParamVO paramVO) {
        String savePath = paramVO.getLicenseSavePath();
        if (StrUtil.isNotBlank(savePath)) {
            return savePath.trim();
        }
        if (isWindows()) {
            return "C:/license/";
        }
        return "/data/license/";
    }

    /**
     * 设置证书生成参数
     *
     * @param param 证书创建参数
     * @return 证书生成参数
     */
    private LicenseParam initLicenseParam(LicenseCreatorParam param) {
        Preferences preferences = Preferences.userNodeForPackage(LicenseCreateService.class);
        // 设置密钥
        CipherParam cipherParam = new DefaultCipherParam(param.getStorePass());
        KeyStoreParam privateStoreParam = new CustomKeyStoreParam(LicenseCreateService.class,
            param.getPrivateKeysStorePath(), param.getPrivateAlias(), param.getStorePass(), param
                .getKeyPass());
        return new DefaultLicenseParam(param.getSubject(), preferences, privateStoreParam,
            cipherParam);
    }

    /**
     * 设置证书生成内容
     *
     * @param param 参数
     * @return {@link LicenseContent }
     */
    private LicenseContent initLicenseContent(LicenseCreatorParam param) {
        LicenseContent licenseContent = new LicenseContent();
        licenseContent.setHolder(DEFAULT_HOLDER_ISSUER);
        licenseContent.setIssuer(DEFAULT_HOLDER_ISSUER);
        licenseContent.setSubject(param.getSubject());
        licenseContent.setIssued(param.getIssuedTime());
        licenseContent.setNotBefore(param.getIssuedTime());
        licenseContent.setNotAfter(param.getExpiryTime());
        licenseContent.setConsumerType(param.getConsumerType());
        licenseContent.setConsumerAmount(param.getConsumerAmount());
        licenseContent.setInfo(param.getDescription());

        if (param.getLicenseExtraModel() != null) {
            licenseContent.setExtra(param.getLicenseExtraModel());
        }

        return licenseContent;
    }
}
