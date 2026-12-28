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

import cn.hutool.core.annotation.AnnotationUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.text.CharSequenceUtil;
import cn.hutool.core.util.ArrayUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.ReflectUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.core.util.ReflectUtils;
import top.continew.starter.core.util.validation.ValidationUtils;
import top.continew.starter.data.annotation.Query;
import top.continew.starter.data.enums.LogicalRelation;
import top.continew.starter.data.enums.QueryType;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * QueryWrapper 助手
 *
 * @author Charles7c
 * @author Jasmine
 * @since 1.0.0
 */
public class QueryWrapperHelper {

    private static final Logger LOGGER = LoggerFactory.getLogger(QueryWrapperHelper.class);

    private QueryWrapperHelper() {
    }

    /**
     * 设置排序
     *
     * @param <T>          查询数据类型
     * @param queryWrapper 查询条件封装对象
     * @param sort         排序条件
     * @since 2.9.0
     */
    public static <T> void sort(QueryWrapper<T> queryWrapper, Sort sort) {
        if (queryWrapper == null || sort == null || sort.isUnsorted()) {
            return;
        }
        for (Sort.Order order : sort) {
            String property = order.getProperty();
            // 先按原始值校验，再转换为数据库列名，避免转换后才合法的输入被放过
            ValidationUtils.throwIf(SqlInjectionUtils.check(property), "排序字段包含无效字符");
            SortUtils.validateProperty(property);
            queryWrapper.orderBy(true, order.isAscending(),
                CharSequenceUtil.toUnderlineCase(property));
        }
    }

    /**
     * 构建 QueryWrapper
     *
     * @param query 查询条件
     * @param <Q>   查询条件数据类型
     * @param <R>   查询数据类型
     * @return QueryWrapper
     */
    public static <Q, R> QueryWrapper<R> build(Q query) {
        return build(query, Sort.unsorted());
    }

    /**
     * 构建 QueryWrapper
     *
     * @param query 查询条件
     * @param sort  排序条件
     * @param <Q>   查询条件数据类型
     * @param <R>   查询数据类型
     * @return QueryWrapper
     * @since 2.5.2
     */
    public static <Q, R> QueryWrapper<R> build(Q query, Sort sort) {
        QueryWrapper<R> queryWrapper = new QueryWrapper<>();
        // 先应用排序条件，保证 query 为 null 时排序依然生效
        sort(queryWrapper, sort);
        if (query == null) {
            return queryWrapper;
        }
        // 获取查询条件中所有的字段
        List<Field> fields = ReflectUtils.getNonStaticFields(query.getClass());
        return build(query, fields, queryWrapper);
    }

    /**
     * 构建 QueryWrapper
     *
     * @param query        查询条件
     * @param fields       查询条件字段列表
     * @param queryWrapper QueryWrapper
     * @param <Q>          查询条件数据类型
     * @param <R>          查询数据类型
     * @return QueryWrapper
     * @throws IllegalArgumentException 如果 queryWrapper 为 null
     */
    public static <Q, R> QueryWrapper<R> build(Q query, List<Field> fields,
        QueryWrapper<R> queryWrapper) {
        if (queryWrapper == null) {
            throw new IllegalArgumentException("queryWrapper 不能为空");
        }
        // 没有查询条件，直接返回
        if (query == null || CollUtil.isEmpty(fields)) {
            return queryWrapper;
        }
        // 解析并拼接查询条件
        for (Field field : fields) {
            List<Consumer<QueryWrapper<R>>> consumers = buildWrapperConsumer(query, field);
            queryWrapper.and(CollUtil.isNotEmpty(consumers), q -> consumers.forEach(q::or));
        }
        return queryWrapper;
    }

