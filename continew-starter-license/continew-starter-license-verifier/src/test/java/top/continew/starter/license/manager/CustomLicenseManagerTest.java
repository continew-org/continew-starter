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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.schlichtherle.license.CipherParam;
import de.schlichtherle.license.DefaultCipherParam;
import de.schlichtherle.license.DefaultLicenseParam;
import de.schlichtherle.license.KeyStoreParam;
import de.schlichtherle.license.LicenseContent;
import de.schlichtherle.license.LicenseContentException;
import de.schlichtherle.license.LicenseNotary;
import de.schlichtherle.license.LicenseParam;
import de.schlichtherle.license.NoLicenseInstalledException;
import de.schlichtherle.xml.GenericCertificate;
import net.lingala.zip4j.ZipFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import top.continew.starter.license.autoconfigure.LicenseVerifyProperties;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseExtraModel;
import top.continew.starter.license.util.ServerInfoUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.security.auth.x500.X500Principal;

/**
 * {@link CustomLicenseManager} 证书校验单元测试：缓存命中重校验、签名/有效期/硬件绑定拒绝与缓存清理。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class CustomLicenseManagerTest {

    private static final String SUBJECT = "acme";

    @Test
    @DisplayName("缓存证书在有效期内且硬件匹配时，verify 重新校验签名与内容后通过")
    void shouldVerifyValidCachedCertificate() throws Exception {
        LicenseParam licenseParam = mockLicenseParam();
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        LicenseContent validContent = buildContent(serverInfo, new Date(System.currentTimeMillis()
            - 60_000L), new Date(System.currentTimeMillis() + 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(validContent);
        manager.setCachedCertificate(cached);
        LicenseNotary notary = mock(LicenseNotary.class);

        LicenseContent result = manager.verify(notary);

        assertThat(result).isSameAs(validContent);
        verify(notary).verify(cached);
    }

    @Test
    @DisplayName("缓存证书过期时 verify 抛出 LicenseContentException 并清空缓存")
    void shouldRejectExpiredCachedCertificateAndClearCache() throws Exception {
        LicenseParam licenseParam = mockLicenseParam();
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        LicenseContent expiredContent = buildContent(serverInfo, new Date(System
            .currentTimeMillis() - 120_000L), new Date(System.currentTimeMillis() - 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(expiredContent);
        manager.setCachedCertificate(cached);
        LicenseNotary notary = mock(LicenseNotary.class);

        assertThatThrownBy(() -> manager.verify(notary))
            .isInstanceOf(LicenseContentException.class);
        assertThatThrownBy(() -> manager.verify(notary))
            .isInstanceOf(NoLicenseInstalledException.class);
    }

    @Test
    @DisplayName("缓存证书重新验签失败时 verify 拒绝通过并清空缓存")
    void shouldRejectCachedCertificateWithInvalidSignatureAndClearCache() throws Exception {
        LicenseParam licenseParam = mockLicenseParam();
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        LicenseContent validContent = buildContent(serverInfo, new Date(System.currentTimeMillis()
            - 60_000L), new Date(System.currentTimeMillis() + 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(validContent);
        manager.setCachedCertificate(cached);
        LicenseNotary notary = mock(LicenseNotary.class);
        doThrow(new LicenseContentException("签名无效")).when(notary).verify(cached);

        assertThatThrownBy(() -> manager.verify(notary)).isInstanceOf(LicenseContentException.class)
            .hasMessage("签名无效");
        assertThatThrownBy(() -> manager.verify(notary))
            .isInstanceOf(NoLicenseInstalledException.class);
    }

    @Test
    @DisplayName("缓存证书硬件绑定不一致时 verify 拒绝通过并清空缓存")
    void shouldRejectCachedCertificateWhenHardwareMismatchedAndClearCache() throws Exception {
        LicenseParam licenseParam = mockLicenseParam();
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        LicenseContent mismatchedContent = buildContent(sampleExtra("CPU-2", "MB-1"), new Date(
            System.currentTimeMillis() - 60_000L), new Date(System.currentTimeMillis() + 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(mismatchedContent);
        manager.setCachedCertificate(cached);
        LicenseNotary notary = mock(LicenseNotary.class);

        assertThatThrownBy(() -> manager.verify(notary)).isInstanceOf(LicenseException.class)
            .hasMessage("CPU序列号不匹配");
        assertThatThrownBy(() -> manager.verify(notary))
            .isInstanceOf(NoLicenseInstalledException.class);
    }

    @Test
    @DisplayName("validate 在硬件字段为 null 或不匹配时抛出 LicenseException 而非 NPE")
    void shouldRejectHardwareMismatchOrNullInValidate() {
        LicenseParam licenseParam = mockLicenseParam();
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        Date notBefore = new Date(System.currentTimeMillis() - 60_000L);
        Date notAfter = new Date(System.currentTimeMillis() + 60_000L);

        LicenseContent nullCpu = buildContent(sampleExtra(null, "MB-1"), notBefore, notAfter);
        assertThatThrownBy(() -> manager.validate(nullCpu)).isInstanceOf(LicenseException.class)
            .hasMessage("CPU序列号不匹配");
        LicenseContent nullBoard = buildContent(sampleExtra("CPU-1", null), notBefore, notAfter);
        assertThatThrownBy(() -> manager.validate(nullBoard))
            .isInstanceOf(LicenseException.class)
            .hasMessage("主板序列号不匹配");

        LicenseExtraModel wrongIp = sampleExtra("CPU-1", "MB-1");
        wrongIp.setIpAddress(null);
        LicenseContent ipContent = buildContent(wrongIp, notBefore, notAfter);
        assertThatThrownBy(() -> manager.validate(ipContent))
            .isInstanceOf(LicenseException.class)
            .hasMessage("IP地址不匹配");

        LicenseExtraModel wrongMac = sampleExtra("CPU-1", "MB-1");
        wrongMac.setMacAddress(null);
        LicenseContent macContent = buildContent(wrongMac, notBefore, notAfter);
        assertThatThrownBy(() -> manager.validate(macContent))
            .isInstanceOf(LicenseException.class)
            .hasMessage("MAC地址不匹配");
    }

    @Test
    @DisplayName("validate 在证书缺少硬件扩展信息时抛出 LicenseException")
    void shouldRejectContentWithoutExtraModel() {
        LicenseParam licenseParam = mockLicenseParam();
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam,
            sampleExtra("CPU-1", "MB-1"));
        LicenseContent content = buildContent(sampleExtra("CPU-1", "MB-1"), new Date(System
            .currentTimeMillis() - 60_000L), new Date(System.currentTimeMillis() + 60_000L));
        content.setExtra(null);

        assertThatThrownBy(() -> manager.validate(content)).isInstanceOf(LicenseException.class)
            .hasMessage("证书无效");
    }

    @Test
    @DisplayName("客户端配置缺失或字段不完整时构造抛出明确的 LicenseException")
    void shouldRejectMissingOrInvalidClientConfig(@TempDir Path tempDir) throws Exception {
        try (MockedStatic<ServerInfoUtils> serverInfo = mockStatic(ServerInfoUtils.class)) {
            serverInfo.when(ServerInfoUtils::getServerInfos)
                .thenReturn(new LicenseExtraModel());

            Path emptyStoreDir = Files.createDirectory(tempDir.resolve("empty"));
            Path dummyFile = emptyStoreDir.resolve("readme.txt");
            Files.writeString(dummyFile, "empty", StandardCharsets.UTF_8);
            try (ZipFile zip = new ZipFile(emptyStoreDir.resolve("clientLicense.zip")
                .toFile())) {
                zip.addFile(dummyFile.toFile());
            }
            LicenseVerifyProperties emptyProperties = new LicenseVerifyProperties();
            emptyProperties.setStorePath(emptyStoreDir.toString());
            assertThatThrownBy(() -> new CustomLicenseManager(emptyProperties))
                .isInstanceOf(LicenseException.class)
                .hasMessageContaining("clientConfig.json");

            Path invalidStoreDir = Files.createDirectory(tempDir.resolve("invalid"));
            Path configFile = invalidStoreDir.resolve("clientConfig.json");
            Files.writeString(configFile, "{\"subject\":\"acme\"}", StandardCharsets.UTF_8);
            try (ZipFile zip = new ZipFile(invalidStoreDir.resolve("clientLicense.zip")
                .toFile())) {
                zip.addFile(configFile.toFile());
            }
            LicenseVerifyProperties invalidProperties = new LicenseVerifyProperties();
            invalidProperties.setStorePath(invalidStoreDir.toString());
            assertThatThrownBy(() -> new CustomLicenseManager(invalidProperties))
                .isInstanceOf(LicenseException.class)
                .hasMessage("客户端证书配置缺失或无效");
        }
    }

    @Test
    @DisplayName("配置为空或客户端配置完整时分别拒绝与完成初始化")
    void shouldRejectNullPropertiesAndAcceptCompleteClientConfig(@TempDir Path tempDir)
        throws Exception {
        assertThatThrownBy(() -> new CustomLicenseManager(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("证书校验配置不能为空");

        try (MockedStatic<ServerInfoUtils> serverInfo = mockStatic(ServerInfoUtils.class)) {
            serverInfo.when(ServerInfoUtils::getServerInfos)
                .thenReturn(sampleExtra("CPU-1", "MB-1"));
            Path storeDir = Files.createDirectory(tempDir.resolve("complete"));
            Files.createDirectory(storeDir.resolve("clientLicense"));
            Path configFile = storeDir.resolve("clientConfig.json");
            Files.writeString(configFile,
                "{\"subject\":\"acme\",\"publicAlias\":\"acme-public-alias\",\"storePass\":\"pass1234\"}",
                StandardCharsets.UTF_8);
            try (ZipFile zip = new ZipFile(storeDir.resolve("clientLicense.zip").toFile())) {
                zip.addFile(configFile.toFile());
            }
            LicenseVerifyProperties properties = new LicenseVerifyProperties();
            properties.setStorePath(storeDir.toString());

            CustomLicenseManager manager = new CustomLicenseManager(properties);

            assertThat(manager).isNotNull();
            assertThat(storeDir.resolve("clientLicense").resolve("clientConfig.json"))
                .isRegularFile();
        }
    }

    private static LicenseParam mockLicenseParam() {
        KeyStoreParam keyStoreParam = mock(KeyStoreParam.class);
        when(keyStoreParam.getAlias()).thenReturn(SUBJECT + "-public-alias");
        when(keyStoreParam.getStorePwd()).thenReturn("pass1234");
        CipherParam cipherParam = new DefaultCipherParam("pass1234");
        Preferences preferences = Preferences.userNodeForPackage(CustomLicenseManagerTest.class);
        return new DefaultLicenseParam(SUBJECT, preferences, keyStoreParam, cipherParam);
    }

    private static LicenseExtraModel sampleExtra(String cpuSerial, String mainBoardSerial) {
        LicenseExtraModel model = new LicenseExtraModel();
        model.setCpuSerial(cpuSerial);
        model.setMainBoardSerial(mainBoardSerial);
        model.setIpAddress(Set.of("10.0.0.1"));
        model.setMacAddress(Set.of("AA-BB-CC-DD-EE-FF"));
        return model;
    }

    private static LicenseContent buildContent(LicenseExtraModel extra,
        Date notBefore,
        Date notAfter) {
        X500Principal principal = new X500Principal("CN=localhost");
        LicenseContent content = new LicenseContent();
        content.setHolder(principal);
        content.setIssuer(principal);
        content.setSubject(SUBJECT);
        content.setIssued(notBefore);
        content.setConsumerType("User");
        content.setConsumerAmount(1);
        content.setNotBefore(notBefore);
        content.setNotAfter(notAfter);
        content.setExtra(extra);
        return content;
    }
}
