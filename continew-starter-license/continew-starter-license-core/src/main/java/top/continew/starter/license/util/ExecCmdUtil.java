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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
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

    private static final int TOKEN_LENGTH = 168;

    private static final char[] TOKEN_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            .toCharArray();

    private static final Set<String> SENSITIVE_OPTIONS = Set.of("-storepass", "-keypass",
        "-password", "--password", "-passwd", "--passwd", "-pass", "--pass", "-passin",
        "-passout", "-p", "-token", "--token", "-secret", "--secret", "-apikey", "--apikey",
        "-api-key", "--api-key");

    private static final Set<String> NON_SECRET_REFERENCES = Set.of("env", "file", "stdin",
        "stdout");

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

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
     * 不因非 0 退出码抛出异常，最长等待 30 秒。单路输出最多保留 1 MiB 字符，超出时丢弃后续内容并追加截断标记；
     * 异常信息中的命令摘要按敏感选项与键名脱敏并截断至 120 字符。该入口不防注入，不得传入密码、令牌或不可信输入，
     * 此类场景请使用 {@link #execCommand(List, Map)} 并通过环境变量传递敏感值。</p>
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
    public static String create3rdSessionToken() throws IOException {
        StringBuilder token = new StringBuilder(TOKEN_LENGTH);
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            token.append(TOKEN_ALPHABET[SECURE_RANDOM.nextInt(TOKEN_ALPHABET.length)]);
        }
        return token.toString();
    }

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

    private static List<String> tokenizeWindowsCommand(String commandLine) {
        List<String> tokens = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(commandLine);
        while (tokenizer.hasMoreTokens()) {
            tokens.add(tokenizer.nextToken());
        }
        return tokens;
    }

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

    private static CompletableFuture<String> readStreamAsync(InputStream in, boolean lineConcat) {
        Function<InputStream, String> reader = lineConcat ? ExecCmdUtil::readProcessLines
            : ExecCmdUtil::readProcess;
        return CompletableFuture.supplyAsync(() -> reader.apply(in), VIRTUAL_EXECUTOR);
    }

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

    private static void cancelQuietly(CompletableFuture<String> future) {
        if (future != null && !future.isDone()) {
            future.cancel(true);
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
     * 读取进程输出并按平台编码解码，保留原始换行
     *
     * <p>最多保留 {@value #MAX_OUTPUT_CHARS} 个字符，超出部分继续读取丢弃以避免阻塞子进程，并追加截断标记。</p>
     *
     * @param in 输入流
     * @return 解码后的输出，读取失败返回空字符串
     */
    private static String readProcess(InputStream in) {
        try (BufferedReader reader =
            new BufferedReader(new InputStreamReader(in, consoleCharset()))) {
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
            if (truncated) {
                sb.append(OUTPUT_TRUNCATED_MARKER);
            }
            return sb.toString();
        } catch (IOException e) {
            LOGGER.debug("读取进程输出异常: {}", e.getMessage());
            return "";
        }
    }

    /**
     * 读取进程输出并按行拼接（不保留换行），用于兼容旧版 {@link #exec(String...)} 返回格式
     *
     * <p>最多保留 {@value #MAX_OUTPUT_CHARS} 个字符，超出部分继续读取丢弃以避免阻塞子进程，并追加截断标记。</p>
     *
     * @param in 输入流
     * @return 逐行拼接后的输出，读取失败返回空字符串
     */
    private static String readProcessLines(InputStream in) {
        try (BufferedReader reader =
            new BufferedReader(new InputStreamReader(in, consoleCharset()))) {
            StringBuilder sb = new StringBuilder();
            boolean truncated = false;
            String line;
            while ((line = reader.readLine()) != null) {
                int remaining = MAX_OUTPUT_CHARS - sb.length();
                if (remaining <= 0) {
                    truncated = true;
                    continue;
                }
                if (line.length() <= remaining) {
                    sb.append(line);
                } else {
                    sb.append(line, 0, remaining);
                    truncated = true;
                }
            }
            if (truncated) {
                sb.append(OUTPUT_TRUNCATED_MARKER);
            }
            return sb.toString();
        } catch (IOException e) {
            LOGGER.debug("读取进程输出异常: {}", e.getMessage());
            return "";
        }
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
        StringBuilder summary = new StringBuilder();
        boolean redactNext = false;
        for (String argument : command) {
            if (summary.length() > 0) {
                summary.append(' ');
            }
            if (redactNext) {
                summary.append("***");
                redactNext = false;
                continue;
            }
            boolean[] pending = {false};
            summary.append(sanitizeArgument(argument, pending));
            redactNext = pending[0];
        }
        return summary.toString();
    }

    private static String sanitizeArgument(String argument, boolean[] pendingRedact) {
        if (argument == null) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        Matcher matcher = ARGUMENT_TOKEN_PATTERN.matcher(argument);
        while (matcher.find()) {
            String token = matcher.group();
            if (isDelimiterToken(token)) {
                result.append(token);
                continue;
            }
            if (pendingRedact[0]) {
                result.append("***");
                pendingRedact[0] = false;
                continue;
            }
            if (SENSITIVE_OPTIONS.contains(token.toLowerCase(Locale.ROOT))) {
                result.append(token);
                pendingRedact[0] = true;
                continue;
            }
            result.append(sanitizeToken(token));
        }
        if (result.length() > MAX_ARGUMENT_LENGTH) {
            return result.substring(0, MAX_ARGUMENT_LENGTH) + "...";
        }
        return result.toString();
    }

    private static String sanitizeToken(String token) {
        int equalsIndex = token.indexOf('=');
        if (equalsIndex > 0 && isSensitiveKey(token.substring(0, equalsIndex))) {
            return token.substring(0, equalsIndex + 1) + "***";
        }
        if (token.indexOf("://") < 0) {
            int colonIndex = token.indexOf(':');
            if (colonIndex > 0) {
                String key = token.substring(0, colonIndex);
                String value = token.substring(colonIndex + 1);
                if (isSimpleKey(key) && isSensitiveKey(key) && !isNonSecretReference(key,
                    value)) {
                    return key + ":***";
                }
            }
        }
        return token;
    }

    private static boolean isDelimiterToken(String token) {
        char first = token.charAt(0);
        return Character.isWhitespace(first) || first == '&' || first == ';' || first == ',';
    }

    private static boolean isSimpleKey(String key) {
        return key.indexOf('/') < 0 && key.indexOf('\\') < 0;
    }

    private static boolean isNonSecretReference(String key, String value) {
        return key.startsWith("-")
            && NON_SECRET_REFERENCES.contains(value.toLowerCase(Locale.ROOT));
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "")
            .replace(".", "");
        return normalized.contains("pass") || normalized.contains("pwd")
            || normalized.contains("secret") || normalized.contains("token")
            || normalized.contains("credential") || normalized.endsWith("key");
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
        if (environment != null) {
            for (Map.Entry<String, String> entry : environment.entrySet()) {
                if (isSensitiveKey(entry.getKey()) && entry.getValue() != null && !entry
                    .getValue()
                    .isEmpty()) {
                    values.add(entry.getValue());
                }
            }
        }
        if (command != null) {
            boolean redactNext = false;
            for (String argument : command) {
                if (argument == null) {
                    continue;
                }
                if (redactNext) {
                    addSecretValue(argument, values);
                    redactNext = false;
                    continue;
                }
                boolean[] pending = {false};
                collectTokenSecrets(argument, values, pending);
                redactNext = pending[0];
            }
        }
        List<String> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.comparingInt(String::length).reversed());
        return sorted;
    }

    private static void collectTokenSecrets(String argument, Set<String> values,
        boolean[] pendingRedact) {
        Matcher matcher = ARGUMENT_TOKEN_PATTERN.matcher(argument);
        while (matcher.find()) {
            String token = matcher.group();
            if (isDelimiterToken(token)) {
                continue;
            }
            if (pendingRedact[0]) {
                addSecretValue(token, values);
                pendingRedact[0] = false;
                continue;
            }
            if (SENSITIVE_OPTIONS.contains(token.toLowerCase(Locale.ROOT))) {
                pendingRedact[0] = true;
                continue;
            }
            String secret = extractSensitiveValue(token);
            if (secret != null && !secret.isEmpty()) {
                values.add(secret);
            }
        }
    }

    private static void addSecretValue(String value, Set<String> values) {
        if (value == null || value.isEmpty()) {
            return;
        }
        values.add(value);
        String extracted = extractSensitiveValue(value);
        if (extracted != null && !extracted.isEmpty()) {
            values.add(extracted);
        }
    }

    private static String extractSensitiveValue(String token) {
        int equalsIndex = token.indexOf('=');
        if (equalsIndex > 0 && isSensitiveKey(token.substring(0, equalsIndex))) {
            return token.substring(equalsIndex + 1);
        }
        if (token.indexOf("://") < 0) {
            int colonIndex = token.indexOf(':');
            if (colonIndex > 0) {
                String key = token.substring(0, colonIndex);
                String value = token.substring(colonIndex + 1);
                if (isSimpleKey(key) && isSensitiveKey(key) && !isNonSecretReference(key,
                    value)) {
                    return value;
                }
            }
        }
        return null;
    }

    private static String redactSecrets(String text, Collection<String> secrets) {
        String result = text == null ? "" : text;
        if (secrets == null || secrets.isEmpty()) {
            return result;
        }
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                result = result.replace(secret, "***");
            }
        }
        return result;
    }

    private static String summarizeFailureOutput(String output, Collection<String> secrets) {
        String redacted = redactSecrets(output, secrets);
        if (redacted.length() <= MAX_EXCEPTION_OUTPUT_CHARS) {
            return redacted;
        }
        return redacted.substring(0, MAX_EXCEPTION_OUTPUT_CHARS) + OUTPUT_TRUNCATED_MARKER;
    }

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
