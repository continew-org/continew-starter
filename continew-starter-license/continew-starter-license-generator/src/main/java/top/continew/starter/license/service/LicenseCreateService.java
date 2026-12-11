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
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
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

    private static final String KEYTOOL_STOREPASS_ENV = "CONTINEW_LICENSE_STOREPASS";

    private static final String KEYTOOL_KEYPASS_ENV = "CONTINEW_LICENSE_KEYPASS";

    private static final X500Principal DEFAULT_HOLDER_ISSUER = new X500Principal(DEFAULT_DNAME);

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
        BuildCreatorResp buildCreatorResp = buildCreator(paramVO);
        LicenseCreatorParam param = buildCreatorResp.getParam();
        Path customerDirPath = Paths.get(param.getLicensePath()).getParent();
        boolean completed = false;
        try {
            // ZipFile 持有文件句柄，生成完成后随 try-with-resources 关闭
            try (ZipFile clientZipFile = buildCreatorResp.getClientZipFile()) {
                LicenseParam licenseParam = initLicenseParam(param);
                LicenseManager licenseManager = new ServerLicenseManager(licenseParam);
                LicenseContent licenseContent = initLicenseContent(param);
                licenseManager.store(licenseContent, new File(param.getLicensePath()));
                LOGGER.info("{} 证书生成成功 路径: {}", param.getSubject(), param.getLicensePath());
                clientZipFile.addFile(param.getLicensePath());
            }
            completed = true;
        } catch (Exception e) {
            throw new LicenseException("生成证书失败:" + param.getSubject(), e);
        } finally {
            if (!completed) {
                deleteQuietly(customerDirPath, null);
            }
        }
    }

    /**
     * 构建 License 创建者对象及客户端配置压缩包。
     *
     * @param paramVO 创建参数封装对象，包含客户名、密码、描述、扩展信息等。
     * @return {@link BuildCreatorResp} 包含 LicenseCreatorParam 和 生成的客户端 Zip 文件（clientZipFile）
     * @throws IOException 命令执行或文件操作过程中出现异常
     */
    private BuildCreatorResp buildCreator(LicenseCreatorParamVO paramVO) throws IOException {
        validateCreateParam(paramVO);
        String customerName = paramVO.getCustomerName().trim();
        LicenseCreatorParam param = new LicenseCreatorParam();
        int validity = getValidity(param.getIssuedTime(), paramVO.getExpireTime());
        if (validity <= 0) {
            throw new LicenseException("证书过期时间必须晚于当前时间");
        }

        Path baseDir = Paths.get(relativePath(paramVO)).toAbsolutePath().normalize();
        Path customerDirPath = baseDir.resolve(customerName + IdUtil.fastSimpleUUID()).normalize();
        if (!customerDirPath.startsWith(baseDir) || customerDirPath.equals(baseDir)) {
            throw new LicenseException("非法的客户名称: " + customerName);
        }
        Files.createDirectories(customerDirPath);
        try {
            String privateAlias = customerName + "-private-alias";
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

            String publicAlias = customerName + "-public-alias";
            generateKeystores(customerDirPath, param, publicAlias, validity);

            ZipFile clientZipFile = generateClientConfig(param, customerDirPath, publicAlias);
            return new BuildCreatorResp(param, clientZipFile);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(customerDirPath, e);
            throw e;
        }
    }

    private void deleteQuietly(Path dir, Throwable primary) {
        if (dir == null) {
            return;
        }
        try {
            FileUtil.del(dir);
        } catch (RuntimeException ex) {
            if (primary != null) {
                primary.addSuppressed(ex);
            } else {
                LOGGER.warn("清理失败的证书目录异常: {}", dir, ex);
            }
        }
    }

    private void generateKeystores(Path customerDirPath,
        LicenseCreatorParam param,
        String publicAlias,
        int validity) throws IOException {
        String keytool = resolveKeytoolExecutable();
        String privateAlias = param.getPrivateAlias();
        String privateKeystore = param.getPrivateKeysStorePath();
        // 密码经环境变量传给 keytool（-storepass:env/-keypass:env），避免暴露于进程命令行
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
            "-alias", privateAlias, "-keystore", privateKeystore, "-storepass:env",
            KEYTOOL_STOREPASS_ENV, "-keypass:env", KEYTOOL_KEYPASS_ENV, "-dname", DEFAULT_DNAME));
        ExecCmdUtil.execCommand(genKeyCmd, keytoolEnv);

        String certFilePath = customerDirPath.resolve("certfile.cer").toString();
        List<String> exportCertCmd = List.of(keytool, "-exportcert", "-alias", privateAlias,
            "-keystore", privateKeystore, "-storepass:env", KEYTOOL_STOREPASS_ENV, "-file",
            certFilePath);
        ExecCmdUtil.execCommand(exportCertCmd, keytoolEnv);

        String publicKeystore = customerDirPath.resolve("publicCerts.keystore").toString();
        List<String> importCertCmd = List.of(keytool, "-noprompt", "-import", "-alias", publicAlias,
            "-file", certFilePath, "-keystore", publicKeystore, "-storepass:env",
            KEYTOOL_STOREPASS_ENV);
        ExecCmdUtil.execCommand(importCertCmd, keytoolEnv);
    }

    private void validateCreateParam(LicenseCreatorParamVO paramVO) {
        if (paramVO == null) {
            throw new LicenseException("证书生成参数不能为空");
        }
        if (StrUtil.isBlank(paramVO.getCustomerName())) {
            throw new LicenseException("客户名称不能为空");
        }
        if (StrUtil.isBlank(paramVO.getStorePass())) {
            throw new LicenseException("密钥库密码不能为空");
        }
        if (StrUtil.isBlank(paramVO.getKeyPass())) {
            throw new LicenseException("私钥密码不能为空");
        }
        if (paramVO.getExpireTime() == null) {
            throw new LicenseException("证书过期时间不能为空");
        }
        String customerName = paramVO.getCustomerName().trim();
        if (customerName.contains("/") || customerName.contains("\\") || customerName.contains(
            "..")) {
            throw new LicenseException("客户名称不能包含路径分隔符或上级目录引用");
        }
        for (int i = 0; i < customerName.length(); i++) {
            char ch = customerName.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                throw new LicenseException("客户名称不能包含控制字符");
            }
        }
    }

    private String resolveKeytoolExecutable() {
        String javaHome = System.getProperty("java.home");
        if (StrUtil.isNotBlank(javaHome)) {
            Path keytoolPath = Paths.get(javaHome, "bin", isWindows() ? "keytool.exe" : "keytool");
            if (Files.isExecutable(keytoolPath)) {
                return keytoolPath.toAbsolutePath().toString();
            }
        }
        return "keytool";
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
        String publicAlias) throws IOException {
        File config = customerDirPath.resolve("clientConfig.json").toFile();
        ConfigParam configParam = new ConfigParam();
        configParam.setPublicAlias(publicAlias);
        configParam.setStorePass(param.getStorePass());
        configParam.setSubject(param.getSubject());
        JsonMapper mapper = new JsonMapper();
        String json = mapper.writeValueAsString(configParam);
        try (FileOutputStream out = new FileOutputStream(config)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            throw new LicenseException("密钥文件生成失败", e);
        }
        List<File> files = new ArrayList<>();
        files.add(config);
        files.add(customerDirPath.resolve("publicCerts.keystore").toFile());
        // ZipFile 持有文件句柄：成功返回后交由调用方 try-with-resources 关闭；
        // 若 addFiles 抛异常则立即关闭并保留主异常，避免句柄泄漏与异常被吞
        ZipFile clientLicense = new ZipFile(customerDirPath.resolve("clientLicense.zip").toFile());
        try {
            clientLicense.addFiles(files);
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
        long dayMillis = 24L * 3600L * 1000L;
        long remaining = differ % dayMillis;
        long validity = differ / dayMillis;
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
        if (StrUtil.isNotBlank(paramVO.getLicenseSavePath())) {
            return paramVO.getLicenseSavePath().trim();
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
        //设置密钥
        CipherParam cipherParam = new DefaultCipherParam(param.getStorePass());
        KeyStoreParam privateStoreParam = new CustomKeyStoreParam(LicenseCreateService.class, param
            .getPrivateKeysStorePath(), param.getPrivateAlias(), param.getStorePass(),
            param.getKeyPass());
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
