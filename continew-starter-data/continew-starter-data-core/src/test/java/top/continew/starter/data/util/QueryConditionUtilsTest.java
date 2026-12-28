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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import cn.hutool.extra.spring.SpringUtil;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.core.util.ReflectUtils;
import top.continew.starter.data.annotation.Query;
import top.continew.starter.data.enums.LogicalRelation;
import top.continew.starter.data.enums.QueryType;

import jakarta.validation.Validator;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 查询条件构建工具类单元测试。
 *
 * <p>以记录型条件应用器替代具体 ORM 的 QueryWrapper，锁定字段与注解解析、查询类型分派、
 * 集合与范围校验、多列逻辑关系组合、排序校验及异常封装行为。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@SpringJUnitConfig(QueryConditionUtilsTest.ValidatorConfig.class)
class QueryConditionUtilsTest {

    /**
     * 仅为单元测试提供校验器实现与 Hutool Spring 上下文的最小配置。
     */
    @Configuration(proxyBeanMethods = false)
    @Import(SpringUtil.class)
    static class ValidatorConfig {

        /**
         * 提供占位校验器 Bean，满足 {@code Validator} 静态初始化的依赖要求。
         *
         * @return 校验器占位实现
         */
        @Bean
        Validator jakartaValidator() {
            return mock(Validator.class);
        }
    }

    /**
     * 查询条件为 null 或字段列表为空时不应用任何条件。
     */
    @Test
    void shouldIgnoreNullOrEmptyFields() throws Exception {
        Field field = ColumnQuery.class.getDeclaredField("deptName");
        List<Field> fields = List.of(field);
        RecordingWrapper wrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(null, fields, wrapper, new RecordingApplier());
        QueryConditionUtils.applyConditions(new ColumnQuery(), null, wrapper,
            new RecordingApplier());
        QueryConditionUtils.applyConditions(new ColumnQuery(), Collections.emptyList(), wrapper,
            new RecordingApplier());
        assertThat(wrapper.sql.toString()).isEmpty();
    }

