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

import cn.hutool.core.text.CharSequenceUtil;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.extension.crud.constant.CrudConstants;

import java.util.regex.Pattern;

/**
 * 导出文件名称工具
 *
 * @author Charles7c
 * @since 3.1.0
 */
public class ExportFileNameUtils {

    /**
     * 文件名称最大长度，超出部分截断，避免响应头超出容器限制
     */
    private static final int MAX_LENGTH = 100;

    /**
     * 非法字符：路径分隔符、Windows 保留字符、参数分隔符分号、控制字符（CR/LF 会破坏响应头解析）
     */
    private static final Pattern ILLEGAL_CHAR_PATTERN =
        Pattern.compile("[\\\\/:*?\"<>|;\\p{Cntrl}]");

    /**
     * 开头的点与空白：开头的点会形成隐藏文件
     */
    private static final Pattern LEADING_EDGE_CHAR_PATTERN = Pattern.compile("^[.\\s]+");

    /**
     * 结尾的点与空白：结尾的点与空格在 Windows 下非法
     */
    private static final Pattern TRAILING_EDGE_CHAR_PATTERN = Pattern.compile("[.\\s]+$");

    /**
     * 禁止实例化（工具类）
     */
    private ExportFileNameUtils() {
    }

    /**
     * 解析导出文件名称
     * <p>
     * 文件名称来自调用方输入，需清洗后才可写入 Content-Disposition；扩展名由 ExcelUtils 统一追加，故此处一并剥离
     *
     * @param fileName 原始文件名称，可为空
     * @return 可用于响应头的文件名称，为空或清洗后无有效字符时返回默认名称
     */
    public static String resolve(String fileName) {
        if (CharSequenceUtil.isBlank(fileName)) {
            return CrudConstants.DEFAULT_EXPORT_FILE_NAME;
        }
        String name = fileName.trim();
        if (CharSequenceUtil.endWithIgnoreCase(name, CrudConstants.EXCEL_FILE_EXTENSION)) {
            name = name.substring(0, name.length() - CrudConstants.EXCEL_FILE_EXTENSION.length());
        }
        name = ILLEGAL_CHAR_PATTERN.matcher(name).replaceAll(StringConstants.UNDERLINE);
        if (name.length() > MAX_LENGTH) {
            name = name.substring(0, MAX_LENGTH);
        }
        name = LEADING_EDGE_CHAR_PATTERN.matcher(name).replaceAll(StringConstants.EMPTY);
        name = TRAILING_EDGE_CHAR_PATTERN.matcher(name).replaceAll(StringConstants.EMPTY);
        return CharSequenceUtil.isBlank(name) ? CrudConstants.DEFAULT_EXPORT_FILE_NAME : name;
    }
}
