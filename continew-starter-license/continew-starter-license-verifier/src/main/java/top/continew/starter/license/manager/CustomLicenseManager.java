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

package top.continew.starter.license.manager;

import de.schlichtherle.license.CipherParam;
import de.schlichtherle.license.DefaultCipherParam;
import de.schlichtherle.license.DefaultLicenseParam;
import de.schlichtherle.license.KeyStoreParam;
import de.schlichtherle.license.LicenseContent;
import de.schlichtherle.license.LicenseContentException;
import de.schlichtherle.license.LicenseManager;
import de.schlichtherle.license.LicenseNotary;
import de.schlichtherle.license.LicenseParam;
import de.schlichtherle.license.NoLicenseInstalledException;
import de.schlichtherle.xml.GenericCertificate;
import net.lingala.zip4j.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import top.continew.starter.license.autoconfigure.LicenseVerifyProperties;
import top.continew.starter.license.bean.LicenseInstallerBean;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.ConfigParam;
import top.continew.starter.license.model.CustomKeyStoreParam;
import top.continew.starter.license.model.LicenseExtraModel;
import top.continew.starter.license.util.ServerInfoUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.prefs.Preferences;

/**
 * 客户端证书管理类(证书验证)
 *
 * @author loach
 * @since 2.12.0
 */