    /**
     * 构建 QueryWrapper Consumer
     *
     * @param query 查询条件
     * @param field 查询条件字段
     * @param <Q>   查询条件数据类型
     * @param <R>   查询数据类型
     * @return QueryWrapper Consumer
     */
    private static <Q, R> List<Consumer<QueryWrapper<R>>> buildWrapperConsumer(Q query,
        Field field) {
        try {
            // 如果字段值为空，直接返回
            Object fieldValue = ReflectUtil.getFieldValue(query, field);
            if (ObjectUtil.isEmpty(fieldValue)) {
                return Collections.emptyList();
            }
            // 没有 @Query 注解，直接返回
            Query queryAnnotation = AnnotationUtil.getAnnotation(field, Query.class);
            if (queryAnnotation == null) {
                return Collections.emptyList();
            }
            // 建议：数据库表列建议采用下划线连接法命名，程序变量建议采用驼峰法命名
            String fieldName = ReflectUtil.getFieldName(field);
            // 解析单列查询
            QueryType queryType = queryAnnotation.type();
            String[] columns = queryAnnotation.columns();
            final int columnLength = ArrayUtil.length(columns);
            List<Consumer<QueryWrapper<R>>> consumers = new ArrayList<>(Math.max(columnLength, 1));
            if (columnLength <= 1) {
                String columnName =
                    columnLength == 1 ? columns[0] : CharSequenceUtil.toUnderlineCase(fieldName);
                parse(queryType, columnName, fieldValue, consumers);
                return consumers;
            }
            // 解析多列查询
            LogicalRelation logicalRelation = queryAnnotation.logicalRelation();
            List<Consumer<QueryWrapper<R>>> columnConsumers = new ArrayList<>(columnLength);
            for (String column : columns) {
                parse(queryType, column, fieldValue, columnConsumers);
            }

            if (logicalRelation == LogicalRelation.AND) {
                if (!columnConsumers.isEmpty()) {
                    consumers.add(q -> {
                        columnConsumers.get(0).accept(q);
                        columnConsumers.subList(1, columnConsumers.size()).forEach(q::and);
                    });
                }
            } else {
                consumers.addAll(columnConsumers);
            }
            return consumers;
        } catch (BadRequestException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.error("Build query wrapper occurred an error: {}. Query: {}, Field: {}.", e
                .getMessage(), query, field, e);
            String fieldName = field == null ? "null" : field.getName();
            throw new IllegalStateException("Build query wrapper failed for field: " + fieldName,
                e);
        }
    }

    /**
     * 解析查询条件
     *
     * @param queryType  查询类型
     * @param columnName 列名
     * @param fieldValue 字段值
     * @param consumers  查询条件消费者列表
     * @param <R>        查询数据类型
     */
    private static <R> void parse(QueryType queryType,
        String columnName,
        Object fieldValue,
        List<Consumer<QueryWrapper<R>>> consumers) {
        switch (queryType) {
            case EQ -> consumers.add(q -> q.eq(columnName, fieldValue));
            case NE -> consumers.add(q -> q.ne(columnName, fieldValue));
            case GT -> consumers.add(q -> q.gt(columnName, fieldValue));
            case GE -> consumers.add(q -> q.ge(columnName, fieldValue));
            case LT -> consumers.add(q -> q.lt(columnName, fieldValue));
            case LE -> consumers.add(q -> q.le(columnName, fieldValue));
            case BETWEEN -> {
                List<Object> between = toValueList(fieldValue, columnName);
                ValidationUtils.throwIf(between.size() != 2 || between.get(0) == null
                    || between.get(1) == null, "[{}] 必须是一个范围", columnName);
                consumers.add(q -> q.between(columnName, between.get(0), between.get(1)));
            }
            case LIKE -> consumers.add(q -> q.like(columnName, fieldValue));
            case LIKE_LEFT -> consumers.add(q -> q.likeLeft(columnName, fieldValue));
            case LIKE_RIGHT -> consumers.add(q -> q.likeRight(columnName, fieldValue));
            case IN -> {
                List<Object> values = toValueList(fieldValue, columnName);
                ValidationUtils.throwIfEmpty(values, "[{}] 不能为空", columnName);
                ValidationUtils.throwIf(values.contains(null), "[{}] 不能包含空元素", columnName);
                consumers.add(q -> q.in(columnName, values));
            }
            case NOT_IN -> {
                List<Object> values = toValueList(fieldValue, columnName);
                ValidationUtils.throwIfEmpty(values, "[{}] 不能为空", columnName);
                ValidationUtils.throwIf(values.contains(null), "[{}] 不能包含空元素", columnName);
                consumers.add(q -> q.notIn(columnName, values));
            }
            case IS_NULL -> {
                if (!(fieldValue instanceof Boolean flag) || flag) {
                    consumers.add(q -> q.isNull(columnName));
                }
            }
            case IS_NOT_NULL -> {
                if (!(fieldValue instanceof Boolean flag) || flag) {
                    consumers.add(q -> q.isNotNull(columnName));
                }
            }
            default -> throw new IllegalArgumentException("暂不支持 [%s] 查询类型".formatted(queryType));
        }
    }

    private static List<Object> toValueList(Object fieldValue, String columnName) {
        if (fieldValue == null) {
            throw new BadRequestException("[%s] 参数类型必须为集合或数组".formatted(columnName));
        }
        if (fieldValue instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (fieldValue.getClass().isArray()) {
            int length = Array.getLength(fieldValue);
            List<Object> values = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                values.add(Array.get(fieldValue, i));
            }
            return values;
        }
        throw new BadRequestException("[%s] 参数类型必须为集合或数组".formatted(columnName));
    }
}
