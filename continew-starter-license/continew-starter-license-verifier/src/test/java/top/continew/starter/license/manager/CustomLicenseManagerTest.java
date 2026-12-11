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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.schlichtherle.license.CipherParam;
import de.schlichtherle.license.DefaultCipherParam;
import de.schlichtherle.license.DefaultLicenseParam;
import de.schlichtherle.license.KeyStoreParam;
import de.schlichtherle.license.LicenseContent;
import de.schlichtherle.license.LicenseContentException;
import de.schlichtherle.license.LicenseNotary;
import de.schlichtherle.license.LicenseParam;
import de.schlichtherle.xml.GenericCertificate;
import net.lingala.zip4j.ZipFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.continew.starter.license.autoconfigure.LicenseVerifyProperties;
import top.continew.starter.license.exception.LicenseException;
import top.continew.starter.license.model.LicenseExtraModel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.security.auth.x500.X500Principal;

/**
 * {@link CustomLicenseManager} 证书校验与容错单元测试。
 *
 * @author luoqiz
 * @since 3.1.0
 */
class CustomLicenseManagerTest {

    @Test
    @DisplayName("缓存证书过期后 verify 必须重新执行 validate 并拒绝通过")
    void shouldRejectExpiredCachedCertificateOnVerify() throws Exception {
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        LicenseParam licenseParam = mockLicenseParam("acme");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);

        LicenseContent expiredContent = buildContent("acme", serverInfo,
            new Date(System.currentTimeMillis() - 120_000L),
            new Date(System.currentTimeMillis() - 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(expiredContent);
        manager.setCachedCertificate(cached);

        LicenseNotary notary = mock(LicenseNotary.class);
        assertThatThrownBy(() -> manager.verify(notary))
            .isInstanceOf(LicenseContentException.class);
    }

    @Test
    @DisplayName("缓存证书在有效期内且硬件匹配时 verify 正常通过")
    void shouldAcceptValidCachedCertificateOnVerify() throws Exception {
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        LicenseParam licenseParam = mockLicenseParam("acme");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);

        LicenseContent validContent = buildContent("acme", serverInfo,
            new Date(System.currentTimeMillis() - 60_000L),
            new Date(System.currentTimeMillis() + 60_000L));
        GenericCertificate cached = mock(GenericCertificate.class);
        when(cached.getContent()).thenReturn(validContent);
        manager.setCachedCertificate(cached);

        LicenseNotary notary = mock(LicenseNotary.class);
        assertThat(manager.verify(notary)).isSameAs(validContent);
    }

    @Test
    @DisplayName("validate 在证书硬件字段为 null 或不匹配时抛 LicenseException 且不报 NPE")
    void shouldThrowLicenseExceptionWhenHardwareMismatchesOrNull() {
        LicenseExtraModel serverInfo = sampleExtra("CPU-1", "MB-1");
        LicenseParam licenseParam = mockLicenseParam("acme");
        CustomLicenseManager manager = new CustomLicenseManager(licenseParam, serverInfo);
        Date notBefore = new Date(System.currentTimeMillis() - 60_000L);
        Date notAfter = new Date(System.currentTimeMillis() + 60_000L);

        LicenseContent nullCpu = buildContent("acme", sampleExtra(null, "MB-1"), notBefore,
            notAfter);
        assertThatThrownBy(() -> manager.validate(nullCpu)).isInstanceOf(LicenseException.class)
            .hasMessage("CPU序列号不匹配");

        LicenseContent nullBoard = buildContent("acme", sampleExtra("CPU-1", null), notBefore,
            notAfter);
        assertThatThrownBy(() -> manager.validate(nullBoard)).isInstanceOf(LicenseException.class)
            .hasMessage("主板序列号不匹配");

        LicenseExtraModel wrongIp = sampleExtra("CPU-1", "MB-1");
        wrongIp.setIpAddress(null);
        assertThatThrownBy(() -> manager.validate(buildContent("acme", wrongIp, notBefore,
            notAfter))).isInstanceOf(LicenseException.class).hasMessage("IP地址不匹配");

        LicenseExtraModel wrongMac = sampleExtra("CPU-1", "MB-1");
        wrongMac.setMacAddress(null);
        assertThatThrownBy(() -> manager.validate(buildContent("acme", wrongMac, notBefore,
            notAfter))).isInstanceOf(LicenseException.class).hasMessage("MAC地址不匹配");
    }

    @Test
    @DisplayName("压缩包缺少 clientConfig.json 时抛出明确的 LicenseException 而非 NPE")
    void shouldThrowLicenseExceptionWhenClientConfigMissing(@TempDir Path tempDir)
        throws Exception {
        Path dummyFile = tempDir.resolve("readme.txt");
        Files.writeString(dummyFile, "empty", StandardCharsets.UTF_8);
        try (ZipFile zip = new ZipFile(tempDir.resolve("clientLicense.zip").toFile())) {
            zip.addFile(dummyFile.toFile());
        }

        LicenseVerifyProperties properties = new LicenseVerifyProperties();
        properties.setStorePath(tempDir.toString());

        assertThatThrownBy(() -> new CustomLicenseManager(properties))
            .isInstanceOf(LicenseException.class)
            .hasMessageContaining("clientConfig.json");
    }

    private static LicenseParam mockLicenseParam(String subject) {
        KeyStoreParam keyStoreParam = mock(KeyStoreParam.class);
        when(keyStoreParam.getAlias()).thenReturn(subject + "-public-alias");
        when(keyStoreParam.getStorePwd()).thenReturn("pass1234");
        CipherParam cipherParam = new DefaultCipherParam("pass1234");
        Preferences preferences = Preferences.userNodeForPackage(CustomLicenseManagerTest.class);
        return new DefaultLicenseParam(subject, preferences, keyStoreParam, cipherParam);
    }

    private static LicenseExtraModel sampleExtra(String cpuSerial, String mainBoardSerial) {
        LicenseExtraModel model = new LicenseExtraModel();
        model.setCpuSerial(cpuSerial);
        model.setMainBoardSerial(mainBoardSerial);
        model.setIpAddress(Set.of("10.0.0.1"));
        model.setMacAddress(Set.of("AA-BB-CC-DD-EE-FF"));
        return model;
    }

    private static LicenseContent buildContent(String subject,
        LicenseExtraModel extra,
        Date notBefore,
        Date notAfter) {
        X500Principal principal = new X500Principal("CN=localhost");
        LicenseContent content = new LicenseContent();
        content.setHolder(principal);
        content.setIssuer(principal);
        content.setSubject(subject);
        content.setIssued(notBefore);
        content.setConsumerType("User");
        content.setConsumerAmount(1);
        content.setNotBefore(notBefore);
        content.setNotAfter(notAfter);
        content.setExtra(extra);
        return content;
    }
}
