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

package top.continew.starter.data.util;

import cn.hutool.core.text.CharSequenceUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * SQL 注入验证工具类
 *
 * @author hubin（<a href="https://github.com/baomidou/mybatis-plus">MyBatis Plus</a>）
 * @author zhoujf（<a href="https://github.com/jeecgboot/JeecgBoot">JeecgBoot</a>）
 * @author Charles7c
 * @since 2.5.2
 */
// SQL 注入检测正则需尽可能全面覆盖各类攻击特征（源自 MyBatis-Plus/JeecgBoot），
// 其复杂度与回溯是安全性与召回率的有意取舍，不可为简化规则而削弱检测能力
@SuppressWarnings({"java:S5843", "java:S8786"})
public class SqlInjectionUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(SqlInjectionUtils.class);

    /**
     * SQL语法检查正则：符合两个关键字（有先后顺序）才算匹配
     */
    private static final Pattern SQL_SYNTAX_PATTERN = Pattern
        .compile(
            "(insert|delete|update|select|create|drop|truncate|grant|alter|deny|revoke|call|execute|exec|declare|show|rename|set)"
                + "\\s+.*(into|from|set|where|table|database|view|index|on|cursor|procedure|trigger|for|password|union|and|or)"
                + "|(select\\s*\\*\\s*from\\s+)|(and|or)\\s+.*",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * 使用'、;或注释截断SQL检查正则
     */
    private static final Pattern SQL_COMMENT_PATTERN = Pattern
        .compile("'.*(or|union|--|#|/\\*|;)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * SQL 语法关键字
     */
    private static final String SQL_SYNTAX_KEYWORD =
        "and |exec |performance_schema|information_schema|extractvalue|updatexml|"
            + "geohash|gtid_subset|gtid_subtract|insert |select |delete |update |drop |"
            + "count |chr |mid |master |truncate |declare |;|or |"
            + "+|--";

    private static final String[] SQL_SYNTAX_KEYWORDS = SQL_SYNTAX_KEYWORD.split("\\|");

    /**
     * char 关键字匹配正则：整词匹配，避免命中 varchar、character 等标识符
     */
    private static final String CHAR_SYNTAX_KEYWORD = "\\bchar\\b";

    private static final Pattern CHAR_SYNTAX_KEYWORD_PATTERN = Pattern
        .compile(CHAR_SYNTAX_KEYWORD);

    /**
     * SQL 函数检查正则
     */
    private static final String[] SQL_FUNCTION_REGEXES =
        {"chr\\s*\\(", "mid\\s*\\(", "\\bchar\\s*\\(", "sleep\\s*\\(", "user\\s*\\(",
            "show\\s+tables", "show\\s+databases"};

    private static final Pattern[] SQL_FUNCTION_PATTERNS = Arrays.stream(SQL_FUNCTION_REGEXES)
        .map(regex -> Pattern.compile(regex, Pattern.DOTALL))
        .toArray(Pattern[]::new);

    private static final String MESSAGE_TEMPLATE = "SQL 注入检查: 检查值=>{}<=存在 SQL 注入关键字, 关键字=>{}<=";

    /**
     * 禁止实例化（工具类）
     */
    private SqlInjectionUtils() {
    }

    /**
     * 检查参数是否存在 SQL 注入
     *
     * @param value 检查参数
     * @return true：存在；false：不存在
     */
    public static boolean check(String value) {
        return check(value, null);
    }

    /**
     * 检查参数是否存在 SQL 注入
     *
     * @param value         检查参数
     * @param customKeyword 自定义关键字
     * @return true：存在；false：不存在
     */
    public static boolean check(String value, String customKeyword) {
        if (CharSequenceUtil.isBlank(value)) {
            return false;
        }
        // 处理是否包含 SQL 注释字符 || 检查是否包含 SQL 注入敏感字符
        if (SQL_COMMENT_PATTERN.matcher(value).find() || SQL_SYNTAX_PATTERN.matcher(value).find()) {
            LOGGER.warn("SQL 注入检查: 检查值=>{}<=存在 SQL 注释字符或 SQL 注入敏感字符", value);
            return true;
        }
        // 转换成小写再进行比较
        value = value.toLowerCase(Locale.ROOT).trim();
        // 检查是否包含 SQL 语法关键字
        if (checkKeyword(value, SQL_SYNTAX_KEYWORDS) || checkCharKeyword(value)) {
            return true;
        }
        // 检查是否包含自定义关键字
        if (CharSequenceUtil.isNotBlank(customKeyword)
            && checkKeyword(value, customKeyword.toLowerCase(Locale.ROOT).split("\\|"))) {
            return true;
        }
        // 检查是否包含 SQL 注入敏感函数
        for (int i = 0; i < SQL_FUNCTION_PATTERNS.length; i++) {
            if (SQL_FUNCTION_PATTERNS[i].matcher(value).find()) {
                String regex = SQL_FUNCTION_REGEXES[i];
                LOGGER.warn(MESSAGE_TEMPLATE, value, regex);
                return true;
            }
        }
        return false;
    }

    /**
     * 检查参数是否存在关键字
     *
     * @param value    检查参数
     * @param keywords 关键字列表
     * @return true：存在；false：不存在
     */
    private static boolean checkKeyword(String value, String[] keywords) {
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isEmpty() && value.contains(keyword)) {
                LOGGER.warn(MESSAGE_TEMPLATE, value, keyword);
                return true;
            }
        }
        return false;
    }

    /**
     * 检查参数是否包含整词 char 关键字
     *
     * @param value 检查参数
     * @return true：存在；false：不存在
     */
    private static boolean checkCharKeyword(String value) {
        if (CHAR_SYNTAX_KEYWORD_PATTERN.matcher(value).find()) {
            LOGGER.warn(MESSAGE_TEMPLATE, value, CHAR_SYNTAX_KEYWORD);
            return true;
        }
        return false;
    }
}