public class CustomLicenseManager extends LicenseManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(CustomLicenseManager.class);

    private static final String CLIENT_LICENSE_DIR = "clientLicense";

    private static volatile CustomLicenseManager instance;

    private LicenseExtraModel extraModel;

    private final LicenseVerifyProperties properties;

    /**
     * 使用证书校验配置创建客户端证书管理类
     *
     * @param properties               证书校验配置
     * @throws IllegalArgumentException 证书校验配置为空时抛出
     * @throws LicenseException         客户端证书配置缺失或无效、解压失败时抛出
     */
    CustomLicenseManager(LicenseVerifyProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("证书校验配置不能为空");
        }
        this.properties = properties;
        // 初始化服务信息
        initServerExtraModel();
        // 解压证书和配置文件等
        extractZip();
        // 获取配置文件
        ConfigParam configParam = getConfigParam();
        if (isBlank(configParam.getSubject()) || isBlank(configParam.getPublicAlias())
            || isBlank(configParam
                .getStorePass())) {
            throw new LicenseException("客户端证书配置缺失或无效");
        }
        // 安装证书
        Preferences preferences = Preferences.userNodeForPackage(LicenseInstallerBean.class);
        CipherParam cipherParam = new DefaultCipherParam(configParam.getStorePass());
        String publicKeyStorePath = Paths.get(properties.getStorePath(), CLIENT_LICENSE_DIR,
            "publicCerts.keystore").toString();
        KeyStoreParam publicKeyStoreParam = new CustomKeyStoreParam(LicenseInstallerBean.class,
            publicKeyStorePath, configParam.getPublicAlias(), configParam.getStorePass(), null);
        LicenseParam licenseParam = new DefaultLicenseParam(configParam.getSubject(), preferences,
            publicKeyStoreParam, cipherParam);

        super.setLicenseParam(licenseParam);
    }

    /**
     * 使用证书参数与扩展数据创建客户端证书管理类
     *
     * @param licenseParam 证书参数
     * @param extraModel   扩展数据
     */
    CustomLicenseManager(LicenseParam licenseParam, LicenseExtraModel extraModel) {
        super(licenseParam);
        this.properties = null;
        this.extraModel = extraModel;
    }

    public static CustomLicenseManager getInstance(LicenseVerifyProperties properties) {
        if (instance == null) {
            synchronized (CustomLicenseManager.class) {
                if (instance == null) {
                    instance = new CustomLicenseManager(properties);
                }
            }
        }
        return instance;
    }

    /**
     * 判断字符串是否为空白
     *
     * @param value 待判断的字符串
     * @return 为 null 或仅含空白字符时返回 true
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    void setCachedCertificate(GenericCertificate certificate) {
        super.setCertificate(certificate);
    }

    /**
     * 初始化服务信息扩展数据
     */
    private void initServerExtraModel() {
        this.extraModel = ServerInfoUtils.getServerInfos();
    }

    /**
     * 解压压缩包
     */
    private void extractZip() {
        Path zipPath = Paths.get(properties.getStorePath(), "clientLicense.zip");
        Path outputDir = Paths.get(properties.getStorePath(), CLIENT_LICENSE_DIR);

        try (ZipFile zipFile = new ZipFile(zipPath.toFile())) {
            if (!Files.exists(outputDir)) {
                Files.createDirectories(outputDir);
            }
            zipFile.extractAll(outputDir.toAbsolutePath().toString());
        } catch (IOException e) {
            LOGGER.error("解压 clientLicense.zip 出错: {}", e.getMessage(), e);
            throw new LicenseException("解压失败", e);
        }
    }

    /**
     * 获取压缩文件中配置的基础参数
     *
     * @return {@link ConfigParam }
     */
    private ConfigParam getConfigParam() {
        Path configPath =
            Paths.get(properties.getStorePath(), CLIENT_LICENSE_DIR, "clientConfig.json");
        if (!Files.exists(configPath)) {
            LOGGER.warn("配置文件不存在: {}", configPath);
            throw new LicenseException("客户端证书配置文件不存在: " + configPath);
        }
        try (InputStream inputStream = Files.newInputStream(configPath)) {
            JsonMapper mapper = new JsonMapper();
            ConfigParam configParam = mapper.readValue(inputStream, ConfigParam.class);
            if (configParam == null) {
                throw new LicenseException("客户端证书配置文件无效");
            }
            return configParam;
        } catch (IOException | JacksonException e) {
            LOGGER.error("读取客户端证书配置文件失败: {}", e.getMessage());
            throw new LicenseException("读取客户端证书配置文件失败", e);
        }
    }

    /**
     * 重写验证证书方法，添加自定义参数验证
     *
     * @param content 内容
     * @throws LicenseContentException 许可证内容例外
     */
    @Override
    protected synchronized void validate(LicenseContent content) throws LicenseContentException {
        // 系统验证基本参数：生效时间、失效时间、公钥别名、公钥密码
        super.validate(content);
        // 验证自定义参数
        Object extra = content.getExtra();
        if (extraModel == null || !(extra instanceof LicenseExtraModel contentExtraModel)) {
            throw new LicenseException("证书无效");
        }
        if (!Objects.equals(contentExtraModel.getCpuSerial(), extraModel.getCpuSerial())) {
            throw new LicenseException("CPU序列号不匹配");
        }
        if (!Objects.equals(contentExtraModel.getMainBoardSerial(),
            extraModel.getMainBoardSerial())) {
            throw new LicenseException("主板序列号不匹配");
        }
        if (!Objects.equals(contentExtraModel.getIpAddress(), extraModel.getIpAddress())) {
            throw new LicenseException("IP地址不匹配");
        }
        if (!Objects.equals(contentExtraModel.getMacAddress(), extraModel.getMacAddress())) {
            throw new LicenseException("MAC地址不匹配");
        }
    }

    /**
     * 重写证书安装方法，主要是更改调用本类的验证方法
     *
     * @param key    钥匙
     * @param notary 公证人
     * @return {@link LicenseContent }
     * @throws Exception 例外
     */
    @Override
    protected synchronized LicenseContent install(final byte[] key, LicenseNotary notary)
        throws Exception {

        final GenericCertificate certificate = getPrivacyGuard().key2cert(key);
        notary.verify(certificate);
        final LicenseContent content = (LicenseContent) certificate.getContent();
        this.validate(content);
        setLicenseKey(key);
        setCertificate(certificate);

        return content;
    }

    /**
     * 重写验证证书合法的方法，主要是更改调用本类的验证方法
     *
     * @param notary 公证人
     * @return {@link LicenseContent }
     * @throws Exception 例外
     */
    @Override
    protected synchronized LicenseContent verify(LicenseNotary notary) throws Exception {
        GenericCertificate certificate = getCertificate();
        if (certificate != null) {
            try {
                notary.verify(certificate);
                LicenseContent content = (LicenseContent) certificate.getContent();
                this.validate(content);
                return content;
            } catch (Exception e) {
                setCertificate(null);
                throw e;
            }
        }
        byte[] licenseKey = getLicenseKey();
        if (licenseKey == null) {
            String subject = getLicenseParam().getSubject();
            throw new NoLicenseInstalledException(subject);
        }
        // 使用私钥解密生成证书
        certificate = getPrivacyGuard().key2cert(licenseKey);
        // 验证证书签名
        notary.verify(certificate);
        // 提取内容并进行业务校验
        LicenseContent content = (LicenseContent) certificate.getContent();
        this.validate(content);
        // 缓存证书
        setCertificate(certificate);
        return content;
    }
}
