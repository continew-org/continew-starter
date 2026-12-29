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
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import top.continew.starter.core.exception.BadRequestException;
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

/**
 * MyBatis Plus {@link QueryWrapperHelper} 离线单元测试。
 *
 * <p>锁定排序校验与条件应用委托给共享构建工具后的封装对象行为，无需数据库即可验证
 * 各类查询条件、多列逻辑关系组合及异常传播。</p>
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
     * 排序在空查询条件下仍生效，非法排序字段被拒绝，空排序与空封装对象安全忽略。
     */
    @Test
    void shouldApplySortAndRejectIllegalSortProperty() {
        QueryWrapper<Object> sorted = QueryWrapperHelper.build(null,
            Sort.by(Sort.Order.desc("createTime")));
        assertThat(sorted.getSqlSegment()).contains("ORDER BY create_time DESC");

        QueryWrapper<Object> ignored = new QueryWrapper<>();
        QueryWrapperHelper.sort(ignored, null);
        QueryWrapperHelper.sort(ignored, Sort.unsorted());
        assertThat(ignored.getSqlSegment()).doesNotContain("ORDER BY");
        Sort idSort = Sort.by("id");
        assertThatThrownBy(() -> QueryWrapperHelper.sort(null, idSort))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("queryWrapper 不能为空");
        assertThatThrownBy(() -> QueryWrapperHelper.sort(null, null))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("queryWrapper 不能为空");

        Sort prohibitedSort = Sort.by("information_schema");
        assertThatThrownBy(() -> QueryWrapperHelper.sort(ignored, prohibitedSort))
            .isInstanceOf(BadRequestException.class).hasMessageContaining("排序字段");
        Sort malformedSort = Sort.by("bad prop");
        assertThatThrownBy(() -> QueryWrapperHelper.build(null, malformedSort))
            .isInstanceOf(BadRequestException.class).hasMessageContaining("无效的排序字段");
        Sort injectedSort = Sort.by("id; drop table mp_user");
        assertThatThrownBy(() -> QueryWrapperHelper.build(null, injectedSort))
            .isInstanceOf(BadRequestException.class).hasMessageContaining("排序字段");
    }

    /**
     * 比较与模糊查询类型均渲染为对应 SQL 片段。
     */
    @Test
    void shouldBuildComparisonAndLikeConditions() {
        ComparisonQuery query = new ComparisonQuery();
        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(query);
        assertThat(wrapper.getSqlSegment()).contains("eq_col =", "ne_col <>", "gt_col >",
            "ge_col >=", "lt_col <", "le_col <=", "like_col LIKE", "like_left_col LIKE",
            "like_right_col LIKE");
    }

    /**
     * 集合、范围与空值条件渲染正确，Boolean.FALSE 标记不生成空值条件。
     */
    @Test
    void shouldBuildCollectionRangeAndNullConditions() {
        CollectionQuery query = new CollectionQuery();
        query.ids = new int[] {1, 2};
        query.codes = List.of("a", "b");
        query.range = new LinkedHashSet<>(List.of(10, 20));
        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(query);
        assertThat(wrapper.getSqlSegment()).contains("ids IN", "codes NOT IN", "score BETWEEN",
            "deleted_at IS NULL", "published_at IS NOT NULL");
        assertThat(wrapper.getParamNameValuePairs()).containsValues(1, 2, "a", "b", 10, 20);

        NullFlagQuery falseQuery = new NullFlagQuery();
        falseQuery.deletedAt = Boolean.FALSE;
        falseQuery.publishedAt = Boolean.FALSE;
        assertThat(QueryWrapperHelper.build(falseQuery).getSqlSegment()).isEmpty();
    }

    /**
     * 多列查询按逻辑关系组合并与其它字段条件保持 AND 关系。
     */
    @Test
    void shouldCombineMultipleColumnsByLogicalRelation() {
        KeywordQuery orQuery = new KeywordQuery("一号");
        String orSql = QueryWrapperHelper.build(orQuery).getSqlSegment();
        assertThat(orSql).contains("username LIKE", "nickname LIKE", " OR ");

        AndKeywordQuery andQuery = new AndKeywordQuery("一号");
        String andSql = QueryWrapperHelper.build(andQuery).getSqlSegment();
        assertThat(andSql).contains("username LIKE", "nickname LIKE", " AND ")
            .doesNotContain(" OR ");
    }

    /**
     * 空字段列表或空查询返回原封装对象并保留已有条件与排序，null 封装对象抛出
     * IllegalArgumentException。
     */
    @Test
    void shouldRejectNullQueryWrapperAndPreserveExistingWrapper() {
        DeptQuery query = new DeptQuery(10L);
        List<Field> emptyFields = Collections.emptyList();
        QueryWrapper<Object> wrapper = new QueryWrapper<>();
        wrapper.eq("existing_col", "v").orderByDesc("existing_col");
        QueryWrapper<Object> result = QueryWrapperHelper.build(null, emptyFields, wrapper);
        assertThat(result).isSameAs(wrapper);
        assertThat(result.getSqlSegment()).contains("existing_col =", "ORDER BY existing_col DESC");
        assertThat(QueryWrapperHelper.build(query, emptyFields, wrapper)).isSameAs(wrapper);
        assertThatThrownBy(() -> QueryWrapperHelper.build(query, emptyFields, null))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("queryWrapper 不能为空");
    }

    /**
     * 非法集合入参原样抛出 BadRequestException，非预期异常转为 IllegalStateException。
     */
    @Test
    void shouldPropagateBadRequestAndFailClosedOnUnexpectedException() throws Exception {
        NullElementInQuery invalidQuery = new NullElementInQuery();
        assertThatThrownBy(() -> QueryWrapperHelper.build(invalidQuery))
            .isInstanceOf(BadRequestException.class);

        Field foreignField = ForeignQuery.class.getDeclaredField("name");
        List<Field> fields = List.of(foreignField);
        DeptQuery foreignQuery = new DeptQuery(10L);
        QueryWrapper<Object> wrapper = new QueryWrapper<>();
        assertThatThrownBy(() -> QueryWrapperHelper.build(foreignQuery, fields, wrapper))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("name");
    }

    private static final class ComparisonQuery {

        @Query(type = QueryType.EQ)
        private Integer eqCol = 1;

        @Query(type = QueryType.NE)
        private Integer neCol = 2;

        @Query(type = QueryType.GT)
        private Integer gtCol = 3;

        @Query(type = QueryType.GE)
        private Integer geCol = 4;

        @Query(type = QueryType.LT)
        private Integer ltCol = 5;

        @Query(type = QueryType.LE)
        private Integer leCol = 6;

        @Query(type = QueryType.LIKE)
        private String likeCol = "a";

        @Query(type = QueryType.LIKE_LEFT)
        private String likeLeftCol = "b";

        @Query(type = QueryType.LIKE_RIGHT)
        private String likeRightCol = "c";
    }

    private static final class CollectionQuery {

        @Query(type = QueryType.IN)
        private int[] ids;

        @Query(type = QueryType.NOT_IN)
        private List<String> codes;

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private Set<Integer> range;

        @Query(type = QueryType.IS_NULL)
        private Boolean deletedAt = Boolean.TRUE;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean publishedAt = Boolean.TRUE;
    }

    private static final class NullFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Boolean deletedAt;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean publishedAt;
    }

    private static final class KeywordQuery {

        @Query(type = QueryType.LIKE, columns = {"username", "nickname"})
        private final String keyword;

        private KeywordQuery(String keyword) {
            this.keyword = keyword;
        }
    }

    private static final class AndKeywordQuery {

        @Query(type = QueryType.LIKE, columns = {"username", "nickname"},
            logicalRelation = LogicalRelation.AND)
        private final String keyword;

        private AndKeywordQuery(String keyword) {
            this.keyword = keyword;
        }
    }

    private static final class DeptQuery {

        @Query(type = QueryType.EQ)
        private final Long deptId;

        private DeptQuery(Long deptId) {
            this.deptId = deptId;
        }
    }

    private static final class NullElementInQuery {

        @Query(type = QueryType.IN, columns = {"ids"})
        private List<Integer> ids = Arrays.asList(1, null);
    }

    private static final class ForeignQuery {

        String name;
    }
}