    /**
     * 字段值为空或字段缺少 @Query 注解时跳过该字段。
     */
    @Test
    void shouldSkipEmptyValueAndUnannotatedField() {
        RecordingWrapper wrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new EmptyValueQuery(),
            ReflectUtils.getNonStaticFields(EmptyValueQuery.class), wrapper,
            new RecordingApplier());
        assertThat(wrapper.sql.toString()).isEmpty();
    }

    /**
     * 未声明 columns 时取字段名下划线形式作为列名，声明单列时直接使用声明值。
     */
    @Test
    void shouldResolveDefaultAndExplicitColumnNames() throws Exception {
        RecordingWrapper wrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new ColumnQuery(),
            List.of(ColumnQuery.class.getDeclaredField("deptName")), wrapper,
            new RecordingApplier());
        QueryConditionUtils.applyConditions(new ExplicitColumnQuery(),
            List.of(ExplicitColumnQuery.class.getDeclaredField("value")), wrapper,
            new RecordingApplier());
        assertThat(wrapper.sql.toString())
            .isEqualTo("AND(eq:dept_name=x;)AND(eq:custom_col=x;)");
    }

    /**
     * 全部查询类型分派到对应条件应用方法。
     */
    @Test
    void shouldDispatchAllQueryTypes() throws Exception {
        RecordingWrapper wrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new AllTypeQuery(),
            ReflectUtils.getNonStaticFields(AllTypeQuery.class), wrapper,
            new RecordingApplier());
        String sql = wrapper.sql.toString();
        assertThat(sql).contains("eq:eq_value=1;", "ne:ne_value=2;", "gt:gt_value=3;",
            "ge:ge_value=4;", "lt:lt_value=5;", "le:le_value=6;",
            "between:between_col=1..2;", "like:like_value=a;", "likeLeft:like_left_value=b;",
            "likeRight:like_right_value=c;", "in:in_value=[1, 2];",
            "notIn:not_in_value=[3, 4];", "isNull:is_null_value;",
            "isNotNull:is_not_null_value;");
    }

    /**
     * 基本类型数组、对象数组与集合统一转换为列表，空集合与空数组不生成条件。
     */
    @Test
    void shouldSupportArraySetAndEmptyCollections() {
        RecordingWrapper wrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new ArrayAndSetQuery(),
            ReflectUtils.getNonStaticFields(ArrayAndSetQuery.class), wrapper,
            new RecordingApplier());
        assertThat(wrapper.sql.toString()).isEqualTo(
            "AND(in:ids=[1, 2];)AND(between:range=10..20;)AND(notIn:codes=[3, 4];)");

        RecordingWrapper emptyWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new EmptyCollectionQuery(),
            ReflectUtils.getNonStaticFields(EmptyCollectionQuery.class), emptyWrapper,
            new RecordingApplier());
        assertThat(emptyWrapper.sql.toString()).isEmpty();
    }

    /**
     * 多列条件按逻辑关系组合，OR 为默认关系，Boolean.FALSE 的 IS_NULL 标记不生成条件。
     */
    @Test
    void shouldComposeMultipleColumnsByLogicalRelation() {
        RecordingWrapper orWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new OrColumnQuery(),
            ReflectUtils.getNonStaticFields(OrColumnQuery.class), orWrapper,
            new RecordingApplier());
        assertThat(orWrapper.sql.toString()).isEqualTo(
            "AND(like:username=kw;OR(like:nickname=kw;))");

        RecordingWrapper andWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new AndColumnQuery(),
            ReflectUtils.getNonStaticFields(AndColumnQuery.class), andWrapper,
            new RecordingApplier());
        assertThat(andWrapper.sql.toString()).isEqualTo(
            "AND(like:username=kw;AND(like:nickname=kw;))");

        RecordingWrapper falseFlagWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new MultiFalseFlagQuery(),
            ReflectUtils.getNonStaticFields(MultiFalseFlagQuery.class), falseFlagWrapper,
            new RecordingApplier());
        assertThat(falseFlagWrapper.sql.toString()).isEmpty();
    }

    /**
     * IS_NULL / IS_NOT_NULL 对 Boolean.FALSE 跳过，对非 Boolean 值生成条件。
     */
    @Test
    void shouldHandleIsNullFlags() {
        RecordingWrapper falseWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new FalseFlagQuery(),
            ReflectUtils.getNonStaticFields(FalseFlagQuery.class), falseWrapper,
            new RecordingApplier());
        assertThat(falseWrapper.sql.toString()).isEmpty();

        RecordingWrapper nonBooleanWrapper = new RecordingWrapper();
        QueryConditionUtils.applyConditions(new NonBooleanFlagQuery(),
            ReflectUtils.getNonStaticFields(NonBooleanFlagQuery.class), nonBooleanWrapper,
            new RecordingApplier());
        assertThat(nonBooleanWrapper.sql.toString()).isEqualTo(
            "AND(isNull:deleted_at;)AND(isNotNull:published_at;)");
    }

    /**
     * BETWEEN、IN、NOT_IN 的类型、数量或空元素非法时抛出 BadRequestException。
     */
    @Test
    void shouldRejectInvalidCollectionInputs() {
        RecordingWrapper wrapper = new RecordingWrapper();
        RecordingApplier applier = new RecordingApplier();
        InvalidBetweenTypeQuery invalidBetween = new InvalidBetweenTypeQuery();
        List<Field> invalidBetweenFields = ReflectUtils
            .getNonStaticFields(InvalidBetweenTypeQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(invalidBetween,
            invalidBetweenFields, wrapper, applier)).isInstanceOf(BadRequestException.class);

        BetweenSizeQuery betweenSize = new BetweenSizeQuery();
        List<Field> betweenSizeFields = ReflectUtils.getNonStaticFields(BetweenSizeQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(betweenSize, betweenSizeFields,
            wrapper, applier)).isInstanceOf(BadRequestException.class);

        NullEndpointBetweenQuery nullEndpoint = new NullEndpointBetweenQuery();
        List<Field> nullEndpointFields = ReflectUtils
            .getNonStaticFields(NullEndpointBetweenQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(nullEndpoint,
            nullEndpointFields, wrapper, applier)).isInstanceOf(BadRequestException.class);

        InvalidInTypeQuery invalidIn = new InvalidInTypeQuery();
        List<Field> invalidInFields = ReflectUtils.getNonStaticFields(InvalidInTypeQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(invalidIn, invalidInFields,
            wrapper, applier)).isInstanceOf(BadRequestException.class);

        NullElementInQuery nullElementIn = new NullElementInQuery();
        List<Field> nullElementInFields = ReflectUtils.getNonStaticFields(NullElementInQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(nullElementIn,
            nullElementInFields, wrapper, applier)).isInstanceOf(BadRequestException.class);

        NullElementNotInQuery nullElementNotIn = new NullElementNotInQuery();
        List<Field> nullElementNotInFields = ReflectUtils
            .getNonStaticFields(NullElementNotInQuery.class);
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(nullElementNotIn,
            nullElementNotInFields, wrapper, applier)).isInstanceOf(BadRequestException.class);
        assertThat(wrapper.sql.toString()).isEmpty();
    }

    /**
     * 条件构建中的非预期异常记录后抛出 IllegalStateException，不静默丢弃条件。
     */
    @Test
    void shouldFailClosedOnUnexpectedException() throws Exception {
        Field foreignField = ForeignQuery.class.getDeclaredField("name");
        DeptQuery query = new DeptQuery();
        List<Field> foreignFields = List.of(foreignField);
        RecordingWrapper wrapper = new RecordingWrapper();
        RecordingApplier applier = new RecordingApplier();
        assertThatThrownBy(() -> QueryConditionUtils.applyConditions(query, foreignFields, wrapper,
            applier)).isInstanceOf(IllegalStateException.class).hasMessageContaining("name");
    }

    /**
     * 排序字段先经注入检查与标识符白名单校验，再按升序/降序转换列名后应用。
     */
    @Test
    void shouldApplySortAndRejectIllegalProperty() {
        RecordingWrapper wrapper = new RecordingWrapper();
        RecordingApplier applier = new RecordingApplier();
        Sort sort = Sort.by(Sort.Order.desc("createTime"), Sort.Order.asc("id"));
        QueryConditionUtils.applySort(wrapper, sort, applier);
        assertThat(wrapper.sql.toString())
            .isEqualTo("orderBy:create_time:false;orderBy:id:true;");

        RecordingWrapper emptyWrapper = new RecordingWrapper();
        QueryConditionUtils.applySort(emptyWrapper, Sort.unsorted(), applier);
        QueryConditionUtils.applySort(emptyWrapper, null, applier);
        QueryConditionUtils.applySort(null, Sort.by("id"), applier);
        assertThat(emptyWrapper.sql.toString()).isEmpty();

        Sort injectedSort = Sort.by("id; drop table t");
        assertThatThrownBy(() -> QueryConditionUtils.applySort(wrapper, injectedSort, applier))
            .isInstanceOf(BadRequestException.class);
        Sort badPropSort = Sort.by("bad prop");
        assertThatThrownBy(() -> QueryConditionUtils.applySort(wrapper, badPropSort, applier))
            .isInstanceOf(BadRequestException.class);
    }

    /**
     * 记录型条件应用器，将条件应用过程记录为可断言的文本。
     */
    private static final class RecordingApplier
        implements QueryConditionApplier<RecordingWrapper> {

        @Override
        public void eq(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("eq:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void ne(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("ne:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void gt(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("gt:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void ge(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("ge:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void lt(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("lt:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void le(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("le:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void between(RecordingWrapper wrapper, String column, Object start, Object end) {
            wrapper.sql.append("between:").append(column).append('=').append(start).append("..")
                .append(end).append(';');
        }

        @Override
        public void like(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("like:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void likeLeft(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("likeLeft:").append(column).append('=').append(value).append(';');
        }

        @Override
        public void likeRight(RecordingWrapper wrapper, String column, Object value) {
            wrapper.sql.append("likeRight:").append(column).append('=').append(value)
                .append(';');
        }

        @Override
        public void in(RecordingWrapper wrapper, String column, List<Object> values) {
            wrapper.sql.append("in:").append(column).append('=').append(values).append(';');
        }

        @Override
        public void notIn(RecordingWrapper wrapper, String column, List<Object> values) {
            wrapper.sql.append("notIn:").append(column).append('=').append(values).append(';');
        }

        @Override
        public void isNull(RecordingWrapper wrapper, String column) {
            wrapper.sql.append("isNull:").append(column).append(';');
        }

        @Override
        public void isNotNull(RecordingWrapper wrapper, String column) {
            wrapper.sql.append("isNotNull:").append(column).append(';');
        }

        @Override
        public void and(RecordingWrapper wrapper, Consumer<RecordingWrapper> consumer) {
            wrapper.sql.append("AND(");
            consumer.accept(wrapper);
            wrapper.sql.append(')');
        }

        @Override
        public void or(RecordingWrapper wrapper, Consumer<RecordingWrapper> consumer) {
            wrapper.sql.append("OR(");
            consumer.accept(wrapper);
            wrapper.sql.append(')');
        }

        @Override
        public void orderBy(RecordingWrapper wrapper, String column, boolean isAscending) {
            wrapper.sql.append("orderBy:").append(column).append(':').append(isAscending)
                .append(';');
        }
    }

    /**
     * 记录条件的测试用封装对象。
     */
    private static final class RecordingWrapper {

        private final StringBuilder sql = new StringBuilder();
    }

    /**
     * 空字段值与缺少 @Query 注解的查询条件对象。
     */
    private static final class EmptyValueQuery {

        @Query(type = QueryType.EQ)
        private String emptyValue = "";

        String unannotated = "x";
    }

    /**
     * 使用字段名默认列名的单列查询条件对象。
     */
    private static final class ColumnQuery {

        @Query(type = QueryType.EQ)
        private String deptName = "x";
    }

    /**
     * 显式声明列名的单列查询条件对象。
     */
    private static final class ExplicitColumnQuery {

        @Query(type = QueryType.EQ, columns = {"custom_col"})
        private String value = "x";
    }

    /**
     * 覆盖全部查询类型的条件对象。
     */
    private static final class AllTypeQuery {

        @Query(type = QueryType.EQ)
        private Integer eqValue = 1;

        @Query(type = QueryType.NE)
        private Integer neValue = 2;

        @Query(type = QueryType.GT)
        private Integer gtValue = 3;

        @Query(type = QueryType.GE)
        private Integer geValue = 4;

        @Query(type = QueryType.LT)
        private Integer ltValue = 5;

        @Query(type = QueryType.LE)
        private Integer leValue = 6;

        @Query(type = QueryType.BETWEEN, columns = {"between_col"})
        private List<Integer> betweenValue = List.of(1, 2);

        @Query(type = QueryType.LIKE)
        private String likeValue = "a";

        @Query(type = QueryType.LIKE_LEFT)
        private String likeLeftValue = "b";

        @Query(type = QueryType.LIKE_RIGHT)
        private String likeRightValue = "c";

        @Query(type = QueryType.IN)
        private List<Integer> inValue = List.of(1, 2);

        @Query(type = QueryType.NOT_IN)
        private List<Integer> notInValue = List.of(3, 4);

        @Query(type = QueryType.IS_NULL)
        private Boolean isNullValue = Boolean.TRUE;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean isNotNullValue = Boolean.TRUE;
    }

    /**
     * 基本类型数组、对象数组与 Set 混合的条件对象。
     */
    private static final class ArrayAndSetQuery {

        @Query(type = QueryType.IN)
        private int[] ids = {1, 2};

        @Query(type = QueryType.BETWEEN)
        private Set<Integer> range = new LinkedHashSet<>(List.of(10, 20));

        @Query(type = QueryType.NOT_IN, columns = {"codes"})
        private Integer[] codes = {3, 4};
    }

    /**
     * 空集合条件对象。
     */
    private static final class EmptyCollectionQuery {

        @Query(type = QueryType.IN)
        private List<Integer> ids = Collections.emptyList();
    }

    /**
     * 默认 OR 关系的多列条件对象。
     */
    private static final class OrColumnQuery {

        @Query(type = QueryType.LIKE, columns = {"username", "nickname"})
        private String keyword = "kw";
    }

    /**
     * 显式 AND 关系的多列条件对象。
     */
    private static final class AndColumnQuery {

        @Query(type = QueryType.LIKE, columns = {"username", "nickname"},
            logicalRelation = LogicalRelation.AND)
        private String keyword = "kw";
    }

    /**
     * 多列 IS_NULL 且标记为 false 的条件对象。
     */
    private static final class MultiFalseFlagQuery {

        @Query(type = QueryType.IS_NULL, columns = {"deleted_at", "archived_at"})
        private Boolean flag = Boolean.FALSE;
    }

    /**
     * IS_NULL / IS_NOT_NULL 标记均为 false 的条件对象。
     */
    private static final class FalseFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Boolean deletedAt = Boolean.FALSE;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean publishedAt = Boolean.FALSE;
    }

    /**
     * IS_NULL / IS_NOT_NULL 使用非 Boolean 值的条件对象。
     */
    private static final class NonBooleanFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Object deletedAt = "any";

        @Query(type = QueryType.IS_NOT_NULL)
        private Object publishedAt = 1;
    }

    /**
     * BETWEEN 使用非集合类型入参的条件对象。
     */
    private static final class InvalidBetweenTypeQuery {

        @Query(type = QueryType.BETWEEN)
        private String range = "bad";
    }

    /**
     * BETWEEN 元素数量非 2 的条件对象。
     */
    private static final class BetweenSizeQuery {

        @Query(type = QueryType.BETWEEN)
        private int[] range = {1, 2, 3};
    }

    /**
     * BETWEEN 含空端点的条件对象。
     */
    private static final class NullEndpointBetweenQuery {

        @Query(type = QueryType.BETWEEN)
        private Integer[] range = {1, null};
    }

    /**
     * IN 使用非集合类型入参的条件对象。
     */
    private static final class InvalidInTypeQuery {

        @Query(type = QueryType.IN)
        private String ids = "1,2";
    }

    /**
     * IN 含空元素的条件对象。
     */
    private static final class NullElementInQuery {

        @Query(type = QueryType.IN)
        private List<Integer> ids = Arrays.asList(1, null);
    }

    /**
     * NOT_IN 含空元素的条件对象。
     */
    private static final class NullElementNotInQuery {

        @Query(type = QueryType.NOT_IN)
        private Set<Integer> ids = new LinkedHashSet<>(Arrays.asList(1, null));
    }

    /**
     * 单列等值查询条件对象。
     */
    private static final class DeptQuery {

        @Query(type = QueryType.EQ)
        private Long deptId = 10L;
    }

    /**
     * 与查询条件对象类型不匹配的外部字段载体。
     */
    private static final class ForeignQuery {

        /**
         * 由反射按字段名定位，测试中无直接读写
         */
        String name;
    }
}
