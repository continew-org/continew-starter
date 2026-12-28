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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;

import cn.hutool.extra.spring.SpringUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.data.annotation.Query;
import top.continew.starter.data.enums.QueryType;

import jakarta.validation.Validator;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * MyBatis Plus {@link QueryWrapperHelper} 离线单元测试。
 *
 * <p>覆盖排序在空查询条件下生效与非法字段拒绝、数组/集合转换、空值与 Boolean
 * 标记交互，以及条件构建异常失败关闭，无需数据库即可锁定查询条件构建契约。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@SpringJUnitConfig(QueryWrapperHelperTest.ValidatorConfig.class)
class QueryWrapperHelperTest {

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
     * query 为 null 时仍应保留排序条件。
     */
    @Test
    void shouldApplySortWhenQueryIsNull() {
        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(null,
            Sort.by(Sort.Order.desc("createTime")));
        assertThat(wrapper.getSqlSegment()).contains("ORDER BY create_time DESC");
    }

    /**
     * 空排序条件、null 排序条件与 null 封装对象不产生排序且不抛异常。
     */
    @Test
    void shouldIgnoreNullOrUnsortedSort() {
        assertThat(QueryWrapperHelper.build(null, Sort.unsorted()).getSqlSegment())
            .doesNotContain("ORDER BY");
        assertThat(QueryWrapperHelper.build(null, (Sort) null).getSqlSegment())
            .doesNotContain("ORDER BY");
        QueryWrapper<Object> wrapper = new QueryWrapper<>();
        assertDoesNotThrow(() -> QueryWrapperHelper.sort(wrapper, null));
        assertDoesNotThrow(() -> QueryWrapperHelper.sort(wrapper, Sort.unsorted()));
        assertDoesNotThrow(() -> QueryWrapperHelper.sort(null, Sort.by("id")));
        assertThat(wrapper.getSqlSegment()).doesNotContain("ORDER BY");
    }

