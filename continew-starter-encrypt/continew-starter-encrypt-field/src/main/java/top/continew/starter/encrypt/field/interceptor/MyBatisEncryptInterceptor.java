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

package top.continew.starter.encrypt.field.interceptor;

import cn.hutool.core.text.CharSequenceUtil;
import cn.hutool.core.util.ClassUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.ReflectUtil;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.binding.MapperMethod;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import top.continew.starter.encrypt.field.annotation.FieldEncrypt;
import top.continew.starter.encrypt.field.exception.FieldEncryptException;
import top.continew.starter.encrypt.field.util.EncryptHelper;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 字段加密拦截器
 *
 * <p>写入时对参数中的加密实体拷贝加密，加密结果只作用于落库参数，传入实体保持明文原值，
 * 支持实体、{@code et}/{@code ew}、集合、数组与自定义 {@code @Param} 别名等参数形态；
 * 插入成功后，把 MyBatis-Plus 回填到拷贝实体的主键写回调用方实体。</p>
 *
 * @author Charles7c
 * @author lishuyan
 * @since 1.4.0
 */
@Intercepts({@Signature(type = Executor.class, method = "update", args = {MappedStatement.class,
    Object.class}),
    @Signature(type = Executor.class, method = "query", args = {MappedStatement.class,
        Object.class, RowBounds.class, ResultHandler.class}),
    @Signature(type = Executor.class,
        method = "query",
        args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
            CacheKey.class, BoundSql.class})})
public class MyBatisEncryptInterceptor extends AbstractMyBatisInterceptor implements Interceptor {

    /**
     * Wrapper 参数占位符的固定前缀
     */
    private static final String PARAM_MARKER = "#{ew.paramNameValuePairs.";

    /**
     * 查询条件段中单 token 操作符，NOT 前缀（NOT LIKE、NOT IN）单独识别
     */
    private static final Set<String> SINGLE_OPERATOR_TOKENS =
        Set.of("=", "<>", "!=", ">=", "<=", ">", "<", "LIKE", "IN");

