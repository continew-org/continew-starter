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

package top.continew.starter.extension.crud.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import top.continew.starter.extension.crud.constant.CrudConstants;

/**
 * 导出文件名称解析测试。
 *
 * <p>
 * 文件名称由调用方传入并直接参与 {@code Content-Disposition} 响应头拼接，此处固化"可安全用于响应头"这一不变量：控制字符与
 * 非法字符不得残留、扩展名不得重复、清洗结果不得为空。
 * </p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class ExportFileNameUtilsTest {

    /**
     * 响应头中不得出现的字符：CR/LF 破坏头部解析，引号与分号破坏参数解析，路径分隔符改写下载目录
     */
    private static final String FORBIDDEN_CHARS = "\r\n\";/\\|:*?<>" + (char) 0;

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   ", "\t"})
    void shouldReturnDefaultWhenFileNameIsBlank(String fileName) {
        assertEquals(CrudConstants.DEFAULT_EXPORT_FILE_NAME, ExportFileNameUtils.resolve(fileName));
    }

    @ParameterizedTest
    @CsvSource({"'用户数据','用户数据'", "' 用户数据 ','用户数据'", "'用户 数据','用户 数据'"})
    void shouldTrimFileNameEdges(String fileName, String expected) {
        assertEquals(expected, ExportFileNameUtils.resolve(fileName));
    }

    @ParameterizedTest
    @ValueSource(strings = {"用户数据.xlsx", "用户数据.XLSX", "用户数据.Xlsx"})
    void shouldStripExcelExtension(String fileName) {
        assertEquals("用户数据", ExportFileNameUtils.resolve(fileName));
    }

    @ParameterizedTest
    @ValueSource(strings = {".xlsx", ".XLSX", "  .xlsx  "})
    void shouldReturnDefaultWhenOnlyExtensionPresent(String fileName) {
        assertEquals(CrudConstants.DEFAULT_EXPORT_FILE_NAME, ExportFileNameUtils.resolve(fileName));
    }

    @ParameterizedTest
    @ValueSource(strings = {"用户\r\n数据", "用户\n数据", "用户\t数据"})
    void shouldRemoveControlCharacters(String fileName) {
        String resolved = ExportFileNameUtils.resolve(fileName);
        assertSafeForResponseHeader(resolved);
        assertTrue(resolved.contains("用户") && resolved.contains("数据"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\"b", "a;b", "a/b", "a\\b", "a|b", "a:b", "a*b", "a?b", "a<b>",
        "../../etc/passwd"})
    void shouldReplaceIllegalCharacters(String fileName) {
        assertSafeForResponseHeader(ExportFileNameUtils.resolve(fileName));
    }

    @Test
    void shouldTruncateWhenFileNameTooLong() {
        assertEquals(100, ExportFileNameUtils.resolve("用".repeat(200)).length());
    }

    @ParameterizedTest
    @ValueSource(strings = {"用户数据.", "用户数据.  ", ".用户数据", ".用户数据.", "..用户数据.."})
    void shouldTrimEdgeDots(String fileName) {
        assertEquals("用户数据", ExportFileNameUtils.resolve(fileName));
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "..", ". .", " . . "})
    void shouldReturnDefaultWhenOnlyEdgeCharsPresent(String fileName) {
        assertEquals(CrudConstants.DEFAULT_EXPORT_FILE_NAME, ExportFileNameUtils.resolve(fileName));
    }

    private void assertSafeForResponseHeader(String fileName) {
        for (char forbidden : FORBIDDEN_CHARS.toCharArray()) {
            assertFalse(fileName.contains(String.valueOf(forbidden)),
                "文件名称不应包含字符 [" + (int) forbidden + "]");
        }
        assertFalse(fileName.isBlank(), "文件名称清洗后不应为空");
    }
}