    /**
     * 排序字段先经注入检查与标识符白名单校验，非法字段必须拒绝。
     */
    @Test
    void shouldRejectIllegalSortProperty() {
        QueryWrapper<Object> wrapper = new QueryWrapper<>();
        assertThatThrownBy(() -> QueryWrapperHelper.sort(wrapper, Sort.by("information_schema")))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> QueryWrapperHelper.sort(wrapper, Sort.by("bad prop")))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> QueryWrapperHelper.build(null,
            Sort.by("id; drop table mp_user"))).isInstanceOf(BadRequestException.class);
    }

    /**
     * 基本类型数组、对象数组与 Set 范围正确解析，空数组不生成条件。
     */
    @Test
    void shouldSupportPrimitiveArrayObjectArraySetAndEmptyArray() {
        ArrayAndSetQuery query = new ArrayAndSetQuery();
        query.ids = new int[] {1, 2, 3};
        query.names = new String[] {"alice", "bob"};
        query.range = new LinkedHashSet<>(List.of(10, 20));
        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(query);
        assertThat(wrapper.getSqlSegment()).contains("id IN").contains("name IN")
            .contains("score BETWEEN");
        assertThat(wrapper.getParamNameValuePairs().values())
            .contains(1, 2, 3, "alice", "bob", 10, 20);

        EmptyArrayQuery empty = new EmptyArrayQuery();
        empty.ids = new int[0];
        assertThat(QueryWrapperHelper.build(empty).getSqlSegment()).doesNotContain("IN");

        EmptyCollectionQuery emptyCollection = new EmptyCollectionQuery();
        emptyCollection.ids = Collections.emptyList();
        assertThat(QueryWrapperHelper.build(emptyCollection).getSqlSegment()).doesNotContain("IN");
    }

    /**
     * IN / NOT_IN 的集合或数组含 null 元素时抛出 BadRequestException。
     */
    @Test
    void shouldRejectNullElementsInInAndNotIn() {
        NullElementInCollectionQuery inCollection = new NullElementInCollectionQuery();
        inCollection.ids = Arrays.asList(1, null);
        assertThatThrownBy(() -> QueryWrapperHelper.build(inCollection))
            .isInstanceOf(BadRequestException.class);

        NullElementInArrayQuery inArray = new NullElementInArrayQuery();
        inArray.ids = new Integer[] {1, null};
        assertThatThrownBy(() -> QueryWrapperHelper.build(inArray))
            .isInstanceOf(BadRequestException.class);

        NullElementNotInCollectionQuery notInCollection = new NullElementNotInCollectionQuery();
        notInCollection.ids = new LinkedHashSet<>(Arrays.asList(1, null));
        assertThatThrownBy(() -> QueryWrapperHelper.build(notInCollection))
            .isInstanceOf(BadRequestException.class);

        NullElementNotInArrayQuery notInArray = new NullElementNotInArrayQuery();
        notInArray.ids = new Integer[] {1, null};
        assertThatThrownBy(() -> QueryWrapperHelper.build(notInArray))
            .isInstanceOf(BadRequestException.class);
    }

    /**
     * 三参 build 对 null 封装对象抛出 IllegalArgumentException，避免空指针或静默丢失条件。
     */
    @Test
    void shouldRejectNullQueryWrapper() {
        assertThatThrownBy(() -> QueryWrapperHelper.build(new DeptQuery(10L),
            Collections.emptyList(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QueryWrapperHelper.build(new DeptQuery(10L),
            List.of(DeptQuery.class.getDeclaredFields()[0]), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QueryWrapperHelper.build(null, Collections.emptyList(), null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * BETWEEN 与 IN/NOT_IN 的类型、数量或空元素非法时抛出 BadRequestException。
     */
    @Test
    void shouldRejectInvalidCollectionInputs() {
        InvalidBetweenTypeQuery invalidRange = new InvalidBetweenTypeQuery();
        invalidRange.range = "not-a-range";
        assertThatThrownBy(() -> QueryWrapperHelper.build(invalidRange))
            .isInstanceOf(BadRequestException.class);

        BetweenSizeQuery tooMany = new BetweenSizeQuery();
        tooMany.range = new int[] {1, 2, 3};
        assertThatThrownBy(() -> QueryWrapperHelper.build(tooMany))
            .isInstanceOf(BadRequestException.class);

        BetweenSizeQuery tooFew = new BetweenSizeQuery();
        tooFew.range = new int[] {1};
        assertThatThrownBy(() -> QueryWrapperHelper.build(tooFew))
            .isInstanceOf(BadRequestException.class);

        NullEndpointBetweenQuery nullEndpoint = new NullEndpointBetweenQuery();
        nullEndpoint.range = new Integer[] {1, null};
        assertThatThrownBy(() -> QueryWrapperHelper.build(nullEndpoint))
            .isInstanceOf(BadRequestException.class);

        InvalidInTypeQuery invalidIn = new InvalidInTypeQuery();
        invalidIn.ids = "1,2";
        assertThatThrownBy(() -> QueryWrapperHelper.build(invalidIn))
            .isInstanceOf(BadRequestException.class);

        InvalidNotInTypeQuery invalidNotIn = new InvalidNotInTypeQuery();
        invalidNotIn.ids = 1;
        assertThatThrownBy(() -> QueryWrapperHelper.build(invalidNotIn))
            .isInstanceOf(BadRequestException.class);
    }

    /**
     * IS_NULL / IS_NOT_NULL 对 Boolean.FALSE 不生成条件，true 与非 Boolean 值生成条件，null 跳过。
     */
    @Test
    void shouldHandleIsNullFlags() {
        NullFlagQuery falseQuery = new NullFlagQuery();
        falseQuery.deletedAt = Boolean.FALSE;
        falseQuery.publishedAt = Boolean.FALSE;
        assertThat(QueryWrapperHelper.build(falseQuery).getSqlSegment()).isEmpty();

        NullFlagQuery trueQuery = new NullFlagQuery();
        trueQuery.deletedAt = Boolean.TRUE;
        trueQuery.publishedAt = Boolean.TRUE;
        assertThat(QueryWrapperHelper.build(trueQuery).getSqlSegment())
            .contains("deleted_at IS NULL")
            .contains("published_at IS NOT NULL");

        assertThat(QueryWrapperHelper.build(new NullFlagQuery()).getSqlSegment()).isEmpty();

        NonBooleanFlagQuery nonBooleanQuery = new NonBooleanFlagQuery();
        nonBooleanQuery.deletedAt = "any";
        nonBooleanQuery.publishedAt = 1;
        assertThat(QueryWrapperHelper.build(nonBooleanQuery).getSqlSegment())
            .contains("deleted_at IS NULL")
            .contains("published_at IS NOT NULL");
    }

    /**
     * 字段列表为空或 null 时直接返回原封装对象。
     */
    @Test
    void shouldKeepWrapperWhenFieldsEmptyOrNull() {
        QueryWrapper<Object> wrapper = new QueryWrapper<>();
        assertThat(QueryWrapperHelper.build(new DeptQuery(10L), Collections.emptyList(), wrapper))
            .isSameAs(wrapper);
        assertThat(QueryWrapperHelper.build(new DeptQuery(10L), null, wrapper)).isSameAs(wrapper);
        assertThat(wrapper.getSqlSegment()).isEmpty();
    }

    /**
     * 条件构建中的非预期异常记录后抛出 IllegalStateException，不静默丢弃条件。
     */
    @Test
    void shouldFailClosedOnUnexpectedException() throws Exception {
        Field foreignField = ForeignQuery.class.getDeclaredField("name");
        assertThatThrownBy(() -> QueryWrapperHelper.build(new DeptQuery(10L),
            List.of(foreignField), new QueryWrapper<>())).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("name");
    }

    private static final class ArrayAndSetQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private int[] ids;

        @Query(type = QueryType.IN, columns = {"name"})
        private String[] names;

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private Set<Integer> range;
    }

    private static final class EmptyArrayQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private int[] ids;
    }

    private static final class EmptyCollectionQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private List<Integer> ids;
    }

    private static final class NullElementInCollectionQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private List<Integer> ids;
    }

    private static final class NullElementInArrayQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private Integer[] ids;
    }

    private static final class NullElementNotInCollectionQuery {

        @Query(type = QueryType.NOT_IN, columns = {"id"})
        private Set<Integer> ids;
    }

    private static final class NullElementNotInArrayQuery {

        @Query(type = QueryType.NOT_IN, columns = {"id"})
        private Integer[] ids;
    }

    private static final class InvalidBetweenTypeQuery {

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private String range;
    }

    private static final class BetweenSizeQuery {

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private int[] range;
    }

    private static final class NullEndpointBetweenQuery {

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private Integer[] range;
    }

    private static final class InvalidInTypeQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private String ids;
    }

    private static final class InvalidNotInTypeQuery {

        @Query(type = QueryType.NOT_IN, columns = {"id"})
        private Integer ids;
    }

    private static final class NullFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Boolean deletedAt;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean publishedAt;
    }

    private static final class NonBooleanFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Object deletedAt;

        @Query(type = QueryType.IS_NOT_NULL)
        private Object publishedAt;
    }

    private static final class DeptQuery {

        @Query(type = QueryType.EQ)
        private final Long deptId;

        private DeptQuery(Long deptId) {
            this.deptId = deptId;
        }
    }

    private static final class ForeignQuery {

        private String name;
    }
}
