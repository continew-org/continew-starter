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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.UnsupportedCharsetException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运行命令行工具类
 *
 * @author loach
 * @since 2.12.0
 */
public class ExecCmdUtil {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExecCmdUtil.class);

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30L);

    private static final Duration STREAM_DRAIN_TIMEOUT = Duration.ofSeconds(5L);

    private static final Executor VIRTUAL_EXECUTOR = task -> Thread.ofVirtual().start(task);

    private static final int MAX_ARGUMENT_LENGTH = 120;

    private static final int MAX_OUTPUT_CHARS = 1024 * 1024;

    private static final int MAX_EXCEPTION_OUTPUT_CHARS = 4 * 1024;

    private static final String OUTPUT_TRUNCATED_MARKER = "[... output truncated ...]";

    private static final Pattern ARGUMENT_TOKEN_PATTERN =
        Pattern.compile("[^\\s&;,]+|[\\s&;,]+");

    private static final Pattern URL_QUERY_PARAM_PATTERN =
        Pattern.compile("([?&;,])([^=&#;?\\s]+)=([^&#;,\\s]*)");

    private static final int TOKEN_LENGTH = 168;

    private static final char[] TOKEN_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            .toCharArray();

    private static final Set<String> PASSWORD_SHORT_OPTION_EXECUTABLES = Set.of("sshpass", "mysql",
        "mysqldump", "mysqladmin", "mysqlimport", "mysqlshow", "mariadb", "mariadb-dump",
        "mariadb-admin", "mariadb-import", "mariadb-show", "sqlcmd");

    private static final Set<String> NON_SECRET_REFERENCES = Set.of("env", "file", "stdin",
        "stdout");

    private static final int MIN_SUBSTRING_REDACT_LENGTH = 4;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 禁止实例化（工具类）
     */
    private ExecCmdUtil() {
    }

    /**
     * 直接执行命令参数数组，不经过系统 shell 解释器
     *
     * <p>标准输出与标准错误合并读取，最多保留 1 MiB 字符，超出时丢弃后续内容并追加截断标记；
     * 非 0 退出码异常中的输出先脱敏再截断至 4 KiB。</p>
     *
     * @param command 命令及参数数组
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException              命令启动失败、超时、被中断、读取输出失败或返回非 0 退出码时抛出
     * @throws IllegalArgumentException 命令参数为空、命令为空白或包含 null 参数时抛出
     * @since 3.1.0
     */
    public static String execCommand(String... command) throws IOException {
        if (command == null || command.length == 0) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        return execCommand(Arrays.asList(command), Collections.emptyMap());
    }

    /**
     * 直接执行命令参数列表，不经过系统 shell 解释器
     *
     * <p>标准输出与标准错误合并读取，最多保留 1 MiB 字符，超出时丢弃后续内容并追加截断标记；
     * 非 0 退出码异常中的输出先脱敏再截断至 4 KiB。</p>
     *
     * @param command 命令及参数列表
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException              命令启动失败、超时、被中断、读取输出失败或返回非 0 退出码时抛出
     * @throws IllegalArgumentException 命令参数为空、命令为空白或包含 null 参数时抛出
     * @since 3.1.0
     */
    public static String execCommand(List<String> command) throws IOException {
        return execCommand(command, Collections.emptyMap());
    }

    /**
     * 直接执行命令参数列表并附加环境变量，不经过系统 shell 解释器
     *
     * <p>敏感参数（如密码）应通过环境变量传递，避免出现在进程命令行中；环境变量值不会写入异常信息或日志。
     * 标准输出与标准错误合并读取，最多保留 1 MiB 字符，超出时丢弃后续内容并追加截断标记；非 0 退出码异常中的输出先脱敏再截断至 4 KiB。</p>
     *
     * @param command     命令及参数列表
     * @param environment 附加环境变量，可为 {@code null} 或空
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException              命令启动失败、超时、被中断、读取输出失败或返回非 0 退出码时抛出
     * @throws IllegalArgumentException 命令参数为空、命令为空白、包含 null 参数或环境变量名非法时抛出
     * @since 3.1.0
     */
    public static String execCommand(List<String> command, Map<String, String> environment)
        throws IOException {
        return execCommand(command, environment, DEFAULT_TIMEOUT);
    }

    /**
     * 直接执行命令参数列表并附加环境变量与自定义超时时间
     *
     * <p>标准输出与标准错误合并读取，最多保留 1 MiB 字符，超出时丢弃后续内容并追加截断标记；
     * 非 0 退出码异常中的输出先脱敏再截断至 4 KiB。</p>
     *
     * @param command     命令及参数列表
     * @param environment 附加环境变量，可为 {@code null} 或空
     * @param timeout     等待进程退出的超时时间，必须大于 0
     * @return 合并后的标准输出与标准错误内容
     * @throws IOException              命令启动失败、超时、被中断、读取输出失败或返回非 0 退出码时抛出
     * @throws IllegalArgumentException 命令参数、环境变量或超时时间非法时抛出
     */
    static String execCommand(List<String> command, Map<String, String> environment,
        Duration timeout)
        throws IOException {
        validateCommand(command);
        if (timeout == null || timeout.toMillis() <= 0) {
            throw new IllegalArgumentException("超时时间必须大于 0");
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        applyEnvironment(builder, environment);
        List<String> secrets = collectSensitiveValues(command, environment);
        String summary = redactSecrets(summarizeCommand(command), secrets);
        CommandResult result = execute(builder, summary, timeout, false, false);
        if (result.exitCode() != 0) {
            throw new IOException("命令执行失败 [" + summary + "], exitCode=" + result.exitCode()
                + ", output=" + summarizeFailureOutput(result.stdout(), secrets));
        }
        return result.stdout();
    }

    /**
     * 执行命令（Unix 下经 {@code /bin/sh -c} 解释脚本，Windows 下单元素参数按空白分词后直连执行）
     *
     * <p>该入口保留历史脚本语义，不会将多个参数拼接为命令字符串；执行前关闭子进程标准输入，标准输出与标准错误分别读取后以单个空格拼接返回，
     * 不因非 0 退出码抛出异常，最长等待 30 秒。单路输出最多保留 1 MiB 字符（含截断标记），读取完剩余输出后丢弃；
     * 命令摘要中的每个参数最多保留 120 字符，常见敏感选项、键值对、URL 用户信息与认证头脱敏为 {@code ***}。
     * 该入口不防注入，不得传入密码、令牌或不可信输入，此类场景请使用 {@link #execCommand(List, Map)}
     * 并通过环境变量传递敏感值。</p>
     *
     * @param cmd Unix sh 脚本或 Windows 命令及参数
     * @return 标准输出与标准错误以单个空格拼接后的内容
     * @throws IOException              命令启动失败、超时、被中断或读取输出失败时抛出
     * @throws IllegalArgumentException 命令参数为空、命令为空或包含 null 参数时抛出
     */
    public static String exec(String... cmd) throws IOException {
        if (cmd == null) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        validateCommand(Arrays.asList(cmd));
        List<String> command;
        if (isWindows()) {
            command = cmd.length == 1 ? tokenizeWindowsCommand(cmd[0]) : Arrays.asList(cmd);
        } else {
            command = new ArrayList<>(cmd.length + 2);
            command.add("/bin/sh");
            command.add("-c");
            command.addAll(Arrays.asList(cmd));
        }
        validateCommand(command);
        ProcessBuilder builder = new ProcessBuilder(command);
        List<String> secrets = collectSensitiveValues(command, null);
        String summary = redactSecrets(summarizeCommand(command), secrets);
        CommandResult result = execute(builder, summary, DEFAULT_TIMEOUT, true, true);
        return result.stdout() + " " + result.stderr();
    }

    /**
     * 生成 168 位字母数字随机串（3rd_session）
     *
     * @return 随机数
     * @throws IOException 保留以兼容既有方法签名，当前实现不抛出
     */
    @SuppressWarnings("java:S1130")
    public static String create3rdSessionToken() throws IOException {
        StringBuilder token = new StringBuilder(TOKEN_LENGTH);
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            token.append(TOKEN_ALPHABET[SECURE_RANDOM.nextInt(TOKEN_ALPHABET.length)]);
        }
        return token.toString();
    }

    /**
     * 校验命令及参数非空且不含 {@code null}
     *
     * @param command 命令及参数列表
     * @throws IllegalArgumentException 命令参数为空、命令为空白或包含 {@code null} 参数
     */
    private static void validateCommand(List<String> command) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("命令参数不能为空");
        }
        String executable = command.get(0);
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        for (String argument : command) {
            if (argument == null) {
                throw new IllegalArgumentException("命令参数不能包含 null");
            }
        }
    }

    /**
     * 将附加环境变量写入进程环境并校验变量名合法性
     *
     * @param builder                  进程构建器
     * @param environment              附加环境变量，可为 {@code null}
     * @throws IllegalArgumentException 环境变量名非法
     */
    private static void applyEnvironment(ProcessBuilder builder, Map<String, String> environment) {
        if (environment == null || environment.isEmpty()) {
            return;
        }
        Map<String, String> processEnvironment = builder.environment();
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isBlank() || key.indexOf('=') >= 0 || key.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("环境变量名非法");
            }
            if (value != null) {
                processEnvironment.put(key, value);
            }
        }
    }

    /**
     * 将 Windows 命令字符串按空白拆分为参数列表
     *
     * @param commandLine 命令字符串
     * @return 分词后的命令及参数列表
     */
    private static List<String> tokenizeWindowsCommand(String commandLine) {
        List<String> tokens = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(commandLine);
        while (tokenizer.hasMoreTokens()) {
            tokens.add(tokenizer.nextToken());
        }
        return tokens;
    }

    /**
     * 启动进程，读取输出并在结束后回收进程资源
     *
     * @param builder       进程构建器
     * @param summary       脱敏后的命令摘要
     * @param timeout       等待进程退出的超时时间
     * @param lineConcat    是否按行拼接输出
     * @param separateError 是否单独读取标准错误
     * @return 命令执行结果
     * @throws IOException   启动失败、等待超时、被中断或读取输出失败
     */
    private static CommandResult execute(ProcessBuilder builder,
        String summary,
        Duration timeout,
        boolean lineConcat,
        boolean separateError) throws IOException {
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IOException("命令启动失败 [" + summary + "]", e);
        }
        CompletableFuture<String> outFuture = null;
        CompletableFuture<String> errFuture = null;
        try {
            closeQuietly(process.getOutputStream());
            outFuture = readStreamAsync(process.getInputStream(), lineConcat);
            if (separateError) {
                errFuture = readStreamAsync(process.getErrorStream(), lineConcat);
            }
            waitForProcess(process, summary, timeout);
            String output = awaitStreamOutput(outFuture, process.getInputStream(), summary);
            String error =
                errFuture == null ? "" : awaitStreamOutput(errFuture, process.getErrorStream(),
                    summary);
            return new CommandResult(process.exitValue(), output, error);
        } finally {
            destroyProcessTree(process);
            closeQuietly(process.getInputStream());
            closeQuietly(process.getErrorStream());
            cancelQuietly(outFuture);
            cancelQuietly(errFuture);
        }
    }

    /**
     * 等待进程退出，超时或中断时强制销毁进程树
     *
     * @param process 进程
     * @param summary 脱敏后的命令摘要
     * @param timeout 超时时间
     * @throws IOException 等待超时或被中断
     */
    private static void waitForProcess(Process process, String summary, Duration timeout)
        throws IOException {
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                destroyProcessTree(process);
                throw new IOException("命令执行超时 [" + summary + "]");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            throw new IOException("命令执行被中断 [" + summary + "]", e);
        }
    }

    /**
     * 异步读取进程输出流
     *
     * @param in         输出流
     * @param lineConcat 是否按行拼接输出
     * @return 输出内容的异步结果
     */
    private static CompletableFuture<String> readStreamAsync(InputStream in, boolean lineConcat) {
        Function<InputStream, String> reader = lineConcat ? ExecCmdUtil::readProcessLines
            : ExecCmdUtil::readProcess;
        return CompletableFuture.supplyAsync(() -> reader.apply(in), VIRTUAL_EXECUTOR);
    }

    /**
     * 限时等待异步输出读取完成
     *
     * @param future      输出读取异步结果
     * @param stream      输出流
     * @param summary     脱敏后的命令摘要
     * @return 输出内容
     * @throws IOException 等待超时或被中断
     */
    private static String awaitStreamOutput(CompletableFuture<String> future,
        InputStream stream,
        String summary) throws IOException {
        try {
            return future.get(STREAM_DRAIN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeQuietly(stream);
            future.cancel(true);
            throw new IOException("读取命令输出被中断 [" + summary + "]", e);
        } catch (TimeoutException e) {
            closeQuietly(stream);
            future.cancel(true);
            throw new IOException("读取命令输出超时 [" + summary + "]", e);
        } catch (ExecutionException e) {
            LOGGER.warn("读取命令输出异常: {}", e.getCause() == null ? "" : e.getCause().getMessage());
            return "";
        }
    }

    /**
     * 强制销毁进程及其子进程
     *
     * @param process 进程
     */
    private static void destroyProcessTree(Process process) {
        if (process == null) {
            return;
        }
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            process.descendants().forEach(descendants::add);
        } catch (UnsupportedOperationException ignored) {
            // 部分受限运行时不支持枚举子进程
        }
        descendants.forEach(ProcessHandle::destroyForcibly);
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    /**
     * 取消未完成的异步任务
     *
     * @param future 异步任务
     */
    private static void cancelQuietly(CompletableFuture<String> future) {
        if (future != null && !future.isDone()) {
            future.cancel(true);
        }
    }

    /**
     * 静默关闭输出流
     *
     * @param out 输出流
     */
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

    /**
     * 静默关闭输入流
     *
     * @param in 输入流
     */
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
     * 读取进程输出并按平台编码解码，保留原始换行
     *
     * <p>输出总长度不超过 {@value #MAX_OUTPUT_CHARS} 个字符（含截断标记），超出部分继续读取丢弃以避免阻塞子进程。</p>
     *
     * @param in 输入流
     * @return 解码后的输出，读取失败返回空字符串
     */
    private static String readProcess(InputStream in) {
        try (Reader reader = new InputStreamReader(in, consoleCharset())) {
            StringBuilder sb = new StringBuilder();
            boolean truncated = false;
            char[] buffer = new char[4096];
            int length;
            while ((length = reader.read(buffer)) != -1) {
                int remaining = MAX_OUTPUT_CHARS - sb.length();
                if (remaining > 0) {
                    int appendLength = Math.min(length, remaining);
                    sb.append(buffer, 0, appendLength);
                    truncated |= appendLength < length;
                } else {
                    truncated = true;
                }
            }
            return finishOutput(sb, truncated);
        } catch (IOException e) {
            LOGGER.debug("读取进程输出异常: {}", e.getMessage());
            return "";
        }
    }

    /**
     * 读取进程输出并按行拼接（去掉 CR/LF，不保留换行），用于兼容旧版 {@link #exec(String...)} 返回格式
     *
     * <p>按固定大小缓冲读取，输出总长度不超过 {@value #MAX_OUTPUT_CHARS} 个字符（含截断标记），
     * 超出部分继续读取丢弃以避免阻塞子进程。</p>
     *
     * @param in 输入流
     * @return 逐行拼接后的输出，读取失败返回空字符串
     */
    private static String readProcessLines(InputStream in) {
        try (Reader reader = new InputStreamReader(in, consoleCharset())) {
            StringBuilder sb = new StringBuilder();
            boolean truncated = false;
            char[] buffer = new char[4096];
            int length;
            while ((length = reader.read(buffer)) != -1) {
                for (int i = 0; i < length; i++) {
                    char ch = buffer[i];
                    if (ch != '\r' && ch != '\n') {
                        if (sb.length() < MAX_OUTPUT_CHARS) {
                            sb.append(ch);
                        } else {
                            truncated = true;
                        }
                    }
                }
            }
            return finishOutput(sb, truncated);
        } catch (IOException e) {
            LOGGER.debug("读取进程输出异常: {}", e.getMessage());
            return "";
        }
    }

    /**
     * 按截断状态追加截断标记并控制总长度
     *
     * @param sb        输出内容
     * @param truncated 是否发生截断
     * @return 最终输出内容
     */
    private static String finishOutput(StringBuilder sb, boolean truncated) {
        if (!truncated) {
            return sb.toString();
        }
        int limit = MAX_OUTPUT_CHARS - OUTPUT_TRUNCATED_MARKER.length();
        if (sb.length() > limit) {
            sb.setLength(limit);
        }
        sb.append(OUTPUT_TRUNCATED_MARKER);
        return sb.toString();
    }

    /**
     * 控制台输出字符集：优先使用操作系统原生编码（如中文 Windows 的 GBK），否则回退 JVM 默认编码
     *
     * @return 控制台输出字符集
     */
    private static Charset consoleCharset() {
        String nativeEncoding = System.getProperty("native.encoding");
        if (nativeEncoding != null && !nativeEncoding.isBlank()) {
            try {
                return Charset.forName(nativeEncoding);
            } catch (IllegalCharsetNameException | UnsupportedCharsetException ignored) {
                // 非法编码名时回退默认字符集
            }
        }
        return Charset.defaultCharset();
    }

    /**
     * 生成用于异常信息的命令摘要，敏感选项与键值对的值以 {@code ***} 脱敏且不包含环境变量
     *
     * @param command 命令及参数列表
     * @return 脱敏后的命令摘要
     */
    private static String summarizeCommand(List<String> command) {
        if (command == null || command.isEmpty()) {
            return "";
        }
        String executable = command.get(0);
        StringBuilder summary = new StringBuilder();
        boolean redactNext = false;
        for (String argument : command) {
            if (!summary.isEmpty()) {
                summary.append(' ');
            }
            if (redactNext) {
                summary.append("***");
                redactNext = false;
            } else {
                boolean[] pending = {false};
                summary.append(sanitizeArgument(argument, executable, pending));
                redactNext = pending[0];
            }
        }
        return summary.toString();
    }

    /**
     * 脱敏单个命令参数并截断过长内容
     *
     * @param argument      原始参数
     * @param executable    可执行文件名
     * @param pendingRedact 是否需要脱敏下一个参数的标记
     * @return 脱敏后的参数摘要
     */
    private static String sanitizeArgument(String argument, String executable,
        boolean[] pendingRedact) {
        if (argument == null) {
            return "";
        }
        String inline = sanitizeInlineKeyValue(argument);
        if (inline != null) {
            return truncateArgument(inline);
        }
        StringBuilder result = new StringBuilder();
        Matcher matcher = ARGUMENT_TOKEN_PATTERN.matcher(argument);
        boolean redactRest = false;
        while (!redactRest && matcher.find()) {
            redactRest = appendSanitizedToken(result, matcher.group(), executable, pendingRedact);
        }
        return truncateArgument(result.toString());
    }

    /**
     * 追加脱敏后的参数片段，并标记敏感选项后的下一个参数需脱敏
     *
     * @param result        摘要缓冲区
     * @param token         参数片段
     * @param executable    可执行文件名
     * @param pendingRedact 是否需要脱敏下一个参数的标记
     * @return 后续片段是否仍需整体脱敏
     */
    private static boolean appendSanitizedToken(StringBuilder result,
        String token,
        String executable,
        boolean[] pendingRedact) {
        if (isDelimiterToken(token)) {
            result.append(token);
            return false;
        }
        if (pendingRedact[0]) {
            result.append("***");
            pendingRedact[0] = false;
            return false;
        }
        if (isAttachedPasswordShortOption(token, executable)) {
            result.append("-p***");
            return false;
        }
        if (isSensitiveOption(token, executable)) {
            result.append(token);
            pendingRedact[0] = true;
            return false;
        }
        result.append(sanitizeToken(token));
        return hasTrailingSensitiveSeparator(token);
    }

    /**
     * 截断超过最大长度的参数摘要
     *
     * @param argument 参数摘要
     * @return 截断后的参数摘要
     */
    private static String truncateArgument(String argument) {
        if (argument.length() > MAX_ARGUMENT_LENGTH) {
            return argument.substring(0, MAX_ARGUMENT_LENGTH) + "...";
        }
        return argument;
    }

    /**
     * 脱敏键值形式参数中的敏感值
     *
     * @param argument 原始参数
     * @return 脱敏后的参数；非敏感键值对时为 {@code null}
     */
    private static String sanitizeInlineKeyValue(String argument) {
        int separatorIndex = inlineSeparatorIndex(argument);
        if (separatorIndex < 0) {
            return null;
        }
        String key = argument.substring(0, separatorIndex);
        String value = argument.substring(separatorIndex + 1).trim();
        if (isNonSecretReference(key, value)) {
            return null;
        }
        String redacted = separatorIndex + 1 < argument.length()
            && Character.isWhitespace(argument.charAt(separatorIndex + 1)) ? " ***" : "***";
        return key + argument.charAt(separatorIndex) + redacted;
    }

    /**
     * 提取键值形式参数中的敏感值
     *
     * @param argument 原始参数
     * @return 敏感值；非敏感键值对时为 {@code null}
     */
    private static String extractInlineSecretValue(String argument) {
        int separatorIndex = inlineSeparatorIndex(argument);
        if (separatorIndex < 0) {
            return null;
        }
        String key = argument.substring(0, separatorIndex);
        String value = argument.substring(separatorIndex + 1).trim();
        if (isNonSecretReference(key, value) || value.isEmpty()) {
            return null;
        }
        return value;
    }

    /**
     * 查找敏感键值对的键值分隔符位置
     *
     * @param argument 原始参数
     * @return 分隔符下标；无敏感键值对时为 -1
     */
    private static int inlineSeparatorIndex(String argument) {
        if (argument == null || argument.isEmpty() || argument.indexOf("://") >= 0) {
            return -1;
        }
        int colonIndex = argument.indexOf(':');
        int equalsIndex = argument.indexOf('=');
        int separatorIndex;
        if (colonIndex < 0) {
            separatorIndex = equalsIndex;
        } else if (equalsIndex < 0) {
            separatorIndex = colonIndex;
        } else {
            separatorIndex = Math.min(colonIndex, equalsIndex);
        }
        if (separatorIndex <= 0) {
            return -1;
        }
        String key = argument.substring(0, separatorIndex);
        if (!isSimpleKey(key) || !isSensitiveKey(key)) {
            return -1;
        }
        return separatorIndex;
    }

    /**
     * 判断参数是否包含 URL 协议头
     *
     * @param token 参数
     * @return 是否包含协议头
     */
    private static boolean hasScheme(String token) {
        return token.contains("://") && !token.startsWith("://");
    }

    /**
     * 脱敏单个参数（含键值对与 URL）中的敏感值
     *
     * @param token 参数
     * @return 脱敏后的参数
     */
    private static String sanitizeToken(String token) {
        if (hasScheme(token)) {
            return sanitizeUrl(token);
        }
        int equalsIndex = token.indexOf('=');
        if (equalsIndex > 0) {
            String key = token.substring(0, equalsIndex);
            String value = token.substring(equalsIndex + 1);
            if (isSensitiveKey(key) && !isNonSecretReference(key, value)) {
                return key + "=***";
            }
        }
        int colonIndex = token.indexOf(':');
        if (colonIndex > 0) {
            String key = token.substring(0, colonIndex);
            String value = token.substring(colonIndex + 1);
            if (isSimpleKey(key) && isSensitiveKey(key) && !isNonSecretReference(key, value)) {
                return key + ":***";
            }
        }
        return token;
    }

    /**
     * 脱敏 URL 中的用户信息与敏感查询参数
     *
     * @param url URL 字符串
     * @return 脱敏后的 URL
     */
    private static String sanitizeUrl(String url) {
        String result = redactUrlUserInfo(url);
        Matcher matcher = URL_QUERY_PARAM_PATTERN.matcher(result);
        StringBuilder sanitized = new StringBuilder();
        while (matcher.find()) {
            String replacement = matcher.group(1) + matcher.group(2) + "="
                + (isSensitiveKey(matcher.group(2)) ? "***" : matcher.group(3));
            matcher.appendReplacement(sanitized, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sanitized);
        return sanitized.toString();
    }

    /**
     * 脱敏 URL 中授权段的用户信息
     *
     * @param url URL 字符串
     * @return 脱敏后的 URL
     */
    private static String redactUrlUserInfo(String url) {
        int schemeIndex = url.indexOf("://");
        if (schemeIndex < 0) {
            return url;
        }
        int authorityStart = schemeIndex + 3;
        int authorityEnd = urlAuthorityEnd(url, authorityStart);
        int atIndex = url.lastIndexOf('@', authorityEnd - 1);
        int colonIndex = url.indexOf(':', authorityStart);
        if (atIndex < authorityStart || colonIndex < authorityStart || colonIndex >= atIndex) {
            return url;
        }
        return url.substring(0, colonIndex + 1) + "***" + url.substring(atIndex);
    }

    /**
     * 查找 URL 授权段结束位置
     *
     * @param url            URL 字符串
     * @param authorityStart 授权段起始下标
     * @return 授权段结束下标
     */
    private static int urlAuthorityEnd(String url, int authorityStart) {
        int index = authorityStart;
        while (index < url.length()) {
            char ch = url.charAt(index);
            if (ch == '/' || ch == '?' || ch == '#') {
                return index;
            }
            index++;
        }
        return url.length();
    }

    /**
     * 判断参数片段是否为分隔符
     *
     * @param token 参数片段
     * @return 是否为分隔符
     */
    private static boolean isDelimiterToken(String token) {
        char first = token.charAt(0);
        return Character.isWhitespace(first) || first == '&' || first == ';' || first == ',';
    }

    /**
     * 判断选项参数是否为敏感选项
     *
     * @param token      参数片段
     * @param executable 可执行文件名
     * @return 是否为敏感选项
     */
    private static boolean isSensitiveOption(String token, String executable) {
        if (token == null || !token.startsWith("-") || token.indexOf(':') >= 0
            || token.indexOf('=') >= 0) {
            return false;
        }
        if ("-p".equals(token.toLowerCase(Locale.ROOT))) {
            return isPasswordShortOptionExecutable(executable);
        }
        return isSensitiveKey(token);
    }

    /**
     * 判断可执行文件是否支持 {@code -p} 密码短选项
     *
     * @param executable 可执行文件名
     * @return 是否支持 {@code -p} 短选项
     */
    private static boolean isPasswordShortOptionExecutable(String executable) {
        if (executable == null) {
            return false;
        }
        int slashIndex = Math.max(executable.lastIndexOf('/'), executable.lastIndexOf('\\'));
        String name = executable.substring(slashIndex + 1).toLowerCase(Locale.ROOT);
        if (name.endsWith(".exe")) {
            name = name.substring(0, name.length() - 4);
        }
        return PASSWORD_SHORT_OPTION_EXECUTABLES.contains(name);
    }

    /**
     * 判断参数是否为紧贴密码值的 {@code -p} 短选项
     *
     * @param token      参数
     * @param executable 可执行文件名
     * @return 是否为紧贴密码值的 {@code -p} 选项
     */
    private static boolean isAttachedPasswordShortOption(String token, String executable) {
        return token.length() > 2 && token.regionMatches(true, 0, "-p", 0, 2)
            && isPasswordShortOptionExecutable(executable);
    }

    /**
     * 判断参数是否为以敏感键结尾并跟分隔符的选项（敏感值位于下一参数）
     *
     * @param token 参数
     * @return 是否为待脱敏的敏感键前缀
     */
    private static boolean hasTrailingSensitiveSeparator(String token) {
        int length = token.length();
        if (length < 2) {
            return false;
        }
        char last = token.charAt(length - 1);
        if (last != ':' && last != '=') {
            return false;
        }
        String key = token.substring(0, length - 1);
        return isSimpleKey(key) && isSensitiveKey(key) && !isNonSecretReference(key, "");
    }

    /**
     * 判断字符串是否为不含路径分隔符与空白的键名
     *
     * @param key 键名
     * @return 是否为简单键名
     */
    private static boolean isSimpleKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch == '/' || ch == '\\' || Character.isWhitespace(ch)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断选项值是否为环境变量或文件引用等非字面量敏感值
     *
     * @param key   键名
     * @param value 值
     * @return 是否为非敏感引用
     */
    private static boolean isNonSecretReference(String key, String value) {
        return key.startsWith("-")
            && NON_SECRET_REFERENCES.contains(value.toLowerCase(Locale.ROOT));
    }

    /**
     * 判断键名是否包含密码、令牌等敏感词
     *
     * @param key 键名
     * @return 是否为敏感键
     */
    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "")
            .replace(".", "");
        return normalized.contains("pass") || normalized.contains("pwd")
            || normalized.contains("secret") || normalized.contains("token")
            || normalized.contains("credential") || normalized.contains("authorization")
            || normalized.endsWith("key");
    }

    /**
     * 收集需要从异常信息中脱敏的敏感值：附带环境变量中的敏感项与命令行敏感选项、键值对的取值
     *
     * @param command     命令及参数列表
     * @param environment 附带环境变量，可为 null
     * @return 按长度降序排列的敏感值列表
     */
    private static List<String> collectSensitiveValues(List<String> command,
        Map<String, String> environment) {
        Set<String> values = new LinkedHashSet<>();
        collectEnvironmentSecrets(environment, values);
        if (command != null && !command.isEmpty()) {
            String executable = command.get(0);
            boolean redactNext = false;
            for (String argument : command) {
                if (redactNext) {
                    addSecretValue(argument, values);
                    redactNext = false;
                } else {
                    boolean[] pending = {false};
                    collectArgumentSecrets(argument, executable, values, pending);
                    redactNext = pending[0];
                }
            }
        }
        List<String> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.comparingInt(String::length).reversed());
        return sorted;
    }

    /**
     * 收集环境变量中的敏感值
     *
     * @param environment 环境变量
     * @param values      敏感值集合
     */
    private static void collectEnvironmentSecrets(Map<String, String> environment,
        Set<String> values) {
        if (environment == null) {
            return;
        }
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            if (isSensitiveKey(entry.getKey())) {
                addNonEmpty(entry.getValue(), values);
            }
        }
    }

    /**
     * 收集单个参数中的敏感值
     *
     * @param argument      原始参数
     * @param executable    可执行文件名
     * @param values        敏感值集合
     * @param pendingRedact 是否需要收集下一个参数的标记
     */
    private static void collectArgumentSecrets(String argument,
        String executable,
        Set<String> values,
        boolean[] pendingRedact) {
        if (argument == null || argument.isEmpty()) {
            return;
        }
        String inlineSecret = extractInlineSecretValue(argument);
        if (inlineSecret != null) {
            addNonEmpty(inlineSecret, values);
            return;
        }
        Matcher matcher = ARGUMENT_TOKEN_PATTERN.matcher(argument);
        boolean finished = false;
        while (!finished && matcher.find()) {
            String token = matcher.group();
            if (!isDelimiterToken(token)) {
                finished = collectTokenSecret(token, argument, matcher.end(), executable, values,
                    pendingRedact);
            }
        }
    }

    /**
     * 收集单个参数片段中的敏感值
     *
     * @param token         参数片段
     * @param argument      完整参数
     * @param tokenEnd      片段结束下标
     * @param executable    可执行文件名
     * @param values        敏感值集合
     * @param pendingRedact 是否需要收集下一个参数的标记
     * @return 是否已消费剩余参数
     */
    private static boolean collectTokenSecret(String token,
        String argument,
        int tokenEnd,
        String executable,
        Set<String> values,
        boolean[] pendingRedact) {
        if (pendingRedact[0]) {
            addSecretValue(token, values);
            pendingRedact[0] = false;
        } else if (isAttachedPasswordShortOption(token, executable)) {
            addNonEmpty(token.substring(2), values);
        } else if (isSensitiveOption(token, executable)) {
            pendingRedact[0] = true;
        } else if (hasTrailingSensitiveSeparator(token)) {
            addNonEmpty(argument.substring(tokenEnd).trim(), values);
            return true;
        } else {
            addExtractedSecrets(token, values);
        }
        return false;
    }

    /**
     * 添加敏感值并继续提取其中的敏感键值对
     *
     * @param value  待添加值
     * @param values 敏感值集合
     */
    private static void addSecretValue(String value, Set<String> values) {
        if (value == null || value.isEmpty()) {
            return;
        }
        values.add(value);
        String inline = extractInlineSecretValue(value);
        if (inline != null) {
            addNonEmpty(inline, values);
        } else {
            addExtractedSecrets(value, values);
        }
    }

    /**
     * 从参数片段中提取并添加敏感值
     *
     * @param token  参数片段
     * @param values 敏感值集合
     */
    private static void addExtractedSecrets(String token, Set<String> values) {
        if (hasScheme(token)) {
            collectUrlSecrets(token, values);
            return;
        }
        addNonEmpty(extractSensitiveValue(token), values);
    }

    /**
     * 收集 URL 用户信息与查询参数中的敏感值
     *
     * @param url    URL 字符串
     * @param values 敏感值集合
     */
    private static void collectUrlSecrets(String url, Set<String> values) {
        int schemeIndex = url.indexOf("://");
        if (schemeIndex >= 0) {
            int authorityStart = schemeIndex + 3;
            int authorityEnd = urlAuthorityEnd(url, authorityStart);
            int atIndex = url.lastIndexOf('@', authorityEnd - 1);
            int colonIndex = url.indexOf(':', authorityStart);
            if (atIndex >= authorityStart && colonIndex >= authorityStart
                && colonIndex < atIndex) {
                addNonEmpty(url.substring(colonIndex + 1, atIndex), values);
            }
        }
        Matcher matcher = URL_QUERY_PARAM_PATTERN.matcher(url);
        while (matcher.find()) {
            if (isSensitiveKey(matcher.group(2))) {
                addNonEmpty(matcher.group(3), values);
            }
        }
    }

    /**
     * 添加非空值到集合
     *
     * @param value  待添加值
     * @param values 目标集合
     */
    private static void addNonEmpty(String value, Set<String> values) {
        if (value != null && !value.isEmpty()) {
            values.add(value);
        }
    }

    /**
     * 从键值对参数中提取敏感值
     *
     * @param token 参数
     * @return 敏感值；非敏感键值对时为 {@code null}
     */
    private static String extractSensitiveValue(String token) {
        if (token == null || token.isEmpty() || token.indexOf("://") >= 0) {
            return null;
        }
        int equalsIndex = token.indexOf('=');
        if (equalsIndex > 0) {
            String key = token.substring(0, equalsIndex);
            String value = token.substring(equalsIndex + 1);
            if (isSensitiveKey(key) && !isNonSecretReference(key, value)) {
                return value;
            }
        }
        int colonIndex = token.indexOf(':');
        if (colonIndex > 0) {
            String key = token.substring(0, colonIndex);
            String value = token.substring(colonIndex + 1);
            if (isSimpleKey(key) && isSensitiveKey(key) && !isNonSecretReference(key, value)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 将文本中的敏感值替换为脱敏标记
     *
     * @param text    原始文本
     * @param secrets 敏感值集合
     * @return 脱敏后的文本
     */
    private static String redactSecrets(String text, Collection<String> secrets) {
        String result = text == null ? "" : text;
        if (secrets == null || secrets.isEmpty()) {
            return result;
        }
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                result = redactSecret(result, secret);
            }
        }
        return result;
    }

    /**
     * 将单个敏感值替换为脱敏标记，短值按字符边界匹配
     *
     * @param text   文本
     * @param secret 敏感值
     * @return 脱敏后的文本
     */
    private static String redactSecret(String text, String secret) {
        if (secret.length() >= MIN_SUBSTRING_REDACT_LENGTH) {
            return text.replace(secret, "***");
        }
        Pattern pattern = Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(secret)
            + "(?![A-Za-z0-9])");
        return pattern.matcher(text).replaceAll("***");
    }

    /**
     * 脱敏并截断命令失败输出
     *
     * @param output  原始输出
     * @param secrets 敏感值集合
     * @return 脱敏截断后的输出
     */
    private static String summarizeFailureOutput(String output, Collection<String> secrets) {
        String redacted = redactSecrets(output, secrets);
        if (redacted.length() <= MAX_EXCEPTION_OUTPUT_CHARS) {
            return redacted;
        }
        int limit = MAX_EXCEPTION_OUTPUT_CHARS - OUTPUT_TRUNCATED_MARKER.length();
        return redacted.substring(0, limit) + OUTPUT_TRUNCATED_MARKER;
    }

    /**
     * 判断当前操作系统是否为 Windows
     *
     * @return 是否为 Windows
     */
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
    }

    /**
     * 命令执行结果
     *
     * @param exitCode 退出码
     * @param stdout   标准输出
     * @param stderr   标准错误
     */
    private record CommandResult(int exitCode, String stdout, String stderr) {
    }
}
