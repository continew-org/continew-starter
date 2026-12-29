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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import top.continew.starter.core.exception.BadRequestException;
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
 * 查询条件构建工具类
 *
 * @author Charles7c
 * @since 3.1.0
 */
public class QueryConditionUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(QueryConditionUtils.class);

    /**
     * 禁止实例化（工具类）
     */
    private QueryConditionUtils() {
    }

    /**
     * 解析查询条件对象的字段并应用查询条件
     *
     * <p>query 为 null 或 fields 为 null、空时不做任何处理。</p>
     *
     * @param query        查询条件
     * @param fields       查询条件字段列表
     * @param queryWrapper 查询条件封装对象，不能为 null
     * @param applier      查询条件应用器
     * @param <W>          查询条件封装对象类型
     * @throws IllegalArgumentException 如果 queryWrapper 为 null
     * @since 3.1.0
     */
    public static <W> void applyConditions(Object query,
        List<Field> fields,
        W queryWrapper,
        QueryConditionApplier<W> applier) {
        if (queryWrapper == null) {
            throw new IllegalArgumentException("queryWrapper 不能为空");
        }
        if (query == null || CollUtil.isEmpty(fields)) {
            return;
        }
        for (Field field : fields) {
            List<Consumer<W>> consumers = buildConsumers(query, field, applier);
            for (Consumer<W> consumer : consumers) {
                applier.and(queryWrapper, consumer);
            }
        }
    }

    /**
     * 校验并应用排序条件
     *
     * <p>sort 为 null 或未排序时不应用任何排序条件。排序字段先按原始值做 SQL 注入检查，
     * 再经标识符白名单校验后转换为下划线列名。</p>
     *
     * @param queryWrapper 查询条件封装对象，不能为 null
     * @param sort         排序条件
     * @param applier      查询条件应用器
     * @param <W>          查询条件封装对象类型
     * @throws IllegalArgumentException 如果 queryWrapper 为 null
     * @throws BadRequestException      如果排序字段包含 SQL 注入特征或不是合法标识符
     * @since 3.1.0
     */
    public static <W> void applySort(W queryWrapper, Sort sort,
        QueryConditionApplier<W> applier) {
        if (queryWrapper == null) {
            throw new IllegalArgumentException("queryWrapper 不能为空");
        }
        if (sort == null || sort.isUnsorted()) {
            return;
        }
        for (Sort.Order order : sort) {
            String property = order.getProperty();
            // 先按原始值校验，再转换为数据库列名，避免转换后才合法的输入被放过
            ValidationUtils.throwIf(SqlInjectionUtils.check(property), "排序字段包含无效字符");
            SortUtils.validateProperty(property);
            applier.orderBy(queryWrapper, CharSequenceUtil.toUnderlineCase(property),
                order.isAscending());
        }
    }

    /**
     * 解析查询条件字段的 @Query 注解并构建对应查询条件消费器
     *
     * @param <W>     查询条件封装对象类型
     * @param query   查询条件对象
     * @param field   查询条件字段
     * @param applier 查询条件应用器
     * @return 查询条件消费器列表，字段值为空或未标记 @Query 时返回空列表
     */
    private static <W> List<Consumer<W>> buildConsumers(Object query, Field field,
        QueryConditionApplier<W> applier) {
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
            QueryType queryType = queryAnnotation.type();
            String[] columns = queryAnnotation.columns();
            int columnLength = ArrayUtil.length(columns);
            // 解析单列查询
            if (columnLength <= 1) {
                String columnName = columnLength == 1
                    ? columns[0]
                    : CharSequenceUtil.toUnderlineCase(fieldName);
                List<Consumer<W>> consumers = new ArrayList<>(1);
                parse(queryType, columnName, fieldValue, applier, consumers);
                return consumers;
            }
            // 解析多列查询
            List<Consumer<W>> columnConsumers = new ArrayList<>(columnLength);
            for (String column : columns) {
                parse(queryType, column, fieldValue, applier, columnConsumers);
            }
            return composeColumnConsumers(columnConsumers, queryAnnotation.logicalRelation(),
                applier);
        } catch (BadRequestException e) {
            throw e;
        } catch (Exception e) {
            String queryType = query == null ? "null" : query.getClass().getSimpleName();
            String fieldName = field == null ? "null" : field.getName();
            LOGGER.error("Build query wrapper occurred an error. QueryType: {}, Field: {}.",
                queryType, fieldName, e);
            throw new IllegalStateException("Build query wrapper failed for field: " + fieldName,
                e);
        }
    }

    /**
     * 按逻辑关系组合多列查询条件消费器
     *
     * @param <W>             查询条件封装对象类型
     * @param columnConsumers 单列查询条件消费器列表
     * @param logicalRelation 多列之间的逻辑关系
     * @param applier         查询条件应用器
     * @return 组合后的查询条件消费器列表，输入为空时返回空列表
     */
    private static <W> List<Consumer<W>> composeColumnConsumers(List<Consumer<W>> columnConsumers,
        LogicalRelation logicalRelation,
        QueryConditionApplier<W> applier) {
        if (columnConsumers.isEmpty()) {
            return Collections.emptyList();
        }
        Consumer<W> firstConsumer = columnConsumers.get(0);
        List<Consumer<W>> restConsumers = columnConsumers.subList(1, columnConsumers.size());
        Consumer<W> composedConsumer;
        if (logicalRelation == LogicalRelation.AND) {
            composedConsumer = q -> {
                firstConsumer.accept(q);
                restConsumers.forEach(consumer -> applier.and(q, consumer));
            };
        } else {
            composedConsumer = q -> {
                firstConsumer.accept(q);
                restConsumers.forEach(consumer -> applier.or(q, consumer));
            };
        }
        return Collections.singletonList(composedConsumer);
    }

    /**
     * 按查询类型向消费器列表追加对应的查询条件
     *
     * @param <W>        查询条件封装对象类型
     * @param queryType  查询类型
     * @param columnName 数据库列名
     * @param fieldValue 字段值
     * @param applier    查询条件应用器
     * @param consumers  查询条件消费器列表
     */
    private static <W> void parse(QueryType queryType,
        String columnName,
        Object fieldValue,
        QueryConditionApplier<W> applier,
        List<Consumer<W>> consumers) {
        if (Boolean.FALSE.equals(fieldValue)
            && (queryType == QueryType.IS_NULL || queryType == QueryType.IS_NOT_NULL)) {
            return;
        }
        switch (queryType) {
            case EQ -> consumers.add(q -> applier.eq(q, columnName, fieldValue));
            case NE -> consumers.add(q -> applier.ne(q, columnName, fieldValue));
            case GT -> consumers.add(q -> applier.gt(q, columnName, fieldValue));
            case GE -> consumers.add(q -> applier.ge(q, columnName, fieldValue));
            case LT -> consumers.add(q -> applier.lt(q, columnName, fieldValue));
            case LE -> consumers.add(q -> applier.le(q, columnName, fieldValue));
            case BETWEEN -> {
                List<Object> between = toValueList(fieldValue, columnName);
                ValidationUtils.throwIf(between.size() != 2 || between.get(0) == null
                    || between.get(1) == null, "[{}] 必须是一个范围", columnName);
                Object start = between.get(0);
                Object end = between.get(1);
                consumers.add(q -> applier.between(q, columnName, start, end));
            }
            case LIKE -> consumers.add(q -> applier.like(q, columnName, fieldValue));
            case LIKE_LEFT -> consumers.add(q -> applier.likeLeft(q, columnName, fieldValue));
            case LIKE_RIGHT -> consumers.add(q -> applier.likeRight(q, columnName, fieldValue));
            case IN -> {
                List<Object> values = toValueList(fieldValue, columnName);
                ValidationUtils.throwIf(values.contains(null), "[{}] 不能包含空元素", columnName);
                consumers.add(q -> applier.in(q, columnName, values));
            }
            case NOT_IN -> {
                List<Object> values = toValueList(fieldValue, columnName);
                ValidationUtils.throwIf(values.contains(null), "[{}] 不能包含空元素", columnName);
                consumers.add(q -> applier.notIn(q, columnName, values));
            }
            case IS_NULL -> consumers.add(q -> applier.isNull(q, columnName));
            case IS_NOT_NULL -> consumers.add(q -> applier.isNotNull(q, columnName));
            default -> throw new IllegalArgumentException("暂不支持 [%s] 查询类型".formatted(queryType));
        }
    }

    /**
     * 将字段值转换为列表，支持集合和数组
     *
     * @param fieldValue 字段值
     * @param columnName 列名（用于错误提示）
     * @return 字段值列表
     * @throws BadRequestException 字段值不是集合或数组时抛出
     */
    private static List<Object> toValueList(Object fieldValue, String columnName) {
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
