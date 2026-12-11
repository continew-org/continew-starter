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

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.ArrayUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.continew.starter.core.constant.StringConstants;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.LineNumberReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 运行命令行工具类
 *
 * @author loach
 * @since 2.12.0
 */
public class ExecCmdUtil {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExecCmdUtil.class);

    private static final long DEFAULT_TIMEOUT_SECONDS = 30L;

    private static final long STREAM_DRAIN_TIMEOUT_SECONDS = 5L;

    private static final Executor VIRTUAL_EXECUTOR = task -> Thread.ofVirtual().start(task);

    private static final String CREATE_3RDSESSION_SHELL_SCRIPT =
        "head -n 80 /dev/urandom | tr -dc A-Za-z0-9 | head -c 168";

    private ExecCmdUtil() {
    }

    /**
     * 直接执行命令参数数组，不经过系统 shell 解释器（避免命令注入）。
     *
     * @param command 命令及参数数组
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException 命令启动失败、超时或返回非 0 退出码时抛出
     * @since 3.1.0
     */
    public static String execCommand(String... command) throws IOException {
        if (command == null || command.length == 0) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        return execCommand(Arrays.asList(command), Collections.emptyMap());
    }

    /**
     * 直接执行命令参数列表，不经过系统 shell 解释器（避免命令注入）。
     *
     * @param command 命令及参数列表
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException 命令启动失败、超时或返回非 0 退出码时抛出
     * @since 3.1.0
     */
    public static String execCommand(List<String> command) throws IOException {
        return execCommand(command, Collections.emptyMap());
    }

    /**
     * 直接执行命令参数列表并附加环境变量，不经过系统 shell 解释器（避免命令注入与命令行明文密码暴露）。
     *
     * @param command     命令及参数列表
     * @param environment 附加环境变量，可为 {@code null} 或空
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException 命令启动失败、超时或返回非 0 退出码时抛出
     * @since 3.1.0
     */
    public static String execCommand(List<String> command, Map<String, String> environment)
        throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        String executable = command.get(0);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (environment != null && !environment.isEmpty()) {
            Map<String, String> processEnv = builder.environment();
            environment.forEach((key, value) -> {
                if (key != null && value != null) {
                    processEnv.put(key, value);
                }
            });
        }
        Process process = builder.start();
        CompletableFuture<String> outputFuture = null;
        try {
            closeQuietly(process.getOutputStream());
            // 先异步排空合并流再限时等待退出，既防止缓冲区满死锁，也保证超时可达
            outputFuture = readStreamAsync(process.getInputStream());
            waitForProcess(process, executable);
            String output = awaitStreamOutput(outputFuture, process.getInputStream());
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new IOException("命令执行失败 [%s], exitCode=%d, output=%s".formatted(executable,
                    exitCode, output));
            }
            return output;
        } finally {
            destroyProcessTree(process);
            closeQuietly(process.getInputStream());
            cancelQuietly(outputFuture);
        }
    }

    /**
     * 执行cmd命令(shell脚本)
     *
     * @param cmd linux sh/windows bat命令
     * @return String 返回打印信息
     * @throws IOException 执行失败或超时时抛出
     */
    public static String exec(String... cmd) throws IOException {
        if (cmd == null || cmd.length == 0) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        Process process;
        if (FileUtil.isWindows()) {
            if (cmd.length == 1) {
                process = Runtime.getRuntime().exec(cmd[0]);
            } else {
                process = new ProcessBuilder(cmd).start();
            }
        } else {
            String[] shellCmd = ArrayUtil.addAll(new String[] {"/bin/sh", "-c"}, cmd);
            process = new ProcessBuilder(shellCmd).start();
        }

        CompletableFuture<String> outFuture = null;
        CompletableFuture<String> errFuture = null;
        try {
            closeQuietly(process.getOutputStream());
            // 双流在独立虚拟线程并发排空后再等待进程退出，避免死锁且超时可控
            outFuture = readStreamAsync(process.getInputStream());
            errFuture = readStreamAsync(process.getErrorStream());
            waitForProcess(process, cmd[0]);
            String print = awaitStreamOutput(outFuture, process.getInputStream());
            String err = awaitStreamOutput(errFuture, process.getErrorStream());
            return print + " " + err;
        } finally {
            destroyProcessTree(process);
            closeQuietly(process.getInputStream());
            closeQuietly(process.getErrorStream());
            cancelQuietly(outFuture);
            cancelQuietly(errFuture);
        }
    }

    private static void cancelQuietly(CompletableFuture<String> future) {
        if (future != null && !future.isDone()) {
            future.cancel(true);
        }
    }

    private static CompletableFuture<String> readStreamAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> readProcess(in), VIRTUAL_EXECUTOR);
    }

    private static void waitForProcess(Process process, String executable) throws IOException {
        try {
            if (!process.waitFor(DEFAULT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                destroyProcessTree(process);
                throw new IOException("命令执行超时: " + executable);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            throw new IOException("命令执行被中断: " + executable, e);
        }
    }

    private static String awaitStreamOutput(CompletableFuture<String> future, InputStream stream)
        throws IOException {
        try {
            return future.get(STREAM_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeQuietly(stream);
            future.cancel(true);
            throw new IOException("读取进程输出被中断", e);
        } catch (TimeoutException e) {
            closeQuietly(stream);
            future.cancel(true);
            throw new IOException("读取进程输出超时", e);
        } catch (ExecutionException e) {
            LOGGER.error("读取进程输出异常", e.getCause());
            return StringConstants.EMPTY;
        }
    }

    private static void destroyProcessTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException ignored) {
            // 部分受限运行时不支持枚举子进程
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private static void closeQuietly(OutputStream out) {
        if (out == null) {
            return;
        }
        try {
            out.close();
        } catch (IOException ignored) {
            // 关闭 stdin 失败不影响后续读取
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // 仅用于超时唤醒阻塞读线程
        }
    }

    /**
     * 读取 InputStream 内容为字符串。
     *
     * @param in 输入流
     * @return 拼接后的字符串，读取失败返回空字符串
     */
    private static String readProcess(InputStream in) {
        try (LineNumberReader print = new LineNumberReader(
            new InputStreamReader(in, consoleCharset()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = print.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            LOGGER.error("读取进程输出异常", e);
        }
        return StringConstants.EMPTY;
    }

    /**
     * 控制台输出字符集：优先使用操作系统原生编码（如中文 Windows 的 GBK），否则回退 JVM 默认编码
     *
     * @return 控制台输出字符集
     */
    private static Charset consoleCharset() {
        String nativeEncoding = System.getProperty("native.encoding");
        if (nativeEncoding != null) {
            try {
                return Charset.forName(nativeEncoding);
            } catch (IllegalArgumentException ignored) {
                // 非法编码名时回退默认字符集
            }
        }
        return Charset.defaultCharset();
    }

    /**
     * 执行linux命令(shell脚本)生成3rd_session随机数
     *
     * @return 随机数
     * @throws IOException 执行失败时抛出
     */
    public static String create3rdSessionToken() throws IOException {
        return exec(CREATE_3RDSESSION_SHELL_SCRIPT);
    }
}
