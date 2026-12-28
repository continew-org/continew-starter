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

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 测试用命令探针：由测试用例通过本地 java 进程启动，用于校验参数传递、输出、退出码、超时与编码行为
 *
 * @author Charles7c
 * @since 3.1.0
 */
public final class CommandProbe {

    private CommandProbe() {
    }

    /**
     * 探针入口
     *
     * @param args 探针模式参数
     * @throws Exception 执行失败时抛出
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            return;
        }
        switch (args[0]) {
            case "echo-args" -> System.out
                .print(String.join("|", Arrays.copyOfRange(args, 1, args.length)));
            case "env-cmdline" -> {
                String value = System.getenv(args[1]);
                String commandLine = System.getProperty("sun.java.command", "");
                System.out.print((value == null ? "" : value) + '\u0001' + commandLine);
            }
            case "fail" -> {
                System.out.print(args[2]);
                System.err.print(args[3]);
                System.out.flush();
                System.err.flush();
                System.exit(Integer.parseInt(args[1]));
            }
            case "big" -> {
                int lines = Integer.parseInt(args[1]);
                boolean toError = args.length > 2 && "err".equals(args[2]);
                for (int i = 0; i < lines; i++) {
                    if (toError) {
                        System.err.println("line-" + i);
                    } else {
                        System.out.println("line-" + i);
                    }
                }
            }
            case "big-fail" -> {
                int lines = Integer.parseInt(args[1]);
                System.out.print(args[2]);
                for (int i = 0; i < lines; i++) {
                    System.out.println("line-" + i);
                }
                System.out.flush();
                System.exit(3);
            }
            case "sleep" -> {
                if (args.length > 2) {
                    Files.writeString(Path.of(args[2]),
                        String.valueOf(ProcessHandle.current().pid()));
                }
                new CountDownLatch(1).await(Long.parseLong(args[1]), TimeUnit.MILLISECONDS);
            }
            case "spawn-child" -> {
                String javaExecutable = javaExecutable();
                Process child = new ProcessBuilder(javaExecutable, "-cp", System
                    .getProperty("java.class.path"), CommandProbe.class.getName(), "sleep", args[2])
                    .start();
                Files.writeString(Path.of(args[1]), ProcessHandle.current().pid() + "\n" + child
                    .pid() + "\n");
                new CountDownLatch(1).await();
            }
            case "no-newline" -> {
                int bytes = Integer.parseInt(args[1]);
                byte[] chunk = new byte[8192];
                Arrays.fill(chunk, (byte) 'x');
                int remaining = bytes;
                while (remaining > 0) {
                    int length = Math.min(remaining, chunk.length);
                    System.out.write(chunk, 0, length);
                    remaining -= length;
                }
                System.out.flush();
            }
            case "write-bytes" -> {
                System.out.write(args[2].getBytes(Charset.forName(args[1])));
                System.out.flush();
            }
            default -> {
                System.err.print("unknown mode");
                System.exit(2);
            }
        }
    }

    private static String javaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase().contains("windows")
            ? "java.exe" : "java";
        return Paths.get(System.getProperty("java.home"), "bin", executable).toString();
    }
}