    /**
     * 查询条件段中全部 pairs 占位符键
     */
    private static final Pattern QUERY_PAIRS_KEYS = Pattern
        .compile("#\\{ew\\.paramNameValuePairs\\.(\\w++)\\}");

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        MappedStatement mappedStatement = (MappedStatement) invocation.getArgs()[0];
        Object parameterObject = invocation.getArgs()[1];
        if (parameterObject == null) {
            return invocation.proceed();
        }
        SqlCommandType commandType = mappedStatement.getSqlCommandType();
        if (commandType == SqlCommandType.INSERT || commandType == SqlCommandType.UPDATE) {
            return this.interceptWrite(invocation, mappedStatement, parameterObject);
        }
        if (commandType == SqlCommandType.SELECT) {
            return this.interceptSelect(invocation, mappedStatement, parameterObject);
        }
        return invocation.proceed();
    }

    /**
     * 写入路径：参数加密后执行写入，加密作用于拷贝参数，调用方实体保持明文原值，
     * 同一实体重复写入不会二次加密
     *
     * @param invocation      调用
     * @param mappedStatement 映射语句
     * @param parameterObject 参数
     * @return 写入结果
     * @throws InvocationTargetException 写入执行失败
     * @throws IllegalAccessException    写入执行不可访问
     */
    private Object interceptWrite(Invocation invocation,
        MappedStatement mappedStatement,
        Object parameterObject) throws InvocationTargetException, IllegalAccessException {
        CryptoSnapshot snapshot = new CryptoSnapshot();
        IdentityHashMap<Object, Object> copyCache = new IdentityHashMap<>();
        try {
            Object newParameter = this.resolveValue(parameterObject, mappedStatement, snapshot,
                copyCache);
            if (newParameter != parameterObject) {
                invocation.getArgs()[1] = newParameter;
            }
            Object rows = invocation.proceed();
            if (mappedStatement.getSqlCommandType() == SqlCommandType.INSERT
                && rows instanceof Integer rowsCount && rowsCount > 0) {
                this.writeBackGeneratedKeys(copyCache);
            }
            return rows;
        } finally {
            // Wrapper 的 paramNameValuePairs 在写入完成后恢复原值，加密失败时不残留密文
            snapshot.restore();
        }
    }

    /**
     * 把 MyBatis-Plus 回填到拷贝实体的主键写回调用方实体：主键填充发生在参数处理阶段，
     * 作用于落库拷贝，调用方实体仍持有 null 主键；仅回写原值为 null 且拷贝上已被填充的
     * 主键字段，不覆盖调用方已设置的主键
     *
     * @param copyCache 拷贝缓存（原对象到加密拷贝）
     */
    private void writeBackGeneratedKeys(IdentityHashMap<Object, Object> copyCache) {
        for (Map.Entry<Object, Object> entry : copyCache.entrySet()) {
            this.writeBackGeneratedKey(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 回写单个条目的主键：容器类参数与未识别到主键字段的条目直接跳过，仅在原对象主键为空
     * 且拷贝上已被填充时写回，不覆盖调用方已设置的主键
     *
     * @param source 原对象
     * @param copy   加密拷贝
     */
    private void writeBackGeneratedKey(Object source, Object copy) {
        if (source instanceof Map || source instanceof Collection || source.getClass()
            .isArray()) {
            return;
        }
        Field keyField = this.resolveKeyField(source.getClass());
        if (keyField == null) {
            return;
        }
        Object sourceKey = ReflectUtil.getFieldValue(source, keyField);
        Object copyKey = ReflectUtil.getFieldValue(copy, keyField);
        if (sourceKey == null && copyKey != null) {
            ReflectUtil.setFieldValue(source, keyField, copyKey);
        }
    }

    /**
     * 解析实体的主键字段：优先取 MyBatis-Plus TableInfo 的主键属性，TableInfo 未初始化时
     * 退化为 {@code @TableId} 注解识别，未识别到返回 null（跳过回写）
     *
     * @param entityClass 实体类
     * @return 主键字段或 null
     */
    private Field resolveKeyField(Class<?> entityClass) {
        TableInfo tableInfo = TableInfoHelper.getTableInfo(entityClass);
        if (tableInfo != null && CharSequenceUtil.isNotBlank(tableInfo.getKeyProperty())) {
            return ReflectUtil.getField(entityClass, tableInfo.getKeyProperty());
        }
        for (Field field : ReflectUtil.getFields(entityClass)) {
            if (field.getAnnotation(TableId.class) != null) {
                return field;
            }
        }
        return null;
    }

    /**
     * 查询路径：加密查询参数（参数级注解的 String 值与实体参数），加密同样作用于拷贝参数
     *
     * @param invocation      调用
     * @param mappedStatement 映射语句
     * @param parameterObject 参数
     * @return 查询结果
     * @throws InvocationTargetException 查询执行失败
     * @throws IllegalAccessException    查询执行不可访问
     */
    private Object interceptSelect(Invocation invocation,
        MappedStatement mappedStatement,
        Object parameterObject) throws InvocationTargetException, IllegalAccessException {
        if (!(parameterObject instanceof Map<?, ?> parameters)) {
            return invocation.proceed();
        }
        CryptoSnapshot snapshot = new CryptoSnapshot();
        Map<String, FieldEncrypt> annotationsByParameter = super.getEncryptParameters(
            mappedStatement);
        Map<Object, Object> encryptedParameters = this.newParameterMap(parameters);
        IdentityHashMap<Object, Object> copyCache = new IdentityHashMap<>();
        try {
            for (Map.Entry<?, ?> entry : parameters.entrySet()) {
                encryptedParameters.put(entry.getKey(), this.resolveQueryValue(entry.getKey(),
                    entry.getValue(), annotationsByParameter, mappedStatement, snapshot,
                    copyCache));
            }
            invocation.getArgs()[1] = encryptedParameters;
            return invocation.proceed();
        } finally {
            // Wrapper 的条件参数在查询完成后恢复原值，加密失败时不残留密文
            snapshot.restore();
        }
    }

    /**
     * 构造与原参数同语义的参数容器：ParamMap 保持缺键抛出 BindingException 的拼写检查语义，
     * 其余场景使用普通 HashMap
     *
     * @param parameters 原参数 Map
     * @return 新参数容器
     */
    @SuppressWarnings("unchecked")
    private Map<Object, Object> newParameterMap(Map<?, ?> parameters) {
        if (parameters instanceof MapperMethod.ParamMap) {
            return new MapperMethod.ParamMap();
        }
        return HashMap.newHashMap(parameters.size());
    }

    /**
     * 加密查询单个参数值：参数级注解的 String 值与直接实体替换为加密结果，Wrapper 的条件值
     * 就地加密（快照还原），其余原样保留
     *
     * @param parameterName       参数名
     * @param parameterValue      参数值
     * @param annotationsByParameter 参数级加密注解映射
     * @param mappedStatement        映射语句
     * @param snapshot               快照
     * @param copyCache              拷贝缓存
     * @return 处理后的参数值
     */
    private Object resolveQueryValue(Object parameterName,
        Object parameterValue,
        Map<String, FieldEncrypt> annotationsByParameter,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        if (parameterValue instanceof String str) {
            FieldEncrypt fieldEncrypt = annotationsByParameter.get(String.valueOf(parameterName));
            if (fieldEncrypt != null) {
                return this.doEncrypt(str, fieldEncrypt, String.valueOf(parameterName));
            }
            return parameterValue;
        }
        if (parameterValue instanceof AbstractWrapper wrapper) {
            // MyBatis 把 @Param 参数同时登记为命名别名与 paramN 别名，同一 Wrapper 只能就地加密一次
            if (copyCache.put(wrapper, wrapper) == null) {
                this.encryptQueryWrapper(wrapper, mappedStatement, snapshot);
            }
            return parameterValue;
        }
        if (parameterValue == null || ClassUtil.isBasicType(parameterValue.getClass())) {
            return parameterValue;
        }
        List<Field> fields = super.getEncryptFields(parameterValue.getClass());
        if (fields.isEmpty()) {
            return parameterValue;
        }
        if (copyCache.containsKey(parameterValue)) {
            return copyCache.get(parameterValue);
        }
        Object copy = this.copyEntity(parameterValue);
        this.encryptEntity(fields, copy);
        copyCache.put(parameterValue, copy);
        return copy;
    }

    /**
     * 加密 Wrapper 查询条件的参数值（针对 QueryWrapper、LambdaQueryWrapper 等条件），
     * 按 AND/OR 切分条件段后配对列名与占位符，命中加密列的参数值就地加密并记录快照
     *
     * @param wrapper         Wrapper 参数
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     */
    private void encryptQueryWrapper(AbstractWrapper wrapper,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot) {
        Class<?> entityClass = this.getEntityClass(wrapper, mappedStatement);
        Map<String, FieldEncrypt> annotationsByColumn = super.getColumnEncryptAnnotations(
            entityClass);
        if (annotationsByColumn.isEmpty()) {
            return;
        }
        String sqlSegment = wrapper.getSqlSegment();
        if (CharSequenceUtil.isBlank(sqlSegment)) {
            return;
        }
        for (String segment : this.splitConditionSegments(sqlSegment)) {
            this.encryptQueryCondition(wrapper, segment, annotationsByColumn, snapshot);
        }
    }

    /**
     * 切分查询条件段：以两侧带空白的 AND、OR（大写）为分隔，空白串长度不限，
     * 分隔后的条件段不含首尾空白
     *
     * @param sqlSegment 查询条件 SQL 片段
     * @return 条件段列表（至少一个元素）
     */
    private List<String> splitConditionSegments(String sqlSegment) {
        List<String> segments = new ArrayList<>();
        int segmentStart = 0;
        int cursor = 0;
        int length = sqlSegment.length();
        while (cursor < length) {
            if (isRegexBlank(sqlSegment.charAt(cursor))) {
                int keywordStart = cursor;
                cursor = this.skipRegexBlanksForward(sqlSegment, cursor);
                int separatorEnd = this.resolveConditionSeparatorEnd(sqlSegment, cursor);
                if (separatorEnd >= 0) {
                    segments.add(sqlSegment.substring(segmentStart, keywordStart));
                    segmentStart = separatorEnd;
                    cursor = separatorEnd;
                }
            } else {
                cursor++;
            }
        }
        segments.add(sqlSegment.substring(segmentStart));
        return segments;
    }

    /**
     * 判断 cursor 处是否为两侧带空白的 AND、OR（大写）分隔，返回分隔后新条件段的起点，
     * 非分隔返回 -1
     *
     * @param sqlSegment 查询条件 SQL 片段
     * @param cursor     空白串消费后的位置
     * @return 分隔后新条件段的起点，非分隔返回 -1
     */
    private int resolveConditionSeparatorEnd(String sqlSegment, int cursor) {
        boolean isSeparator = (sqlSegment.startsWith("AND", cursor)
            || sqlSegment.startsWith("OR", cursor))
            && cursor + 3 < sqlSegment.length()
            && isRegexBlank(sqlSegment.charAt(cursor + 3));
        return isSeparator ? this.skipRegexBlanksForward(sqlSegment, cursor + 3) : -1;
    }

    /**
     * 从指定位置向前跳过空白字符（等价于正则 \s 的字符集）
     *
     * @param text 目标文本
     * @param from 起始位置（含）
     * @return 空白串后的位置
     */
    private int skipRegexBlanksForward(String text, int from) {
        int cursor = from;
        while (cursor < text.length() && isRegexBlank(text.charAt(cursor))) {
            cursor++;
        }
        return cursor;
    }

    /**
     * 加密单个查询条件段的参数值：定位首个占位符并向前解析操作符结构，
     * IN 等多占位符条件段的全部参数值同属该列
     *
     * @param wrapper             Wrapper 参数
     * @param segment             条件段
     * @param annotationsByColumn 列名到加密注解映射
     * @param snapshot            快照
     */
    private void encryptQueryCondition(AbstractWrapper wrapper,
        String segment,
        Map<String, FieldEncrypt> annotationsByColumn,
        CryptoSnapshot snapshot) {
        int placeholderStart = segment.indexOf(PARAM_MARKER);
        if (placeholderStart < 0) {
            return;
        }
        int columnEnd = this.resolveConditionColumnEnd(segment, placeholderStart);
        if (columnEnd < 0) {
            return;
        }
        int nameEnd = this.skipRegexBlankAndParenBackward(segment, columnEnd);
        int nameStart = this.skipColumnNameBackward(segment, nameEnd);
        if (nameStart == nameEnd) {
            return;
        }
        String columnName = segment.substring(nameStart, nameEnd).replace("`", "");
        FieldEncrypt fieldEncrypt = annotationsByColumn.get(columnName.toLowerCase());
        if (fieldEncrypt == null) {
            return;
        }
        Map<String, Object> paramNameValuePairs = wrapper.getParamNameValuePairs();
        Matcher keysMatcher = QUERY_PAIRS_KEYS.matcher(segment);
        while (keysMatcher.find()) {
            String valueKey = keysMatcher.group(1);
            Object value = paramNameValuePairs.get(valueKey);
            if (ObjectUtil.isNull(value)) {
                continue;
            }
            snapshot.recordMapEntry(paramNameValuePairs, valueKey, value);
            paramNameValuePairs.put(valueKey, this.doEncrypt(value, fieldEncrypt, columnName));
        }
    }

    /**
     * 从条件段占位符起点向前解析操作符结构，返回列名提取的起点，结构不符返回 -1。
     * 支持的操作符为单 token（=、<>、!=、>=、<=、>、<、LIKE、IN）及其 NOT 前缀组合，
     * 占位符与操作符之间的空白串与可选左括号均被跳过
     *
     * @param segment      条件段
     * @param valueKeyStart 占位符起点（含）
     * @return 列名提取起点，结构不符返回 -1
     */
    private int resolveConditionColumnEnd(String segment, int valueKeyStart) {
        int cursor = this.skipRegexBlankBackward(segment, valueKeyStart);
        if (cursor > 0 && segment.charAt(cursor - 1) == '(') {
            cursor = this.skipRegexBlankBackward(segment, cursor - 1);
        }
        int tokenEnd = cursor;
        cursor = this.skipNonRegexBlankBackward(segment, cursor);
        String token = segment.substring(cursor, tokenEnd);
        if (!SINGLE_OPERATOR_TOKENS.contains(token)) {
            return -1;
        }
        if ("LIKE".equals(token) || "IN".equals(token)) {
            int prefixEnd = this.skipRegexBlankBackward(segment, cursor);
            int notStart = this.skipNonRegexBlankBackward(segment, prefixEnd);
            if (notStart < prefixEnd && "NOT".equals(segment.substring(notStart, prefixEnd))) {
                return notStart;
            }
        }
        return cursor;
    }

    /**
     * 从指定位置向左跳过空白与左括号
     *
     * @param text 目标文本
     * @param from 起始位置（不含）
     * @return 停止位置
     */
    private int skipRegexBlankAndParenBackward(String text, int from) {
        int cursor = from;
        while (cursor > 0 && (isRegexBlank(text.charAt(cursor - 1)) || text
            .charAt(cursor - 1) == '(')) {
            cursor--;
        }
        return cursor;
    }

    /**
     * 从指定位置向左跳过空白字符（等价于正则 \s 的字符集）
     *
     * @param text 目标文本
     * @param from 起始位置（不含）
     * @return 停止位置
     */
    private int skipRegexBlankBackward(String text, int from) {
        int cursor = from;
        while (cursor > 0 && isRegexBlank(text.charAt(cursor - 1))) {
            cursor--;
        }
        return cursor;
    }

    /**
     * 从指定位置向左跳过非空白字符
     *
     * @param text 目标文本
     * @param from 起始位置（不含）
     * @return 停止位置
     */
    private int skipNonRegexBlankBackward(String text, int from) {
        int cursor = from;
        while (cursor > 0 && !isRegexBlank(text.charAt(cursor - 1))) {
            cursor--;
        }
        return cursor;
    }

    /**
     * 判断字符是否属于正则 \s 的字符集
     *
     * @param c 目标字符
     * @return 是否空白
     */
    private static boolean isRegexBlank(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    /**
     * 从指定位置向左读取列名 token：字母、数字、下划线、点与反引号（等价于原列名字符类）
     *
     * @param text 目标文本
     * @param from 起始位置（不含）
     * @return 停止位置
     */
    private int skipColumnNameBackward(String text, int from) {
        int cursor = from;
        while (cursor > 0 && isColumnNameChar(text.charAt(cursor - 1))) {
            cursor--;
        }
        return cursor;
    }

    /**
     * 判断字符是否属于列名字符集
     *
     * @param c 目标字符
     * @return 是否列名字符
     */
    private static boolean isColumnNameChar(char c) {
        return c == '_' || c == '.' || c == '`' || (c >= 'a' && c <= 'z')
            || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /**
     * 解析加密后的参数值：无替换对象时返回原值
     *
     * @param value           参数值
     * @param mappedStatement 映射语句
     * @param snapshot        快照（Wrapper 的 paramNameValuePairs 还原用）
     * @param copyCache       拷贝缓存（同一对象只拷贝与加密一次）
     * @return 加密后的参数值或原值
     */
    private Object resolveValue(Object value,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        Object processed = this.encryptWriteParameter(value, mappedStatement, snapshot, copyCache);
        return processed != null ? processed : value;
    }

    /**
     * 按参数形态加密：实体拷贝加密后返回新对象，Wrapper 就地加密（快照还原）返回 null，
     * Map、集合与数组替换为新容器，基础类型直接跳过
     *
     * @param value           参数值
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @param copyCache       拷贝缓存（防同一次处理中重复加密与自引用循环）
     * @return 加密后的新参数对象，无需替换时返回 null
     */
    private Object encryptWriteParameter(Object value,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        if (ObjectUtil.isNull(value)) {
            return null;
        }
        if (copyCache.containsKey(value)) {
            return copyCache.get(value);
        }
        if (value instanceof AbstractWrapper wrapper) {
            // 登记后同一 Wrapper 的其他别名命中上方缓存，避免就地加密两次
            copyCache.put(wrapper, wrapper);
            this.encryptWrapper(wrapper, mappedStatement, snapshot);
            return null;
        }
        if (ClassUtil.isBasicType(value.getClass()) || value instanceof String) {
            return null;
        }
        return this.encryptParameterContainer(value, mappedStatement, snapshot, copyCache);
    }

    /**
     * 加密容器类参数（Map、集合、数组）或实体参数：前三者替换为新容器，实体拷贝加密
     *
     * @param value           参数值
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @param copyCache       拷贝缓存
     * @return 加密后的新参数对象，无需替换时返回 null
     */
    private Object encryptParameterContainer(Object value,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        if (value instanceof Map<?, ?> parameters) {
            return this.encryptParameterMap(parameters, mappedStatement, snapshot, copyCache);
        }
        if (value instanceof Collection<?> collection) {
            return this.encryptParameterCollection(collection, mappedStatement, snapshot,
                copyCache);
        }
        Class<?> valueClass = value.getClass();
        if (valueClass.isArray() && !valueClass.getComponentType().isPrimitive()) {
            return this.encryptParameterArray((Object[]) value, mappedStatement, snapshot,
                copyCache);
        }
        List<Field> fields = super.getEncryptFields(valueClass);
        if (fields.isEmpty()) {
            return null;
        }
        Object copy = this.copyEntity(value);
        this.encryptEntity(fields, copy);
        copyCache.put(value, copy);
        return copy;
    }

    /**
     * 加密 Map 参数：键值逐项解析，返回承载加密拷贝的新容器
     *
     * @param parameters      参数 Map
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @param copyCache       拷贝缓存
     * @return 新参数容器
     */
    private Map<Object, Object> encryptParameterMap(Map<?, ?> parameters,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        Map<Object, Object> encryptedParameters = this.newParameterMap(parameters);
        // 先登记新容器再遍历，自引用参数可命中缓存而不会无限递归
        copyCache.put(parameters, encryptedParameters);
        for (Map.Entry<?, ?> entry : parameters.entrySet()) {
            encryptedParameters.put(entry.getKey(), this.resolveValue(entry.getValue(),
                mappedStatement, snapshot, copyCache));
        }
        return encryptedParameters;
    }

    /**
     * 加密集合参数：元素逐项解析，返回承载加密拷贝的新集合
     *
     * @param collection      参数集合
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @param copyCache       拷贝缓存
     * @return 新参数集合
     */
    private List<Object> encryptParameterCollection(Collection<?> collection,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        List<Object> newCollection = new ArrayList<>(collection.size());
        copyCache.put(collection, newCollection);
        for (Object element : collection) {
            newCollection.add(this.resolveValue(element, mappedStatement, snapshot, copyCache));
        }
        return newCollection;
    }

    /**
     * 加密数组参数：元素逐项解析，返回承载加密拷贝的新数组
     *
     * @param sourceArray     参数数组
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @param copyCache       拷贝缓存
     * @return 新参数数组
     */
    private Object[] encryptParameterArray(Object[] sourceArray,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot,
        IdentityHashMap<Object, Object> copyCache) {
        Object[] newArray = Arrays.copyOf(sourceArray, sourceArray.length);
        copyCache.put(sourceArray, newArray);
        for (int i = 0; i < newArray.length; i++) {
            Object processed = this.resolveValue(newArray[i], mappedStatement, snapshot, copyCache);
            if (processed != newArray[i]) {
                newArray[i] = processed;
            }
        }
        return newArray;
    }

    /**
     * 拷贝实体：按字段复制到新实例（不依赖 getter/setter），拷贝失败时抛出异常，避免静默改写调用方实体
     *
     * @param entity 实体
     * @return 实体拷贝
     */
    private Object copyEntity(Object entity) {
        try {
            Object copy = ReflectUtil.newInstance(entity.getClass());
            for (Field field : ReflectUtil.getFields(entity.getClass())) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                ReflectUtil.setFieldValue(copy, field, ReflectUtil.getFieldValue(entity, field));
            }
            return copy;
        } catch (Exception e) {
            throw new FieldEncryptException(String.format("实体 [%s] 拷贝失败，无法安全加密写入参数",
                entity.getClass().getName()), e);
        }
    }

    /**
     * 加密实体字段（作用于拷贝实体）
     *
     * @param fields 加密字段列表
     * @param entity 实体拷贝
     */
    private void encryptEntity(List<Field> fields, Object entity) {
        for (Field field : fields) {
            Object fieldValue = ReflectUtil.getFieldValue(entity, field);
            String strValue = fieldValue == null ? null : String.valueOf(fieldValue);
            if (CharSequenceUtil.isBlank(strValue)) {
                continue;
            }
            FieldEncrypt fieldEncrypt = field.getAnnotation(FieldEncrypt.class);
            ReflectUtil.setFieldValue(entity, field, EncryptHelper
                .encrypt(strValue, fieldEncrypt, field.getName()));
        }
    }

    /**
     * 加密 Wrapper 的 SET 参数（针对 MP 的 UpdateWrapper、LambdaUpdateWrapper 等参数），
     * 扫描「列名=占位符」结构解析配对，原样 SQL 片段（如 setSql）与含逗号的内容不会被误切
     *
     * @param wrapper         Wrapper 参数
     * @param mappedStatement 映射语句
     * @param snapshot        快照
     * @author wangshaopeng@talkweb.com.cn（<a
     *         href="https://blog.csdn.net/tianmaxingkonger/article/details/130986784">基于Mybatis-Plus拦截器实现MySQL数据加解密</a>）
     * @since 2.1.1
     */
    private void encryptWrapper(AbstractWrapper wrapper,
        MappedStatement mappedStatement,
        CryptoSnapshot snapshot) {
        String sqlSet = wrapper.getSqlSet();
        if (CharSequenceUtil.isBlank(sqlSet)) {
            return;
        }
        Class<?> entityClass = this.getEntityClass(wrapper, mappedStatement);
        Map<String, FieldEncrypt> annotationsByColumn = super.getColumnEncryptAnnotations(
            entityClass);
        if (annotationsByColumn.isEmpty()) {
            return;
        }
        int cursor = 0;
        while (cursor < sqlSet.length()) {
            int placeholderStart = sqlSet.indexOf(PARAM_MARKER, cursor);
            if (placeholderStart < 0) {
                break;
            }
            cursor = this.encryptWrapperPair(wrapper, sqlSet, placeholderStart,
                annotationsByColumn, snapshot);
        }
    }

    /**
     * 加密 sqlSet 中指定占位符对应的「列名=占位符」配对，占位符前需为单个等号（可带空白），
     * 未命中加密列、结构不符或占位符无值时跳过
     *
     * @param wrapper          Wrapper 参数
     * @param sqlSet           SET 片段
     * @param placeholderStart    占位符起点
     * @param annotationsByColumn 列名到加密注解映射
     * @param snapshot            快照
     * @return 继续扫描的位置
     */
    private int encryptWrapperPair(AbstractWrapper wrapper,
        String sqlSet,
        int placeholderStart,
        Map<String, FieldEncrypt> annotationsByColumn,
        CryptoSnapshot snapshot) {
        int valueKeyStart = placeholderStart + PARAM_MARKER.length();
        int valueKeyEnd = sqlSet.indexOf('}', valueKeyStart);
        if (valueKeyEnd < 0) {
            return sqlSet.length();
        }
        String valueKey = sqlSet.substring(valueKeyStart, valueKeyEnd);
        int next = valueKeyEnd + 1;
        int cursor = this.skipRegexBlankBackward(sqlSet, placeholderStart);
        if (cursor == 0 || sqlSet.charAt(cursor - 1) != '=') {
            return next;
        }
        cursor = this.skipRegexBlankBackward(sqlSet, cursor - 1);
        int nameStart = this.skipColumnNameBackward(sqlSet, cursor);
        if (nameStart == cursor) {
            return next;
        }
        String columnName = sqlSet.substring(nameStart, cursor).replace("`", "");
        FieldEncrypt fieldEncrypt = annotationsByColumn.get(columnName.toLowerCase());
        if (fieldEncrypt == null) {
            return next;
        }
        Map<String, Object> paramNameValuePairs = wrapper.getParamNameValuePairs();
        Object value = paramNameValuePairs.get(valueKey);
        if (ObjectUtil.isNull(value)) {
            return next;
        }
        snapshot.recordMapEntry(paramNameValuePairs, valueKey, value);
        paramNameValuePairs.put(valueKey, this.doEncrypt(value, fieldEncrypt, columnName));
        return next;
    }

    /**
     * 处理加密，空串与空白串保持原值返回，避免被替换为 null
     *
     * @param parameterValue 参数值
     * @param fieldEncrypt   字段加密注解
     * @param fieldName      字段名称，用于失败时定位
     * @return 加密后的值
     */
    private Object doEncrypt(Object parameterValue, FieldEncrypt fieldEncrypt, String fieldName) {
        if (ObjectUtil.isNull(parameterValue)) {
            return null;
        }
        String strValue = String.valueOf(parameterValue);
        if (CharSequenceUtil.isBlank(strValue)) {
            return parameterValue;
        }
        return EncryptHelper.encrypt(strValue, fieldEncrypt, fieldName);
    }

    /**
     * 获取实体类
     *
     * @param wrapper         查询或更新包装器
     * @param mappedStatement 映射语句
     * @return 实体类
     */
    private Class<?> getEntityClass(AbstractWrapper wrapper, MappedStatement mappedStatement) {
        // 尝试从 Wrapper 中获取实体类
        Class<?> entityClass = wrapper.getEntityClass();
        if (entityClass != null) {
            return entityClass;
        }
        // 从映射语句中获取实体类
        return mappedStatement.getParameterMap().getType();
    }
}
