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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * {@link ExecCmdUtil} 命令执行测试，仅使用无写入、无网络行为的只读命令。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ExecCmdUtilTest {

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("Windows：单参数命令走单字符串执行分支并返回标准输出")
    void shouldExecSingleArgumentCommandOnWindows() throws Exception {
        // 锁定当前行为：stdout 与 stderr 以单个空格拼接，stderr 为空时保留尾随空格
        assertThat(ExecCmdUtil.exec("cmd.exe /c echo hello")).isEqualTo("hello ");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("Windows：多参数命令走数组执行分支并返回标准输出")
    void shouldExecMultipleArgumentsCommandOnWindows() throws Exception {
        assertThat(ExecCmdUtil.exec("cmd.exe", "/c", "echo", "hello")).isEqualTo("hello ");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("Unix：命令经 /bin/sh -c 包装执行")
    void shouldExecCommandViaShellOnUnix() throws Exception {
        // 锁定当前行为：varargs 整体拼接在 /bin/sh -c 之后，须以单个元素传递完整脚本
        assertThat(ExecCmdUtil.exec("echo hello")).isEqualTo("hello ");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("Unix：脚本内管道可用")
    void shouldSupportPipeInScriptOnUnix() throws Exception {
        assertThat(ExecCmdUtil.exec("echo hi | tr a-z A-Z")).isEqualTo("HI ");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @DisplayName("create3rdSessionToken 返回 168 位字母数字随机串")
    void shouldCreate3rdSessionTokenWithFixedLengthOnLinux() throws Exception {
        String token = ExecCmdUtil.create3rdSessionToken();
        assertThat(token.trim()).hasSize(168).matches("[A-Za-z0-9]+");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("execCommand 直接以参数数组执行，不解释 shell 元字符")
    void shouldNotInterpretShellMetaCharactersInExecCommand() throws Exception {
        String payload = "safe; echo injected $(id)";
        String output = ExecCmdUtil.execCommand(List.of("echo", payload));
        assertThat(output).isEqualTo(payload);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("execCommand 在进程返回非 0 退出码时抛出 IOException")
    void shouldThrowWhenExecCommandExitsNonZero() {
        assertThatThrownBy(() -> ExecCmdUtil.execCommand("sh", "-c", "echo fail >&2; exit 2"))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("exitCode=2")
            .hasMessageContaining("fail");
    }

    @Test
    @DisplayName("execCommand 与 exec 在空参数时抛出 IllegalArgumentException")
    void shouldRejectEmptyCommand() {
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(Collections.emptyList())).isInstanceOf(
            IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand()).isInstanceOf(
            IllegalArgumentException.class);
        assertThatThrownBy(ExecCmdUtil::exec).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("exec 在大量 stderr 输出时不发生管道死锁")
    void shouldDrainLargeStderrWithoutDeadlock() throws Exception {
        String output = ExecCmdUtil.exec(
            "awk 'BEGIN{for(i=0;i<10000;i++) print \"errline\" i > \"/dev/stderr\"; "
                + "print \"ok\"}'");
        assertThat(output).startsWith("ok ").contains("errline9999");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("execCommand 支持通过环境变量传递敏感参数")
    void shouldPassEnvironmentVariablesInExecCommand() throws Exception {
        String output = ExecCmdUtil.execCommand(List.of("sh", "-c", "printf '%s' \"$TEST_SECRET\""),
            Map.of("TEST_SECRET", "s3cr3t;val"));
        assertThat(output).isEqualTo("s3cr3t;val");
    }
}
