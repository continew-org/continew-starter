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

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.data.domain.Sort;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.core.util.ReflectUtils;

import java.lang.reflect.Field;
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

    /**
     * 禁止实例化（工具类）
     */
    private QueryWrapperHelper() {
    }

    /**
     * 设置排序
     *
     * <p>sort 为 null 或未排序时不设置排序；排序字段经 SQL 注入检查与标识符白名单校验后
     * 转换为下划线列名。</p>
     *
     * @param <T>          查询数据类型
     * @param queryWrapper 查询条件封装对象，不能为 null
     * @param sort         排序条件
     * @throws IllegalArgumentException 如果 queryWrapper 为 null
     * @throws BadRequestException      如果排序字段包含 SQL 注入特征或不是合法标识符
     * @since 2.9.0
     */
    public static <T> void sort(QueryWrapper<T> queryWrapper, Sort sort) {
        QueryConditionUtils.applySort(queryWrapper, sort, new QueryConditionApplierAdapter<>());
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
     * <p>query 为 null 时仍应用排序；sort 为 null 或未排序时不设置排序。</p>
     *
     * @param query 查询条件
     * @param sort  排序条件
     * @param <Q>   查询条件数据类型
     * @param <R>   查询数据类型
     * @return QueryWrapper
     * @throws BadRequestException 如果排序字段包含 SQL 注入特征或不是合法标识符
     * @since 2.5.2
     */
    public static <Q, R> QueryWrapper<R> build(Q query, Sort sort) {
        QueryWrapper<R> queryWrapper = new QueryWrapper<>();
        // 先应用排序条件，保证 query 为 null 时排序依然生效
        QueryConditionUtils.applySort(queryWrapper, sort, new QueryConditionApplierAdapter<>());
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
     * <p>query 为 null 或 fields 为 null、空时不做任何条件处理并返回原封装对象。</p>
     *
     * @param query        查询条件
     * @param fields       查询条件字段列表
     * @param queryWrapper QueryWrapper，不能为 null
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
        QueryConditionUtils.applyConditions(query, fields, queryWrapper,
            new QueryConditionApplierAdapter<>());
        return queryWrapper;
    }

    /**
     * MyBatis Plus 查询条件应用器
     *
     * @param <R> 查询数据类型
     */
    private static final class QueryConditionApplierAdapter<R>
        implements QueryConditionApplier<QueryWrapper<R>> {

        @Override
        public void eq(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.eq(column, value);
        }

        @Override
        public void ne(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.ne(column, value);
        }

        @Override
        public void gt(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.gt(column, value);
        }

        @Override
        public void ge(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.ge(column, value);
        }

        @Override
        public void lt(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.lt(column, value);
        }

        @Override
        public void le(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.le(column, value);
        }

        @Override
        public void between(QueryWrapper<R> wrapper, String column, Object start, Object end) {
            wrapper.between(column, start, end);
        }

        @Override
        public void like(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.like(column, value);
        }

        @Override
        public void likeLeft(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.likeLeft(column, value);
        }

        @Override
        public void likeRight(QueryWrapper<R> wrapper, String column, Object value) {
            wrapper.likeRight(column, value);
        }

        @Override
        public void in(QueryWrapper<R> wrapper, String column, List<Object> values) {
            wrapper.in(column, values);
        }

        @Override
        public void notIn(QueryWrapper<R> wrapper, String column, List<Object> values) {
            wrapper.notIn(column, values);
        }

        @Override
        public void isNull(QueryWrapper<R> wrapper, String column) {
            wrapper.isNull(column);
        }

        @Override
        public void isNotNull(QueryWrapper<R> wrapper, String column) {
            wrapper.isNotNull(column);
        }

        @Override
        public void and(QueryWrapper<R> wrapper, Consumer<QueryWrapper<R>> consumer) {
            wrapper.and(consumer);
        }

        @Override
        public void or(QueryWrapper<R> wrapper, Consumer<QueryWrapper<R>> consumer) {
            wrapper.or(consumer);
        }

        @Override
        public void orderBy(QueryWrapper<R> wrapper, String column, boolean isAscending) {
            wrapper.orderBy(true, isAscending, column);
        }
    }
}
