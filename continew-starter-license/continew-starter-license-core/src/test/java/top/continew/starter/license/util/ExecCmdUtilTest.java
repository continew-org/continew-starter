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
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link ExecCmdUtil} 命令执行测试，仅使用本地只读命令或自建命令探针，不依赖网络与外部服务。
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ExecCmdUtilTest {

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("Windows：单参数命令按空白分词后直连执行并返回标准输出")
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
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("exec 兼容入口在非 0 退出码时仍返回输出，不抛出异常")
    void shouldReturnOutputForNonZeroExitCodeInLegacyExec() throws Exception {
        assertThat(ExecCmdUtil.exec("exit 2")).isEqualTo(" ");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("exec 兼容入口在大量 stderr 输出时不发生管道死锁")
    void shouldDrainLargeStderrWithoutDeadlock() throws Exception {
        String script = quotedJavaCommand() + " big 10000 err";
        String output = ExecCmdUtil.exec(script);
        assertThat(output).contains("line-0").contains("line-9999");
    }

    @Test
    @DisplayName("create3rdSessionToken 返回 168 位字母数字随机串")
    void shouldCreate3rdSessionTokenWithFixedLength() throws Exception {
        String token = ExecCmdUtil.create3rdSessionToken();
        assertThat(token).hasSize(168).matches("[A-Za-z0-9]+");
        assertThat(ExecCmdUtil.create3rdSessionToken()).isNotEqualTo(token);
    }

    @Test
    @DisplayName("execCommand 以参数数组直连执行，shell 元字符与引号原样作为参数")
    void shouldPassArgumentsWithoutShellInterpretation() throws Exception {
        String payload = "safe; echo injected $(id) \"quoted\" 'single'";
        String output = ExecCmdUtil.execCommand(probeCommand("echo-args", payload, "second arg"));
        assertThat(output).isEqualTo(payload + "|second arg");
    }

    @Test
    @DisplayName("execCommand 支持 String 变长参数入口")
    void shouldExecCommandWithVarargs() throws Exception {
        List<String> command = probeCommand("echo-args", "varargs");
        String output = ExecCmdUtil.execCommand(command.toArray(String[]::new));
        assertThat(output).isEqualTo("varargs");
    }

    @Test
    @DisplayName("execCommand 通过环境变量传递敏感参数且不进入进程命令行")
    void shouldPassSecretsThroughEnvironmentOnly() throws Exception {
        String secret = "s3cr3t; touch /tmp/should-not-exist $(id)";
        String output = ExecCmdUtil.execCommand(probeCommand("env-cmdline", "CONTINEW_TEST_SECRET"),
            Map.of("CONTINEW_TEST_SECRET", secret));
        String[] parts = output.split("\u0001", -1);
        assertThat(parts).hasSize(2);
        assertThat(parts[0]).isEqualTo(secret);
        assertThat(parts[1]).contains("env-cmdline").doesNotContain(secret);
    }

    @Test
    @DisplayName("execCommand 在非 0 退出码时抛出包含命令摘要与输出的异常，且不泄露环境变量")
    void shouldIncludeSummaryAndOutputWhenExitCodeNonZero() {
        String secret = "env-secret-value";
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeCommand("fail", "3", "stdout-text",
            "stderr-text"), Map.of("CONTINEW_SECRET", secret)))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("exitCode=3")
            .hasMessageContaining("CommandProbe")
            .hasMessageContaining("stdout-text")
            .hasMessageContaining("stderr-text")
            .hasMessageNotContaining(secret);
    }

    @Test
    @DisplayName("非 0 退出码异常同时脱敏输出与命令摘要中的敏感值")
    void shouldRedactSensitiveOutputOnFailure() {
        String secret = "OutputSecret-123";
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(
            probeCommand("fail", "3", secret, "err-output"),
            Map.of("CONTINEW_LICENSE_STOREPASS", secret)))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("exitCode=3")
            .hasMessageContaining("err-output")
            .hasMessageContaining("***")
            .hasMessageNotContaining(secret);
    }

    @Test
    @DisplayName("异常命令摘要对敏感参数值脱敏，且命令启动失败时同样不泄露")
    void shouldRedactSensitiveArgumentsInExceptionSummary() {
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(
            List.of("continew-missing-command-for-test",
                "-storepass", "Secret123", "password=Secret456", "token=Secret789"),
            Map
                .of("CONTINEW_SECRET", "Secret000")))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("continew-missing-command-for-test")
            .hasMessageContaining("***")
            .hasMessageNotContaining("Secret123")
            .hasMessageNotContaining("Secret456")
            .hasMessageNotContaining("Secret789")
            .hasMessageNotContaining("Secret000");
    }

    @Test
    @DisplayName("命令参数、环境变量名与超时时间非法时抛出 IllegalArgumentException")
    void shouldRejectInvalidCommandArguments() {
        List<String> probeArgs = probeCommand("echo-args");
        List<String> emptyCommand = Collections.emptyList();
        List<String> blankExecutable = List.of(" ", "arg");
        List<String> nullArgument = Collections.singletonList(null);
        Map<String, String> nullKeyEnvironment = timeoutMap();
        Duration zeroTimeout = Duration.ZERO;
        Duration negativeTimeout = Duration.ofMillis(-1);
        assertThatThrownBy(ExecCmdUtil::execCommand)
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand((String[]) null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(emptyCommand))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(blankExecutable))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(nullArgument))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeArgs, nullKeyEnvironment))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeArgs, Map.of(), zeroTimeout))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeArgs, Map.of(), negativeTimeout))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(ExecCmdUtil::exec).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecCmdUtil.exec((String[]) null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("环境变量值为 null 时忽略，不抛出异常")
    void shouldIgnoreNullEnvironmentValue() throws Exception {
        Map<String, String> environment = new HashMap<>();
        environment.put("CONTINEW_NULL_ENV", null);
        String output = ExecCmdUtil.execCommand(probeCommand("echo-args", "ok"), environment);
        assertThat(output).isEqualTo("ok");
    }

    @Test
    @DisplayName("环境变量名包含等号时抛出 IllegalArgumentException")
    void shouldRejectInvalidEnvironmentName() {
        List<String> probeArgs = probeCommand("echo-args", "ok");
        Map<String, String> environment = Map.of("BAD=NAME", "value");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeArgs, environment))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("环境变量名非法");
    }

    private static Map<String, String> timeoutMap() {
        Map<String, String> environment = new HashMap<>();
        environment.put(null, "value");
        return environment;
    }

    @Test
    @DisplayName("execCommand 超时后终止进程并抛出 IOException")
    void shouldTimeoutAndTerminateProcess(@TempDir Path tempDir) throws Exception {
        Path pidFile = tempDir.resolve("sleep.pid");
        long start = System.nanoTime();
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeCommand("sleep", "30000", pidFile
            .toString()), Map.of(), Duration.ofMillis(2000)))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("超时")
            .hasMessageContaining("CommandProbe");
        assertThat(System.nanoTime() - start).isLessThan(Duration.ofSeconds(10).toNanos());
        long pid = Long.parseLong(Files.readString(pidFile).trim());
        awaitProcessGone(pid);
        assertThat(isAlive(pid)).isFalse();
    }

    @Test
    @DisplayName("execCommand 超时后销毁整个进程树（含子进程）")
    void shouldDestroyProcessTreeOnTimeout(@TempDir Path tempDir) throws Exception {
        Path pidFile = tempDir.resolve("tree.pid");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(probeCommand("spawn-child", pidFile
            .toString(), "30000"), Map.of(), Duration.ofMillis(2500)))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("超时");
        String[] lines = Files.readString(pidFile).trim().split("\\R");
        assertThat(lines).hasSize(2);
        long parentPid = Long.parseLong(lines[0]);
        long childPid = Long.parseLong(lines[1]);
        awaitProcessGone(parentPid);
        awaitProcessGone(childPid);
        assertThat(isAlive(parentPid)).isFalse();
        assertThat(isAlive(childPid)).isFalse();
    }

    @Test
    @DisplayName("execCommand 被中断时恢复中断标记、终止进程并抛出 IOException")
    void shouldTerminateProcessWhenInterrupted(@TempDir Path tempDir) throws Exception {
        Path pidFile = tempDir.resolve("interrupt.pid");
        List<String> command = probeCommand("sleep", "30000", pidFile.toString());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptedFlag = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                ExecCmdUtil.execCommand(command);
            } catch (Throwable e) {
                failure.set(e);
                interruptedFlag.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        awaitFileContent(pidFile);
        worker.interrupt();
        worker.join(5000L);
        assertThat(worker.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(IOException.class).hasMessageContaining("中断");
        assertThat(interruptedFlag.get()).isTrue();
        long pid = Long.parseLong(Files.readString(pidFile).trim());
        awaitProcessGone(pid);
        assertThat(isAlive(pid)).isFalse();
    }

    @Test
    @DisplayName("execCommand 异步排空大量输出不发生管道死锁")
    void shouldDrainLargeOutputWithoutDeadlock() throws Exception {
        String output = ExecCmdUtil.execCommand(probeCommand("big", "20000"));
        assertThat(output).contains("line-0").contains("line-19999");
    }

    @Test
    @DisplayName("execCommand 合并大量 stderr 输出并异步排空，不发生管道死锁")
    void shouldDrainLargeStderrOnSuccess() throws Exception {
        String output = ExecCmdUtil.execCommand(probeCommand("big", "5000", "err"));
        assertThat(output).contains("line-0").contains("line-4999");
    }

    @Test
    @DisplayName("execCommand 并发执行多个大输出命令均能正常完成")
    void shouldExecuteConcurrentlyWithoutDeadlock() throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(executor.submit(() -> ExecCmdUtil.execCommand(probeCommand("big",
                    "3000"))));
            }
            for (Future<String> future : futures) {
                String output = future.get(20L, TimeUnit.SECONDS);
                assertThat(output).contains("line-0").contains("line-2999");
            }
        } catch (ExecutionException e) {
            throw new AssertionError("并发命令执行失败", e.getCause());
        }
    }

    @Test
    @DisplayName("execCommand 按 native.encoding 解码输出，非法编码时回退默认字符集")
    void shouldDecodeOutputUsingNativeEncoding() throws Exception {
        String originalEncoding = System.getProperty("native.encoding");
        try {
            System.setProperty("native.encoding", "GBK");
            String output = ExecCmdUtil.execCommand(probeCommand("write-bytes", "GBK", "中文输出"));
            assertThat(output).isEqualTo("中文输出");

            System.setProperty("native.encoding", "not-a-charset");
            assertThat(ExecCmdUtil.execCommand(probeCommand("echo-args", "fallback")))
                .isEqualTo("fallback");

            System.clearProperty("native.encoding");
            assertThat(ExecCmdUtil.execCommand(probeCommand("echo-args", "default")))
                .isEqualTo("default");
        } finally {
            if (originalEncoding == null) {
                System.clearProperty("native.encoding");
            } else {
                System.setProperty("native.encoding", originalEncoding);
            }
        }
    }

    @Test
    @DisplayName("execCommand 输出超过 1 MiB 时截断并追加标记，进程仍正常结束")
    void shouldTruncateLargeOutput() throws Exception {
        String output = ExecCmdUtil.execCommand(probeCommand("big", "150000"));
        assertThat(output).contains("line-0").contains("[... output truncated ...]")
            .doesNotContain("line-149999");
        assertThat(output.length()).isLessThanOrEqualTo(1_048_576);
    }

    @Test
    @DisplayName("旧 exec 单路输出超过 1 MiB 时截断并追加标记")
    void shouldTruncateLargeOutputInLegacyExec() throws Exception {
        String output = ExecCmdUtil.exec(quotedJavaCommand() + " big 150000");
        assertThat(output).contains("line-0").contains("[... output truncated ...]")
            .doesNotContain("line-149999");
        assertThat(output.length()).isLessThanOrEqualTo(1_048_577);
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("旧 exec 多行输出按旧语义去掉换行并拼接")
    void shouldConcatenateLinesWithoutNewlinesInLegacyExec() throws Exception {
        assertThat(ExecCmdUtil.exec(quotedJavaCommand() + " big 3"))
            .isEqualTo("line-0line-1line-2 ");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("旧 exec 无换行长输出按固定缓冲读取，不 OOM 且总长度受限")
    void shouldBoundNoNewlineOutputInLegacyExec() throws Exception {
        String output = ExecCmdUtil.exec(quotedJavaCommand() + " no-newline " + (2 * 1024 * 1024));
        assertThat(output).startsWith("x").contains("[... output truncated ...]");
        assertThat(output.length()).isLessThanOrEqualTo(1_048_577);
    }

    @Test
    @DisplayName("非 0 退出码异常中的大输出先脱敏再截断至 4 KiB")
    void shouldTruncateAndRedactLargeFailureOutput() {
        String secret = "FailureOutputSecret";
        List<String> command = new ArrayList<>(probeCommand("big-fail", "150000", secret + "\n"));
        command.add("--token");
        command.add(secret);
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(command))
            .isInstanceOf(IOException.class)
            .satisfies(e -> {
                String message = e.getMessage();
                assertThat(message.length()).isLessThan(6_000);
                assertThat(message).contains("exitCode=3")
                    .contains("***")
                    .contains("[... output truncated ...]")
                    .doesNotContain(secret);
            });
    }

    @Test
    @DisplayName("命令摘要覆盖多参数 URL、分隔参数、冒号/等号与常见敏感选项")
    void shouldRedactExtendedSensitiveArgumentForms() {
        List<String> command = List.of("continew-missing-command-for-test",
            "https://example.test/api?a=1&token=UrlSecret123", "--token", "TokenSecret456",
            "-passin", "pass:PassinSecret000", "pass:ColonSecret111", "pass=EqualsSecret222",
            "-storepass:env", "CONTINEW_LICENSE_STOREPASS", "-keypass=file",
            "CONTINEW_LICENSE_KEYPASS_FILE");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(command))
            .isInstanceOf(IOException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("a=1").contains("-storepass:env")
                .contains("CONTINEW_LICENSE_STOREPASS")
                .contains("-keypass=file")
                .contains("CONTINEW_LICENSE_KEYPASS_FILE")
                .contains("***")
                .doesNotContain("UrlSecret123", "TokenSecret456", "PassinSecret000",
                    "ColonSecret111", "EqualsSecret222"));
    }

    @Test
    @DisplayName("脱敏覆盖独立敏感选项、Authorization 头与 URL userinfo，且保留 host 与 URL 结构")
    void shouldRedactSensitiveOptionHeaderAndUrlUserInfo() {
        List<String> command = List.of("continew-missing-command-for-test", "--store-pass",
            "StorePassSecret", "--access-token", "AccessTokenSecret", "--access-key",
            "AccessKeySecret", "--secret-key", "SecretKeySecret", "-H",
            "Authorization: Bearer AuthHeaderSecret",
            "Authorization: Basic dXNlcjpwYXNz==",
            "https://u:UrlPassSecret@example.test/api?token=UrlQuerySecret&a=1",
            "https://v:NoPathPassSecret@example.test",
            "-H \"Authorization: Bearer CombinedHeaderSecret\"");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(command))
            .isInstanceOf(IOException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("--store-pass ***")
                .contains("--access-token ***")
                .contains("--access-key ***")
                .contains("--secret-key ***")
                .contains("Authorization: ***")
                .contains("https://u:***@example.test/api")
                .contains("https://v:***@example.test")
                .contains("a=1")
                .contains("***")
                .doesNotContain("StorePassSecret", "AccessTokenSecret", "AccessKeySecret",
                    "SecretKeySecret", "AuthHeaderSecret", "dXNlcjpwYXNz==", "UrlPassSecret",
                    "UrlQuerySecret", "NoPathPassSecret", "CombinedHeaderSecret"));
    }

    @Test
    @DisplayName("通用命令的 -p 不视为敏感选项，密码类命令的 -p 仍脱敏")
    void shouldHandleShortPasswordOptionByExecutable() {
        List<String> genericCommand = List.of("continew-missing-command-for-test", "-p",
            "/data/license", "--token", "TokenSecret123", "-storepass:env",
            "CONTINEW_LICENSE_STOREPASS");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(genericCommand))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("-p /data/license")
            .hasMessageContaining("--token ***")
            .hasMessageContaining("-storepass:env")
            .hasMessageContaining("CONTINEW_LICENSE_STOREPASS")
            .hasMessageNotContaining("TokenSecret123");
        List<String> passwordCommand = List.of("/nonexistent/sshpass", "-p", "SshPassSecret",
            "true");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(passwordCommand))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("-p ***")
            .hasMessageNotContaining("SshPassSecret");
        List<String> attachedCommand = List.of("/nonexistent/mysql", "-pAttachedSecret");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(attachedCommand))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("-p***")
            .hasMessageNotContaining("AttachedSecret");
        List<String> exeCommand = List.of("/nonexistent/mysql.exe", "-p", "ExePassSecret");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(exeCommand))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("-p ***")
            .hasMessageNotContaining("ExePassSecret");
    }

    @Test
    @DisplayName("短敏感值仅按词边界脱敏，避免误伤普通文本")
    void shouldRedactShortSecretByWordBoundary() {
        List<String> command = new ArrayList<>(probeCommand("fail", "3", "a data", "err"));
        command.add("--token");
        command.add("a");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(command))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("*** data")
            .hasMessageContaining("--token ***");
    }

    @Test
    @DisplayName("非 0 退出码脱敏从敏感参数中提取的取值")
    void shouldRedactSecretsExtractedFromArgumentsOnFailure() {
        List<String> command = new ArrayList<>(probeCommand("fail", "3", "UrlSecret123", "err"));
        command.add("https://example.test/?a=1&token=UrlSecret123");
        assertThatThrownBy(() -> ExecCmdUtil.execCommand(command))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("exitCode=3")
            .hasMessageContaining("***")
            .hasMessageContaining("a=1")
            .hasMessageNotContaining("UrlSecret123");
    }

    @Test
    @EnabledOnOs({
        OS.LINUX, OS.MAC
    })
    @DisplayName("旧 exec 异常摘要对敏感选项值脱敏且保留截断上限")
    void shouldRedactSensitiveValuesInLegacyExecExceptionSummary(@TempDir Path tempDir)
        throws Exception {
        String secret = "LegacySecret123";
        Path marker = tempDir.resolve("legacy-started");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                ExecCmdUtil.exec("echo -storepass " + secret + " --token TokenSecret456 "
                    + "pass:ColonSecret789 && printf started > \"" + marker + "\" && sleep 30");
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        worker.start();
        awaitFileContent(marker);
        worker.interrupt();
        worker.join(5000L);
        assertThat(worker.isAlive()).isFalse();
        assertThat(failure.get()).isInstanceOf(IOException.class)
            .hasMessageContaining("***")
            .hasMessageNotContaining(secret)
            .hasMessageNotContaining("TokenSecret456")
            .hasMessageNotContaining("ColonSecret789");
    }

    private static List<String> probeCommand(String... probeArgs) {
        String[] command = new String[probeArgs.length + 4];
        command[0] = javaExecutable();
        command[1] = "-cp";
        command[2] = System.getProperty("java.class.path");
        command[3] = CommandProbe.class.getName();
        System.arraycopy(probeArgs, 0, command, 4, probeArgs.length);
        return List.of(command);
    }

    private static String quotedJavaCommand() {
        String java = javaExecutable();
        String classpath = System.getProperty("java.class.path").replace("\"", "\\\"");
        return "\"" + java + "\" -cp \"" + classpath + "\" " + CommandProbe.class.getName();
    }

    private static String javaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase().contains("windows")
            ? "java.exe" : "java";
        return Paths.get(System.getProperty("java.home"), "bin", executable).toString();
    }

    private static boolean isAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static void awaitProcessGone(long pid) throws Exception {
        ProcessHandle.of(pid).ifPresent(handle -> {
            try {
                handle.onExit().get(5L, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("等待进程退出失败: " + pid, e);
            }
        });
    }

    private static void awaitFileContent(Path file) throws Exception {
        Path directory = file.toAbsolutePath().getParent();
        try (WatchService watchService = directory.getFileSystem().newWatchService()) {
            directory.register(watchService, StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY);
            if (hasContent(file)) {
                return;
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                long remainingMillis = Duration
                    .ofNanos(Math.max(0L, deadline - System.nanoTime()))
                    .toMillis();
                if (remainingMillis <= 0) {
                    break;
                }
                WatchKey key = watchService.poll(remainingMillis, TimeUnit.MILLISECONDS);
                if (key != null) {
                    key.pollEvents();
                    key.reset();
                }
                if (hasContent(file)) {
                    return;
                }
            }
        }
        throw new IllegalStateException("等待进程写入文件超时: " + file);
    }

    private static boolean hasContent(Path file) {
        try {
            return Files.exists(file) && !Files.readString(file).isBlank();
        } catch (IOException ignored) {
            return false;
        }
    }
}
